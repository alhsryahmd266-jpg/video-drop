package app.videodrop

import android.content.Intent
import android.net.Uri
import android.os.StrictMode
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.*
import androidx.test.espresso.matcher.ViewMatchers.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.videodrop.Store.compress
import app.videodrop.Store.lastLink
import app.videodrop.Store.lastStatus
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** اختبار حقيقي: يضغط الأزرار ويرفع ملفات فعلاً على GitHub ثم يمسحها. */
@RunWith(AndroidJUnit4::class)
class E2ETest {
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val token get() = InstrumentationRegistry.getArguments().getString("token") ?: ""

    private fun waitUntil(seconds: Int, what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (!cond()) {
            if (System.currentTimeMillis() > end) fail("timeout: $what / ${ctx.lastStatus}")
            Thread.sleep(500)
        }
    }

    @Test fun step1_addAccountThroughButtons() {
        assertTrue("no token", token.isNotEmpty())
        ActivityScenario.launch(MainActivity::class.java).use {
            onView(withText("➕ إضافة حساب")).perform(scrollTo(), click())
            onView(withHint("الصق توكن GitHub")).perform(replaceText(token), closeSoftKeyboard())
            onView(withText("حفظ")).perform(click())
            waitUntil(60, "account saved") { Store.current(ctx)?.optString("login")?.isNotEmpty() == true }
            Log.i("E2E", "account saved: " + Store.current(ctx)!!.optString("login"))
        }
    }

    // يعمل في تشغيل جديد بعد force-stop: لو الحساب ضاع يفشل
    @Test fun step2_persistedAndUploads38MB() {
        assertNotNull("account lost after restart", Store.current(ctx))
        val f = File(ctx.filesDir, "big.bin")
        f.outputStream().use { o -> val b = ByteArray(1 shl 20); val r = java.util.Random(1); repeat(38) { r.nextBytes(b); o.write(b) } }
        upload(f, false)
    }

    @Test fun step3_videoWithCompression() {
        val f = File(ctx.filesDir, "test.mp4")
        assertTrue("no test video", f.length() > 0)
        upload(f, true)
    }

    @Test fun step4_stopButtonStopsUpload() {
        val f = File(ctx.filesDir, "huge.bin")
        java.io.RandomAccessFile(f, "rw").use { it.setLength(400L * 1024 * 1024) }
        StrictMode.setVmPolicy(StrictMode.VmPolicy.Builder().build())
        ctx.compress = false; ctx.lastLink = ""; ctx.lastStatus = ""
        val share = Intent(ctx, MainActivity::class.java).setAction(Intent.ACTION_SEND).setType("*/*")
            .putExtra(Intent.EXTRA_STREAM, Uri.fromFile(f))
        ActivityScenario.launch<MainActivity>(share).use {
            onView(withText("⬆ ارفع")).perform(scrollTo(), click())
            waitUntil(120, "upload started") { Upload.pct > 0 && ctx.lastStatus.startsWith("برفع") }
            onView(withText("⏹ إيقاف")).perform(scrollTo(), click())
            waitUntil(60, "stopped") { !Upload.busy }
        }
        Log.i("E2E", "stop button -> ${ctx.lastStatus}")
        assertTrue(ctx.lastStatus, ctx.lastStatus.startsWith("اتوقف"))
        Thread.sleep(8000)
        assertFalse("restarted by itself", Upload.busy)
        assertEquals("", ctx.lastLink)
        f.delete()
    }

    private fun upload(f: File, withCompression: Boolean) {
        StrictMode.setVmPolicy(StrictMode.VmPolicy.Builder().build())
        ctx.compress = withCompression
        ctx.lastLink = ""; ctx.lastStatus = ""
        val share = Intent(ctx, MainActivity::class.java).setAction(Intent.ACTION_SEND).setType("*/*")
            .putExtra(Intent.EXTRA_STREAM, Uri.fromFile(f))
        val t0 = System.currentTimeMillis()
        ActivityScenario.launch<MainActivity>(share).use {
            onView(withText("⬆ ارفع")).perform(scrollTo(), click())
        } // الشاشة اتقفلت هنا: الرفع لازم يكمل في الخدمة
        waitUntil(600, "upload finished") { !Upload.busy && ctx.lastStatus.isNotEmpty() }
        Log.i("E2E", "${f.name} ${f.length()} bytes -> ${ctx.lastStatus} in ${(System.currentTimeMillis() - t0) / 1000}s compressed=${Upload.compressed}")
        assertTrue(ctx.lastStatus, ctx.lastStatus.startsWith("تم"))
        val link = ctx.lastLink
        assertTrue("no link", link.startsWith("https://github.com/"))

        var got = 0L
        (URL(link).openConnection() as HttpURLConnection).inputStream.use { i ->
            val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; got += n }
        }
        Log.i("E2E", "downloaded back $got bytes")
        if (!Upload.compressed) assertEquals("size mismatch", f.length(), got) else assertTrue(got > 1000)

        ActivityScenario.launch(MainActivity::class.java).use {
            onView(withText(link)).perform(scrollTo())
            onView(withText("📋 نسخ الرابط")).perform(scrollTo(), click())
        }
        cleanup(link)
    }

    private fun cleanup(link: String) {
        val p = link.removePrefix("https://github.com/").split("/")
        val repo = p[0] + "/" + p[1]; val tag = p[4]
        val tk = Store.current(ctx)!!.getString("token")
        val c = URL("https://api.github.com/repos/$repo/releases/tags/$tag").openConnection() as HttpURLConnection
        c.setRequestProperty("Authorization", "Bearer $tk")
        val id = JSONObject(c.inputStream.bufferedReader().readText()).getLong("id")
        GitHub.deleteRelease(tk, repo, id, tag)
    }
}
