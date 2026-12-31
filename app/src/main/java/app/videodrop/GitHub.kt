package app.videodrop

import org.json.JSONObject
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** كل الاتصال بـ GitHub. التوكن يُرسل إلى خوادم GitHub فقط. */
object GitHub {
    /** اتصال الرفع الحالي، عشان زر الإيقاف يقطعه. */
    @Volatile var active: HttpURLConnection? = null

    fun uploadedUrl(token: String, repo: String, releaseId: Long, size: Long): String? = try {
        val (code, t) = read(open("https://api.github.com/repos/$repo/releases/$releaseId/assets", token))
        val a = if (code == 200) org.json.JSONArray(t) else org.json.JSONArray()
        (0 until a.length()).map { a.getJSONObject(it) }
            .firstOrNull { it.getString("state") == "uploaded" && it.getLong("size") == size }?.getString("browser_download_url")
    } catch (_: Throwable) { null }

    private fun open(url: String, token: String, method: String = "GET"): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 30_000; readTimeout = 180_000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/vnd.github+json")
        }

    private fun read(c: HttpURLConnection): Pair<Int, String> {
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        return code to text
    }

    private fun send(c: HttpURLConnection, body: JSONObject): Pair<Int, String> {
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        return read(c)
    }

    private fun explain(code: Int) = when (code) {
        401 -> "التوكن غلط أو منتهي"
        403 -> "التوكن مالوش صلاحية"
        404 -> "الحساب أو المستودع مش موجود، أو التوكن مالوش صلاحية عليه"
        422 -> "GitHub رفض الطلب"
        else -> "خطأ من GitHub"
    } + " ($code)"

    fun login(token: String): String {
        val (code, t) = read(open("https://api.github.com/user", token))
        if (code != 200) throw RuntimeException(explain(code))
        return JSONObject(t).getString("login")
    }

    const val REPO = "video-drop"

    /** يتأكد إن مستودع الرفع موجود في حساب صاحب التوكن، ولو مش موجود ينشئه. */
    fun ensureRepo(token: String, owner: String) {
        val (code, _) = read(open("https://api.github.com/repos/$owner/$REPO", token))
        if (code == 200) return
        if (code != 404) throw RuntimeException(explain(code))
        val (c2, _) = send(open("https://api.github.com/user/repos", token, "POST"),
            JSONObject().put("name", REPO).put("auto_init", true))
        if (c2 !in 200..299) throw RuntimeException("التوكن ما يقدرش ينشئ مستودع. اعمل توكن classic بصلاحية public_repo: " + explain(c2))
    }

    class Release(val id: Long, val uploadUrl: String, val tag: String)

    fun createRelease(token: String, repo: String, tag: String): Release {
        val (code, t) = send(open("https://api.github.com/repos/$repo/releases", token, "POST"),
            JSONObject().put("tag_name", tag).put("name", tag))
        if (code !in 200..299) throw RuntimeException(explain(code))
        val j = JSONObject(t)
        return Release(j.getLong("id"), j.getString("upload_url").substringBefore("{"), tag)
    }

    fun deleteRelease(token: String, repo: String, id: Long, tag: String) {
        try { open("https://api.github.com/repos/$repo/releases/$id", token, "DELETE").responseCode } catch (_: Throwable) {}
        try { open("https://api.github.com/repos/$repo/git/refs/tags/$tag", token, "DELETE").responseCode } catch (_: Throwable) {}
    }

    /** رفع بطول معروف (GitHub يحتاج Content-Length) مع تقرير التقدّم. */
    fun upload(token: String, url: String, name: String, mime: String, input: InputStream, size: Long,
               onProgress: (Long) -> Unit): String {
        val c = open("$url?name=${URLEncoder.encode(name, "UTF-8")}", token, "POST")
        active = c
        // رفع كبير بياخد وقت. مهلة 3 دقايق كانت بتقطع أي ملف فوق ~380 ميجا
        // (اتأكدنا من السجل: 38 ميجا في 18 ثانية = 2.2 ميجا/ث، يعني 400 ميجا = 3 دقايق بالظبط).
        c.connectTimeout = 60_000
        c.readTimeout = 60 * 60_000
        c.doOutput = true
        c.setRequestProperty("Content-Type", mime)
        c.setFixedLengthStreamingMode(size)
        c.outputStream.use { out ->
            val buf = ByteArray(256 * 1024)
            var done = 0L
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                done += n
                onProgress(done)
            }
        }
        val (code, t) = read(c)
        if (code !in 200..299) throw RuntimeException(explain(code))
        return JSONObject(t).getString("browser_download_url")
    }
}
