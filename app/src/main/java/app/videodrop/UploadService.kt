package app.videodrop

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.OpenableColumns
import app.videodrop.Store.lastLink
import app.videodrop.Store.lastStatus
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** حالة الرفع المشتركة بين الخدمة والشاشة. */
object Upload {
    @Volatile var busy = false
    @Volatile var pct = 0
    @Volatile var compressed = false
    @Volatile var cancel = false
    var listener: (() -> Unit)? = null
    val main = Handler(Looper.getMainLooper())
    fun changed() { main.post { listener?.invoke() } }
}

/** الرفع في خدمة أمامية: يكمل حتى لو خرجت من التطبيق. */
class UploadService : Service() {
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") { stopUpload(); return START_NOT_STICKY }
        Upload.cancel = false
        val uri = intent?.data
        val token = intent?.getStringExtra("token")
        startNotification("بجهّز…", 0)
        if (uri == null || token == null) { done("فشل: مفيش ملف أو توكن", ""); return START_NOT_STICKY }
        val mime = intent.getStringExtra("mime") ?: "application/octet-stream"
        val name = intent.getStringExtra("name") ?: "file.bin"
        wake = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "videodrop:upload").apply { acquire(60 * 60_000L) }
        Upload.compressed = false
        val tmp = File(cacheDir, "upload.mp4").apply { delete() }
        if (intent.getBooleanExtra("compress", false) && mime.startsWith("video/")) {
            progress(0, "بضغط الفيديو…")
            Compressor.compress(this, uri, tmp, { p -> progress(p, "بضغط الفيديو… $p%") }) { ok ->
                if (Upload.cancel) { tmp.delete(); done("اتوقف الرفع ⏹", "") }
                else upload(token, uri, name, mime, if (ok && tmp.length() > 0) tmp else null)
            }
        } else upload(token, uri, name, mime, null)
        return START_NOT_STICKY
    }

    private fun stopUpload() {
        if (!Upload.busy) { stopSelf(); return }
        Upload.cancel = true
        lastStatus = "بيوقف…"; Upload.changed()
        Compressor.cancel?.invoke()
        Thread { try { GitHub.active?.disconnect() } catch (_: Throwable) {} }.start()
    }

    private fun upload(token: String, uri: Uri, name: String, mime: String, compressed: File?) {
        Thread {
            var copy: File? = null
            var result = ""
            var link = ""
            try {
                var size = try { contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L } catch (_: Throwable) { -1L }
                var src = compressed
                if (size <= 0) {
                    size = try { contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { if (it.moveToFirst()) it.getLong(0) else -1L } ?: -1L } catch (_: Throwable) { -1L }
                }
                progress(0, "بقرا الملف…")
                // ننسخ الملف محلياً: حجمه يبقى مؤكد ونقدر نعيد المحاولة
                if (src == null || (size > 0 && src.length() >= size)) {
                    src = null
                    val f = File(cacheDir, "original.bin")
                    contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { o -> i.copyTo(o, 256 * 1024) } }
                    copy = f
                }
                val file = src ?: copy!!
                Upload.compressed = src != null
                val total = file.length()
                if (total <= 0) throw RuntimeException("الملف فاضي")
                if (total >= 2L * 1024 * 1024 * 1024) throw RuntimeException("الملف أكبر من 2 جيجا")
                val fileName = safeName(if (src != null) name.substringBeforeLast('.') + "_small.mp4" else name)
                val type = if (src != null) "video/mp4" else mime
                link = send(token, file, fileName, type, total)
                result = "تم الرفع ✅  (${mb(total)})"
            } catch (e: Throwable) {
                result = if (Upload.cancel) "اتوقف الرفع ⏹" else "فشل: " + (e.message ?: e.javaClass.simpleName)
            } finally {
                compressed?.delete(); copy?.delete()
            }
            Upload.main.post { done(result, link) }
        }.start()
    }

    /** 3 محاولات لو النت قطع. */
    private fun send(token: String, file: File, name: String, mime: String, size: Long): String {
        val owner = GitHub.login(token)
        GitHub.ensureRepo(token, owner)
        val repo = "$owner/${GitHub.REPO}"
        var lastError: Throwable? = null
        for (attempt in 1..3) {
            if (Upload.cancel) throw RuntimeException("cancelled")
            var release: GitHub.Release? = null
            try {
                val tag = "clip-" + SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date())
                val rel = GitHub.createRelease(token, repo, tag)
                release = rel
                val t0 = System.currentTimeMillis(); var last = 0L
                return file.inputStream().use { input ->
                    GitHub.upload(token, rel.uploadUrl, name, mime, input, size) { sent ->
                        if (Upload.cancel) throw RuntimeException("cancelled")
                        val now = System.currentTimeMillis()
                        if (now - last > 400 || sent == size) {
                            last = now
                            val pc = (sent * 100 / size).toInt()
                            val speed = String.format(Locale.US, "%.1f", sent / 1048576.0 / maxOf(0.001, (now - t0) / 1000.0))
                            progress(pc, "برفع… " + pc + "%  •  " + speed + " MB/s  •  " + mb(size))
                        }
                    }
                }
            } catch (e: Throwable) {
                // لو الاتصال قطع بعد ما الملف وصل كامل: ناخد رابطه بدل ما نعيد الرفع
                if (!Upload.cancel) release?.let { r -> GitHub.uploadedUrl(token, repo, r.id, size)?.let { return it } }
                release?.let { GitHub.deleteRelease(token, repo, it.id, it.tag) }
                if (Upload.cancel) throw RuntimeException("cancelled")
                lastError = e
                if (e !is IOException || attempt == 3) break
                progress(0, "النت قطع، بحاول تاني (${attempt + 1}/3)…")
                Thread.sleep(4000L * attempt)
            }
        }
        val e = lastError!!
        throw RuntimeException(if (e is IOException) "مشكلة في الاتصال: ${e.message}" else e.message)
    }

    private fun safeName(n: String): String {
        if (n.isNotEmpty() && n.all { it.code < 128 && (it.isLetterOrDigit() || it in "._-") }) return n
        val ext = n.substringAfterLast('.', "").filter { it.code < 128 && it.isLetterOrDigit() }
        return "file_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + if (ext.isEmpty()) "" else ".$ext"
    }

    private fun mb(b: Long) = String.format(Locale.US, "%.1f MB", b / 1048576.0)

    private fun progress(p: Int, text: String) {
        Upload.pct = p; lastStatus = text; Upload.changed()
        getSystemService(NotificationManager::class.java).notify(1, notification(text, p, true))
    }

    private fun done(result: String, link: String) {
        lastStatus = result
        if (link.isNotEmpty()) lastLink = link
        Upload.busy = false
        try { wake?.let { if (it.isHeld) it.release() } } catch (_: Throwable) {}
        @Suppress("DEPRECATION") stopForeground(true)
        getSystemService(NotificationManager::class.java).notify(2, notification(result, 0, false))
        Upload.changed()
        stopSelf()
    }

    private fun notification(text: String, p: Int, ongoing: Boolean): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(this, "upload").setContentTitle("ارفع أي ملف").setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_upload).setContentIntent(open).setOnlyAlertOnce(true).setOngoing(ongoing)
        if (ongoing) {
            b.setProgress(100, p, false)
            val stop = PendingIntent.getService(this, 1, Intent(this, UploadService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
            b.addAction(Notification.Action.Builder(null, "إيقاف", stop).build())
        }
        return b.build()
    }

    private fun startNotification(text: String, p: Int) {
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("upload", "الرفع", NotificationManager.IMPORTANCE_LOW))
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, notification(text, p, true), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(1, notification(text, p, true))
    }
}
