package app.videodrop

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("video_drop", Context.MODE_PRIVATE) }

    private lateinit var accountBox: LinearLayout
    private lateinit var fileLabel: TextView
    private lateinit var pickBtn: Button
    private lateinit var uploadBtn: Button
    private lateinit var fast: Switch
    private lateinit var bar: ProgressBar
    private lateinit var status: TextView
    private lateinit var resultCard: LinearLayout
    private lateinit var linkText: TextView

    private var uri: Uri? = null
    private var name = "file.bin"
    private var mime = "application/octet-stream"
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        showAccounts()
        incoming(intent)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); incoming(intent) }

    private fun incoming(i: Intent?) {
        if (busy || i?.action != Intent.ACTION_SEND) return
        @Suppress("DEPRECATION")
        val u = i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM) ?: return
        picked(u)
    }

    // ---------- الحسابات ----------
    private fun accounts(): JSONArray = try { JSONArray(prefs.getString("accounts", "[]")) } catch (_: Throwable) { JSONArray() }
    private fun selected(): Int = prefs.getInt("sel", 0).coerceIn(0, maxOf(0, accounts().length() - 1))
    private fun current(): JSONObject? = accounts().optJSONObject(selected())

    private fun showAccounts() {
        accountBox.removeAllViews()
        val list = accounts()
        if (list.length() == 0) accountBox.addView(text("مفيش حساب لسه. اضغط «إضافة حساب» والصق التوكن.", 14f, MUTED))
        for (i in 0 until list.length()) {
            val a = list.getJSONObject(i)
            val on = i == selected()
            accountBox.addView(text((if (on) "●  " else "○  ") + a.getString("repo") + if (a.optBoolean("private")) "  🔒" else "",
                15f, if (on) ACCENT else TEXT).apply {
                setPadding(dp(6), dp(10), dp(6), dp(10))
                setOnClickListener { if (!busy) { prefs.edit().putInt("sel", i).apply(); showAccounts() } }
                setOnLongClickListener { if (!busy) confirmRemove(i); true }
            })
        }
    }

    private fun confirmRemove(i: Int) {
        AlertDialog.Builder(this).setMessage("تمسح الحساب ده من التطبيق؟")
            .setPositiveButton("امسح") { _, _ ->
                val a = accounts(); a.remove(i)
                prefs.edit().putString("accounts", a.toString()).putInt("sel", 0).apply(); showAccounts()
            }.setNegativeButton("إلغاء", null).show()
    }

    private fun addAccount() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0); layoutDirection = View.LAYOUT_DIRECTION_RTL }
        val token = EditText(this).apply { hint = "الصق توكن GitHub"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        val repo = EditText(this).apply { hint = "اسم المستودع"; setText("video-drop") }
        val priv = Switch(this).apply { text = "مستودع خاص (الرابط مش هيفتح غير بالتوكن)" }
        box.addView(token); box.addView(repo); box.addView(priv)
        AlertDialog.Builder(this).setTitle("إضافة حساب").setView(box)
            .setPositiveButton("إضافة") { _, _ ->
                val t = token.text.toString().trim(); val r = repo.text.toString().trim().ifEmpty { "video-drop" }
                if (t.isEmpty()) { toast("الصق التوكن"); return@setPositiveButton }
                status.text = "بتأكد من الحساب…"
                Thread {
                    try {
                        val owner = GitHub.login(t)
                        GitHub.ensureRepo(t, owner, r, priv.isChecked)
                        runOnUiThread {
                            val a = accounts()
                            a.put(JSONObject().put("token", t).put("repo", "$owner/$r").put("private", priv.isChecked))
                            prefs.edit().putString("accounts", a.toString()).putInt("sel", a.length() - 1).apply()
                            showAccounts(); status.text = "تم ربط $owner ✅"
                        }
                    } catch (e: Throwable) { runOnUiThread { status.text = "فشل: ${e.message}" } }
                }.start()
            }.setNegativeButton("إلغاء", null).show()
    }

    // ---------- الفيديو ----------
    private fun picked(u: Uri) {
        uri = u
        mime = contentResolver.getType(u) ?: "application/octet-stream"
        name = u.lastPathSegment?.substringAfterLast('/') ?: "file.bin"
        var size = 0L
        try {
            contentResolver.query(u, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME); if (n >= 0) name = c.getString(n) ?: name
                    val s = c.getColumnIndex(OpenableColumns.SIZE); if (s >= 0) size = c.getLong(s)
                }
            }
        } catch (_: Throwable) {}
        fileLabel.text = "📄 $name\n${mb(size)}"
        resultCard.visibility = View.GONE; status.text = ""; bar.progress = 0
        uploadBtn.isEnabled = true; uploadBtn.alpha = 1f
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1 && resultCode == RESULT_OK) data?.data?.let { picked(it) }
    }

    private fun setBusy(b: Boolean) {
        busy = b
        uploadBtn.isEnabled = !b && uri != null; uploadBtn.alpha = if (uploadBtn.isEnabled) 1f else 0.4f
        pickBtn.isEnabled = !b; fast.isEnabled = !b
        bar.visibility = if (b) View.VISIBLE else View.GONE
        if (b) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun start() {
        val u = uri ?: return
        val acc = current() ?: run { addAccount(); return }
        setBusy(true); resultCard.visibility = View.GONE; bar.progress = 0
        val tmp = File(cacheDir, "upload.mp4").apply { delete() }
        if (fast.isChecked && mime.startsWith("video/")) {
            status.text = "بضغط الفيديو…"
            Compressor.compress(this, u, tmp, { p -> bar.progress = p; status.text = "بضغط الفيديو… $p%" }) { ok ->
                upload(acc, u, if (ok && tmp.length() > 0) tmp else null)
            }
        } else upload(acc, u, null)
    }

    /** compressed = null يعني ارفع الأصل. لو الضغط طلع أكبر من الأصل بنرفع الأصل. */
    private fun upload(acc: JSONObject, original: Uri, compressed: File?) {
        status.text = "بجهّز الرفع…"; bar.progress = 0
        Thread {
            var release: GitHub.Release? = null
            val token = acc.getString("token"); val repo = acc.getString("repo")
            var copy: File? = null
            try {
                var origSize = contentResolver.openAssetFileDescriptor(original, "r")?.use { it.length } ?: -1L
                var src: File? = compressed
                if (origSize <= 0) {   // المصدر لا يعطي الحجم: ننسخه مؤقتاً
                    val f = File(cacheDir, "original.bin")
                    contentResolver.openInputStream(original)!!.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
                    copy = f; origSize = f.length()
                }
                if (src != null && src.length() >= origSize) src = null
                val file = src ?: copy
                val size = file?.length() ?: origSize
                val fileName = if (src != null) name.substringBeforeLast('.') + "_small.mp4" else name
                val type = if (src != null) "video/mp4" else mime
                if (size >= 2L * 1024 * 1024 * 1024) throw RuntimeException("الملف أكبر من 2 جيجا، وده أقصى حجم في GitHub")
                val rel = GitHub.createRelease(token, repo, "clip-" + SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date()))
                release = rel
                val t0 = System.currentTimeMillis(); var last = 0L
                val input = file?.inputStream() ?: contentResolver.openInputStream(original)!!
                val url = input.use { stream ->
                    GitHub.upload(token, rel.uploadUrl, safeName(fileName), type, stream, size) { done ->
                        val now = System.currentTimeMillis()
                        if (now - last > 200 || done == size) {
                            last = now
                            val pct = (done * 100 / size).toInt()
                            val speed = String.format(Locale.US, "%.1f", done / 1048576.0 / maxOf(0.001, (now - t0) / 1000.0))
                            runOnUiThread { bar.progress = pct; status.text = "برفع… $pct%  •  $speed MB/s  •  ${mb(size)}" }
                        }
                    }
                }
                runOnUiThread {
                    setBusy(false); status.text = "تم الرفع ✅"
                    linkText.text = url; resultCard.visibility = View.VISIBLE; copyLink()
                }
            } catch (e: Throwable) {
                release?.let { GitHub.deleteRelease(token, repo, it.id) }
                runOnUiThread { setBusy(false); status.text = "فشل: ${e.message}\nاضغط «ارفع» تاني." }
            } finally {
                compressed?.delete(); copy?.delete()
            }
        }.start()
    }

    /** GitHub بيغيّر الأسماء العربية والرموز، فنحوّلها لاسم آمن مع الحفاظ على الامتداد. */
    private fun safeName(n: String): String {
        if (n.all { it.code < 128 && (it.isLetterOrDigit() || it in "._-") }) return n
        val ext = n.substringAfterLast('.', "").filter { it.code < 128 && it.isLetterOrDigit() }
        return "file_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + if (ext.isEmpty()) "" else ".$ext"
    }

    private fun copyLink() {
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("link", linkText.text))
        toast("الرابط اتنسخ ✅")
    }

    // ---------- الواجهة ----------
    private val BG = 0xFF0B1020.toInt()
    private val CARD = 0xFF161D33.toInt()
    private val TEXT = 0xFFF2F4FF.toInt()
    private val MUTED = 0xFF98A2C3.toInt()
    private val ACCENT = 0xFF4DE1C1.toInt()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun mb(b: Long) = if (b <= 0) "" else "%.1f MB".format(Locale.US, b / 1048576.0)
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private fun text(s: String, size: Float, color: Int) = TextView(this).apply { text = s; textSize = size; setTextColor(color); textAlignment = View.TEXT_ALIGNMENT_VIEW_START }

    private fun round(colors: IntArray, radius: Int) =
        GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply { cornerRadius = dp(radius).toFloat() }

    private fun button(s: String, colors: IntArray, fg: Int, onClick: () -> Unit) = Button(this).apply {
        text = s; textSize = 16f; setTextColor(fg); isAllCaps = false; typeface = Typeface.DEFAULT_BOLD
        background = round(colors, 16); stateListAnimator = null; setPadding(dp(12), dp(14), dp(12), dp(14))
        setOnClickListener { onClick() }
    }

    private fun card(vararg children: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; background = round(intArrayOf(CARD, CARD), 20); setPadding(dp(16), dp(14), dp(16), dp(16))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) }
        children.forEach { addView(it) }
    }

    private fun spaced(v: View) = v.apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) } }

    private fun buildUi() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(24), dp(18), dp(32)); layoutDirection = View.LAYOUT_DIRECTION_RTL }

        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = round(intArrayOf(0xFF6D4AFF.toInt(), 0xFF1FB6FF.toInt()), 24); setPadding(dp(20), dp(22), dp(20), dp(22))
            addView(text("ارفع أي ملف", 28f, Color.WHITE).apply { typeface = Typeface.DEFAULT_BOLD })
            addView(text("فيديو، صورة، APK، أو أي ملف. اختاره واضغط ارفع.", 14f, 0xFFE8ECFF.toInt()))
        })

        accountBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(card(text("الحساب", 13f, MUTED), accountBox,
            spaced(button("➕ إضافة حساب", intArrayOf(0xFF26304F.toInt(), 0xFF26304F.toInt()), TEXT) { if (!busy) addAccount() }),
            text("اضغط مطوّلاً على حساب لمسحه.", 12f, MUTED)))

        fileLabel = text("مفيش ملف مختار", 15f, TEXT)
        pickBtn = button("📂 اختيار ملف", intArrayOf(0xFF26304F.toInt(), 0xFF26304F.toInt()), TEXT) {
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE), 1)
        }
        fast = Switch(this).apply { text = "ضغط الفيديو قبل الرفع (أسرع)"; textSize = 15f; setTextColor(TEXT); isChecked = prefs.getBoolean("fast", true)
            setOnCheckedChangeListener { _, c -> prefs.edit().putBoolean("fast", c).apply() } }
        root.addView(card(fileLabel, spaced(pickBtn), spaced(fast)))

        uploadBtn = button("⬆ ارفع", intArrayOf(0xFF4DE1C1.toInt(), 0xFF3BC8F5.toInt()), 0xFF06121A.toInt()) { start() }
        uploadBtn.isEnabled = false; uploadBtn.alpha = 0.4f
        uploadBtn.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) }
        root.addView(uploadBtn)

        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; visibility = View.GONE }
        root.addView(spaced(bar))
        status = text("", 14f, MUTED).apply { gravity = Gravity.CENTER_HORIZONTAL }
        root.addView(spaced(status))

        linkText = text("", 13f, ACCENT).apply { setTextIsSelectable(true); textDirection = View.TEXT_DIRECTION_LTR }
        resultCard = card(text("الرابط", 13f, MUTED), linkText,
            spaced(button("📋 نسخ الرابط", intArrayOf(0xFF26304F.toInt(), 0xFF26304F.toInt()), TEXT) { copyLink() }),
            spaced(button("↗ إرسال لأي تطبيق", intArrayOf(0xFF6D4AFF.toInt(), 0xFF6D4AFF.toInt()), Color.WHITE) {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, linkText.text.toString()), "إرسال الرابط"))
            }))
        resultCard.visibility = View.GONE
        root.addView(resultCard)

        setContentView(ScrollView(this).apply { setBackgroundColor(BG); addView(root) })
        window.statusBarColor = BG; window.navigationBarColor = BG
    }
}
