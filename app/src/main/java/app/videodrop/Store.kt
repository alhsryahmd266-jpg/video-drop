package app.videodrop

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** تخزين الحسابات. commit() (وليس apply) حتى لا يضيع التوكن لو النظام قفل التطبيق فجأة. */
object Store {
    private fun p(c: Context) = c.getSharedPreferences("video_drop", Context.MODE_PRIVATE)

    fun accounts(c: Context): JSONArray = try {
        JSONArray(p(c).getString("accounts", "[]")).also { a ->
            for (i in 0 until a.length()) a.getJSONObject(i).let { if (it.optString("login").isEmpty()) it.put("login", it.optString("repo").substringBefore('/')) }
        }
    } catch (_: Throwable) { JSONArray() }
    fun selected(c: Context) = p(c).getInt("sel", 0).coerceIn(0, maxOf(0, accounts(c).length() - 1))
    fun current(c: Context): JSONObject? = accounts(c).optJSONObject(selected(c))
    /** يدعم الحسابات المحفوظة من النسخ القديمة (كانت تخزن "repo"). */
    fun label(a: JSONObject): String = a.optString("login").ifEmpty { a.optString("repo").substringBefore('/') }

    fun select(c: Context, i: Int) { p(c).edit().putInt("sel", i).commit() }

    fun add(c: Context, token: String, login: String) {
        val old = accounts(c); val a = JSONArray()
        for (i in 0 until old.length()) if (label(old.getJSONObject(i)) != login) a.put(old.getJSONObject(i))
        a.put(JSONObject().put("token", token).put("login", login))
        p(c).edit().putString("accounts", a.toString()).putInt("sel", a.length() - 1).remove("draft").commit()
    }

    fun remove(c: Context, i: Int) { val a = accounts(c); a.remove(i); p(c).edit().putString("accounts", a.toString()).putInt("sel", 0).commit() }

    /** توكن لسه بيتحقق منه: يفضل محفوظ لو التحقق فشل بسبب النت. */
    var Context.draft: String
        get() = p(this).getString("draft", "") ?: ""
        set(v) { p(this).edit().putString("draft", v).commit() }
    var Context.compress: Boolean
        get() = p(this).getBoolean("compress2", false)
        set(v) { p(this).edit().putBoolean("compress2", v).commit() }
    var Context.lastLink: String
        get() = p(this).getString("link", "") ?: ""
        set(v) { p(this).edit().putString("link", v).commit() }
    var Context.lastStatus: String
        get() = p(this).getString("status", "") ?: ""
        set(v) { p(this).edit().putString("status", v).commit() }
}
