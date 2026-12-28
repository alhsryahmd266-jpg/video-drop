package app.videodrop

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** حالة الرفع المشتركة بين الخدمة والواجهة. */
object UploadState {
    @Volatile var busy = false
    var text = ""
    var percent = 0
    var link = ""
    var listener: (() -> Unit)? = null
}

/** الرفع في خدمة أمامية: يكمل حتى لو خرجت من التطبيق. */
class UploadService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        val uri = i?.data
        if (uri == null) { if (!UploadState.busy) stopSelf(); return START_NOT_STICKY }
        try {
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel("up", "الرفع", NotificationManager.IMPORTANCE_LOW))
            startForeground(1, note("بجهّز الرفع…", 0, true))
        } catch (e: Throwable) { finishWith("فشل بدء الرفع: ${e.message}", ""); return START_NOT_STICKY }
        if (UploadState.busy) return START_NOT_STICKY
        UploadState.busy = true; UploadState.link = ""
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "videodrop:upload").apply { acquire(60 * 60 * 1000L) }
        @Suppress("DEPRECATION")
        wifi = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "videodrop").apply { acquire() }

        val token = i.getStringExtra("token") ?: ""
        val repo = i.getStringExtra("repo") ?: ""
        val name = i.getStringExtra("name") ?: "file.bin"
        val mime = i.getStringExtra("mime") ?: "application/octet-stream"
        val tmp = File(cacheDir, "upload.mp4").apply { delete() }
        if (i.getBooleanExtra("compress", false) && mime.startsWith("video/")) {
            update("بضغط الفيديو…", 0)
            Compressor.compress(this, uri, tmp, { p -> update("بضغط الفيديو… $p%", p) }) { ok ->
                upload(token, repo, name, mime, uri, if (ok && tmp.length() > 0) tmp else null)
            }
        } else upload(token, repo, name, mime, uri, null)
        return START_NOT_STICKY
    }

    private fun note(text: String, pct: Int, ongoing: Boolean): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = Notification.Builder(this, "up").setContentTitle("ارفع أي ملف").setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_upload).setContentIntent(open).setOngoing(ongoing).setOnlyAlertOnce(true)
        if (ongoing) b.setProgress(100, pct, false)
        return b.build()
    }

    private fun update(text: String, pct: Int) {
        main.post {
            if (!UploadState.busy) return@post
            UploadState.text = text; UploadState.percent = pct; UploadState.listener?.invoke()
            try { getSystemService(NotificationManager::class.java).notify(1, note(text, pct, true)) } catch (_: Throwable) {}
        }
    }

    private fun finishWith(text: String, link: String) {
        main.post {
            UploadState.busy = false; UploadState.text = text; UploadState.link = link; UploadState.percent = 0
            getSharedPreferences("video_drop", Context.MODE_PRIVATE).edit().putString("last_status", text).putString("last_link", link).commit()
            UploadState.listener?.invoke()
            try { wake?.let { if (it.isHeld) it.release() }; wifi?.let { if (it.isHeld) it.release() } } catch (_: Throwable) {}
            try {
                @Suppress("DEPRECATION") stopForeground(true)
                getSystemService(NotificationManager::class.java).notify(2, note(if (link.isEmpty()) text else "تم الرفع ✅ اضغط للرابط", 0, false))
            } catch (_: Throwable) {}
            stopSelf()
        }
    }

    /** GitHub بيغيّر الأسماء العربية والرموز، فنحوّلها لاسم آمن مع الحفاظ على الامتداد. */
    private fun safeName(n: String): String {
        if (n.all { it.code < 128 && (it.isLetterOrDigit() || it in "._-") }) return n
        val ext = n.substringAfterLast('.', "").filter { it.code < 128 && it.isLetterOrDigit() }
        return "file_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + if (ext.isEmpty()) "" else ".$ext"
    }

    private fun upload(token: String, repo: String, name: String, mime: String, original: Uri, compressed: File?) {
        update("بجهّز الملف…", 0)
        Thread {
            var release: GitHub.Release? = null
            var copy: File? = null
            var step = "قراءة الملف"
            try {
                var origSize = try { contentResolver.openAssetFileDescriptor(original, "r")?.use { it.length } ?: -1L } catch (_: Throwable) { -1L }
                var src = compressed
                if (origSize <= 0) {   // المصدر لا يعطي الحجم: ننسخه مؤقتاً
                    val f = File(cacheDir, "original.bin")
                    contentResolver.openInputStream(original)!!.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
                    copy = f; origSize = f.length()
                }
                if (src != null && src.length() >= origSize) src = null
                val file = src ?: copy
                val size = file?.length() ?: origSize
                if (size >= 2L * 1024 * 1024 * 1024) throw RuntimeException("الملف أكبر من 2 جيجا")
                val fileName = safeName(if (src != null) name.substringBeforeLast('.') + "_small.mp4" else name)
                val type = if (src != null) "video/mp4" else mime
                step = "الاتصال بـ GitHub"
                val rel = GitHub.createRelease(token, repo, "clip-" + SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date()))
                release = rel
                step = "الرفع"
                val total = String.format(Locale.US, "%.1f MB", size / 1048576.0)
                val t0 = System.currentTimeMillis(); var last = 0L
                val input = file?.inputStream() ?: contentResolver.openInputStream(original)!!
                val url = input.use { stream ->
                    GitHub.upload(token, rel.uploadUrl, fileName, type, stream, size) { done ->
                        val now = System.currentTimeMillis()
                        if (now - last > 500 || done == size) {
                            last = now
                            val pct = (done * 100 / size).toInt()
                            val speed = String.format(Locale.US, "%.1f", done / 1048576.0 / maxOf(0.001, (now - t0) / 1000.0))
                            update("برفع… $pct%  •  $speed MB/s  •  $total", pct)
                        }
                    }
                }
                finishWith("تم الرفع ✅", url)
            } catch (e: Throwable) {
                release?.let { GitHub.deleteRelease(token, repo, it.id) }
                finishWith("فشل في خطوة «$step»: ${e.javaClass.simpleName}: ${e.message}", "")
            } finally {
                compressed?.delete(); copy?.delete()
            }
        }.start()
    }
}
