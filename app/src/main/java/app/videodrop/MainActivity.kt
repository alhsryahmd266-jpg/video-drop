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
import android.os.Build
import android.os.Bundle
import app.videodrop.Store.compress
import app.videodrop.Store.draft
import app.videodrop.Store.lastLink
import app.videodrop.Store.lastStatus
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.*
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var accountBox: LinearLayout
    private lateinit var fileLabel: TextView
    private lateinit var pickBtn: Button
    private lateinit var uploadBtn: Button
    private lateinit var stopBtn: Button
    private lateinit var fast: Switch
    private lateinit var bar: ProgressBar
    private lateinit var status: TextView
    private lateinit var resultCard: LinearLayout
    private lateinit var linkText: TextView

    private var uri: Uri? = null
    private var name = "file.bin"
    private var mime = "application/octet-stream"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        showAccounts()
        if (Upload.busy.not() && lastStatus.startsWith("برفع")) lastStatus = "الرفع اللي فات اتقطع. اضغط ارفع تاني."
        incoming(intent)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 2)
    }

    override fun onResume() { super.onResume(); Upload.listener = { render() }; render() }
    override fun onPause() { Upload.listener = null; super.onPause() }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); incoming(intent) }

    private fun incoming(i: Intent?) {
        if (i?.action != Intent.ACTION_SEND || (i.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return
        @Suppress("DEPRECATION")
        val u = i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM) ?: return
        if (!Upload.busy) { lastLink = ""; lastStatus = "" }
        picked(u)
    }

    // ---------- الحسابات ----------
    private fun showAccounts() {
        accountBox.removeAllViews()
        val list = Store.accounts(this)
        if (list.length() == 0) accountBox.addView(text("مفيش حساب لسه. اضغط «إضافة حساب» والصق التوكن.", 14f, MUTED))
        for (i in 0 until list.length()) {
            val a = list.getJSONObject(i)
            val on = i == Store.selected(this)
            accountBox.addView(text((if (on) "●  " else "○  ") + Store.label(a), 16f, if (on) ACCENT else TEXT).apply {
                setPadding(dp(6), dp(10), dp(6), dp(10))
                setOnClickListener { Store.select(this@MainActivity, i); showAccounts() }
                setOnLongClickListener { confirmRemove(i); true }
            })
        }
    }

    private fun confirmRemove(i: Int) {
        AlertDialog.Builder(this).setMessage("تمسح الحساب ده من التطبيق؟")
            .setPositiveButton("امسح") { _, _ -> Store.remove(this, i); showAccounts() }
            .setNegativeButton("إلغاء", null).show()
    }

    private fun addAccount() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val token = EditText(this).apply { hint = "الصق توكن GitHub"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD; setText(draft) }
        box.addView(token)
        AlertDialog.Builder(this).setTitle("حساب جديد").setView(box)
            .setPositiveButton("حفظ") { _, _ -> verify(token.text.toString().replace("\\s".toRegex(), "")) }
            .setNegativeButton("إلغاء", null).show()
    }

    private fun verify(t: String) {
        if (t.isEmpty()) { toast("الصق التوكن"); return }
        draft = t
        status.text = "بتأكد من التوكن…"
        val app = applicationContext
        Thread {
            try {
                val login = GitHub.login(t)
                Store.add(app, t, login)
                Upload.main.post { showAccounts(); status.text = "تم حفظ حساب $login ✅" }
            } catch (e: Throwable) { Upload.main.post { status.text = "فشل: ${e.message}" } }
        }.start()
    }

    // ---------- الملف ----------
    private fun picked(u: Uri) {
        uri = u
        mime = contentResolver.getType(u) ?: "application/octet-stream"
        name = u.lastPathSegment?.substringAfterLast('/') ?: "file.bin"
        if (u.scheme == "file") mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "")) ?: mime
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
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1 && resultCode == RESULT_OK) data?.data?.let { picked(it) }
    }

    private fun pick() {
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE), 1)
    }

    private fun start() {
        if (Upload.busy) { toast("فيه رفع شغال دلوقتي"); return }
        val u = uri ?: run { toast("اختار ملف الأول"); pick(); return }
        val acc = Store.current(this) ?: run { addAccount(); return }
        val i = Intent(this, UploadService::class.java).setData(u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .putExtra("token", acc.getString("token")).putExtra("mime", mime).putExtra("name", name).putExtra("compress", fast.isChecked)
        try {
            Upload.busy = true; lastLink = ""; lastStatus = "بجهّز…"; Upload.pct = 0
            startForegroundService(i)
        } catch (e: Throwable) { Upload.busy = false; lastStatus = "فشل: ${e.message}" }
        render()
    }

    /** يعرض حالة الرفع (حتى لو قفلت التطبيق ورجعت). */
    private fun render() {
        status.text = lastStatus
        bar.visibility = if (Upload.busy) View.VISIBLE else View.GONE
        bar.progress = Upload.pct
        stopBtn.visibility = if (Upload.busy) View.VISIBLE else View.GONE
        val link = lastLink
        if (!Upload.busy && link.isNotEmpty()) {
            val fresh = resultCard.visibility != View.VISIBLE || linkText.text.toString() != link
            linkText.text = link; resultCard.visibility = View.VISIBLE
            if (fresh && hasWindowFocus()) copyLink()
        } else resultCard.visibility = View.GONE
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
            spaced(button("➕ إضافة حساب", intArrayOf(0xFF26304F.toInt(), 0xFF26304F.toInt()), TEXT) { addAccount() }),
            text("اضغط مطوّلاً على حساب لمسحه.", 12f, MUTED)))

        fileLabel = text("مفيش ملف مختار", 15f, TEXT)
        pickBtn = button("📂 اختيار ملف", intArrayOf(0xFF26304F.toInt(), 0xFF26304F.toInt()), TEXT) { pick() }
        fast = Switch(this).apply { text = "ضغط الفيديو قبل الرفع (اختياري)"; textSize = 15f; setTextColor(TEXT); isChecked = compress
            setOnCheckedChangeListener { _, c -> compress = c } }
        root.addView(card(fileLabel, spaced(pickBtn), spaced(fast)))

        uploadBtn = button("⬆ ارفع", intArrayOf(0xFF4DE1C1.toInt(), 0xFF3BC8F5.toInt()), 0xFF06121A.toInt()) { start() }
        uploadBtn.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) }
        root.addView(uploadBtn)
        stopBtn = button("⏹ إيقاف", intArrayOf(0xFFE5484D.toInt(), 0xFFE5484D.toInt()), Color.WHITE) {
            startService(Intent(this, UploadService::class.java).setAction("stop"))
        }
        stopBtn.visibility = View.GONE
        root.addView(spaced(stopBtn))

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
