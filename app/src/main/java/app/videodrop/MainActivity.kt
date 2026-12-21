package app.videodrop

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Video Drop: يظهر في قائمة "مشاركة" لأي فيديو على الهاتف. يرفع الفيديو كـ GitHub Release Asset
 * على المستودع المحدد في الإعدادات، ويرجّع رابط تنزيل مباشر تقدر تبعته في أي محادثة.
 *
 * التوكن ومسار المستودع بيتحفظوا في SharedPreferences الخاصة بالتطبيق (MODE_PRIVATE) على الهاتف بس،
 * مش جوه الكود ولا بيترفعوا لأي مكان غير GitHub نفسها وقت الرفع.
 */
class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("video_drop", Context.MODE_PRIVATE) }
    private val bg = Executors.newSingleThreadExecutor()

    private lateinit var tokenInput: EditText
    private lateinit var repoInput: EditText
    private lateinit var fileLabel: TextView
    private lateinit var uploadBtn: Button
    private lateinit var pickBtn: Button
    private lateinit var progress: ProgressBar
    private lateinit var status: TextView
    private lateinit var linkBox: LinearLayout
    private lateinit var linkText: TextView

    private var pickedUri: Uri? = null
    private var pickedName: String = "clip.mp4"
    private var pickedMime: String = "video/mp4"

    companion object { private const val REQ_PICK = 101 }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        tokenInput.setText(prefs.getString("token", ""))
        repoInput.setText(prefs.getString("repo", "alhsryahmd266-jpg/video-drop"))
        handleIncoming(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncoming(intent)
    }

    private fun handleIncoming(i: Intent?) {
        if (i?.action == Intent.ACTION_SEND && i.type?.startsWith("video/") == true) {
            @Suppress("DEPRECATION")
            val uri = i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM) ?: return
            onPicked(uri, i.type ?: "video/mp4")
        }
    }

    private fun onPicked(uri: Uri, mime: String) {
        pickedUri = uri; pickedMime = mime
        pickedName = queryDisplayName(uri) ?: ("clip_" + System.currentTimeMillis() + extFor(mime))
        fileLabel.text = "الفيديو الجاهز للرفع: $pickedName"
        uploadBtn.isEnabled = true
        linkBox.visibility = View.GONE
        status.text = ""
    }

    private fun extFor(mime: String) = when {
        mime.contains("mp4") -> ".mp4"
        mime.contains("webm") -> ".webm"
        mime.contains("3gpp") -> ".3gp"
        else -> ".mp4"
    }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Throwable) { null }
    }

    private fun pickManually() {
        val i = Intent(Intent.ACTION_GET_CONTENT).setType("video/*").addCategory(Intent.CATEGORY_OPENABLE)
        @Suppress("DEPRECATION")
        startActivityForResult(Intent.createChooser(i, "اختر فيديو"), REQ_PICK)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK && resultCode == RESULT_OK) {
            data?.data?.let { onPicked(it, contentResolver.getType(it) ?: "video/mp4") }
        }
    }

    private fun saveSettings() {
        prefs.edit()
            .putString("token", tokenInput.text.toString().trim())
            .putString("repo", repoInput.text.toString().trim())
            .apply()
        toast("اتحفظ ✅")
    }

    private fun startUpload() {
        val token = tokenInput.text.toString().trim()
        val repo = repoInput.text.toString().trim()
        val uri = pickedUri
        if (token.isEmpty() || repo.isEmpty()) { toast("حط التوكن واسم المستودع واضغط حفظ"); return }
        if (uri == null) { toast("اختر فيديو الأول"); return }
        saveSettingsSilently(token, repo)
        setBusy(true, "جاري إنشاء إصدار جديد…")
        bg.execute {
            try {
                val tag = "clip-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(java.util.Date())
                val uploadUrlTemplate = createRelease(token, repo, tag)
                runOnUiThread { status.text = "جاري رفع الفيديو…" }
                val downloadUrl = uploadAsset(token, uploadUrlTemplate, uri, pickedName, pickedMime)
                runOnUiThread {
                    setBusy(false, "تم ✅")
                    showLink(downloadUrl)
                }
            } catch (e: Throwable) {
                runOnUiThread { setBusy(false, "فشل: ${e.message}") }
            }
        }
    }

    private fun saveSettingsSilently(token: String, repo: String) {
        prefs.edit().putString("token", token).putString("repo", repo).apply()
    }

    /** ينشئ Release جديد على GitHub ويرجّع upload_url (بدون الجزء {?name,label}). */
    private fun createRelease(token: String, repo: String, tag: String): String {
        val url = URL("https://api.github.com/repos/$repo/releases")
        val c = (url.openConnection() as HttpURLConnection)
        c.requestMethod = "POST"
        c.setRequestProperty("Authorization", "Bearer $token")
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        c.doOutput = true
        val body = JSONObject().put("tag_name", tag).put("name", tag).toString()
        c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: ""
        if (code !in 200..299) throw RuntimeException("إنشاء الإصدار فشل ($code): ${text.take(200)}")
        val uploadUrl = JSONObject(text).getString("upload_url")
        return uploadUrl.substringBefore("{")
    }

    /** يرفع الفيديو كـ asset على الـ Release (استريم مباشر من المعرض، بدون تحميله كامل في الذاكرة). */
    private fun uploadAsset(token: String, uploadUrlBase: String, uri: Uri, name: String, mime: String): String {
        val encoded = URLEncoder.encode(name, "UTF-8")
        val url = URL("$uploadUrlBase?name=$encoded")
        val c = (url.openConnection() as HttpURLConnection)
        c.requestMethod = "POST"
        c.setRequestProperty("Authorization", "Bearer $token")
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.setRequestProperty("Content-Type", mime)
        c.doOutput = true
        c.setChunkedStreamingMode(64 * 1024)
        contentResolver.openInputStream(uri)?.use { input ->
            c.outputStream.use { output ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    output.write(buf, 0, n)
                }
            }
        } ?: throw RuntimeException("تعذّر فتح الفيديو")
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: ""
        if (code !in 200..299) throw RuntimeException("رفع الفيديو فشل ($code): ${text.take(200)}")
        return JSONObject(text).getString("browser_download_url")
    }

    private fun showLink(url: String) {
        linkBox.visibility = View.VISIBLE
        linkText.text = url
    }

    private fun setBusy(busy: Boolean, msg: String) {
        progress.visibility = if (busy) View.VISIBLE else View.GONE
        uploadBtn.isEnabled = !busy && pickedUri != null
        pickBtn.isEnabled = !busy
        status.text = msg
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()

    // ---------- بناء الواجهة (بدون XML) ----------
    private fun buildUi() {
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        fun label(t: String, size: Float = 14f, color: Int = Color.DKGRAY) = TextView(this).apply {
            text = t; textSize = size; setTextColor(color); setPadding(0, px(6), 0, px(4))
        }
        fun edit(hint: String) = EditText(this).apply { this.hint = hint; setPadding(px(12), px(10), px(12), px(10)) }
        fun btn(t: String, bgColor: Int, onClick: () -> Unit) = Button(this).apply {
            text = t; setBackgroundColor(bgColor); setTextColor(Color.WHITE); setPadding(px(16), px(14), px(16), px(14))
            setOnClickListener { onClick() }
        }

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20), px(24), px(20), px(24))
        }

        col.addView(label("📹 Video Drop", 22f, Color.BLACK))
        col.addView(label("شارك فيديو من المعرض أو تسجيل الشاشة على هذا التطبيق، أو اختره من هنا، وهيترفع مباشرة كرابط تنزيل على GitHub.", 13f))

        col.addView(label("إعدادات"))
        tokenInput = edit("GitHub Personal Access Token")
        col.addView(tokenInput)
        repoInput = edit("owner/repo (مثال: alhsryahmd266-jpg/video-drop)")
        col.addView(repoInput)
        col.addView(btn("حفظ الإعدادات", 0xFF455A64.toInt()) { saveSettings() })

        col.addView(View(this).apply { setBackgroundColor(Color.LTGRAY) }.also {
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, px(1)); lp.topMargin = px(16); lp.bottomMargin = px(16)
            it.layoutParams = lp
        })

        fileLabel = label("ما اترفعش فيديو لسه. شارك فيديو على التطبيق أو اختار واحد.", 14f, Color.BLACK)
        col.addView(fileLabel)

        pickBtn = btn("اختيار فيديو", 0xFF607D8B.toInt()) { pickManually() }
        col.addView(pickBtn)

        uploadBtn = btn("⬆ رفع", 0xFF2E7D32.toInt()) { startUpload() }.apply { isEnabled = false }
        col.addView(uploadBtn)

        progress = ProgressBar(this).apply { visibility = View.GONE }
        col.addView(progress)

        status = label("", 13f, Color.BLACK)
        col.addView(status)

        linkBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        linkText = TextView(this).apply {
            textSize = 13f; setTextColor(0xFF1565C0.toInt()); setPadding(px(4), px(8), px(4), px(8))
        }
        linkBox.addView(linkText)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(btn("📋 نسخ الرابط", 0xFF1565C0.toInt()) {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("link", linkText.text))
            toast("اتنسخ ✅")
        }.apply { layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f) })
        row.addView(btn("↗ مشاركة", 0xFF6A1B9A.toInt()) {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"; putExtra(Intent.EXTRA_TEXT, linkText.text.toString())
            }, null))
        }.apply {
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f); lp.marginStart = px(8)
            layoutParams = lp
        })
        linkBox.addView(row)
        col.addView(linkBox)

        setContentView(ScrollView(this).apply { addView(col) })
    }
}
