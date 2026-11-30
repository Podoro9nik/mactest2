package app.chiikawizator

import android.app.Activity
import android.app.Instrumentation
import android.content.ClipData
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONTokener
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.io.File

/** Real Android System WebView + Kotlin bridge, explicitly offline and with isolated local files. */
@RunWith(AndroidJUnit4::class)
class AppFlowTest {
    private lateinit var scenario: ActivityScenario<MainActivity>
    @Before fun start() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java).putExtra("offline", true))
        waitFor("window.__CHIIKAWIZATOR_READY__?.ready === true")
        js("document.querySelector('#language').value='en';document.querySelector('#language').dispatchEvent(new Event('change'))")
    }
    @After fun close() { if (::scenario.isInitialized) scenario.close() }
    private fun js(code: String): String {
        val done = CountDownLatch(1); var value = "null"
        scenario.onActivity { it.studioWebView.evaluateJavascript(code) { result -> value = result; done.countDown() } }
        assertTrue("WebView evaluation timed out", done.await(10, TimeUnit.SECONDS))
        return value
    }
    private fun text(code: String) = JSONTokener(js(code)).nextValue().toString()
    private fun waitFor(condition: String) {
        val deadline = System.currentTimeMillis() + 20000
        while (System.currentTimeMillis() < deadline) { if (js(condition) == "true") return; Thread.sleep(100) }
        fail("UI condition timed out: $condition")
    }
    private fun screenshot(name: String) {
        Thread.sleep(400)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "verification-v5").apply { mkdirs() }
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
        try { File(directory, "$name.png").outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) } }
        finally { bitmap.recycle() }
    }

    @Test fun animeMobileShellFontsAndAllLocalesBootWithoutDesktopChrome() {
        assertEquals("true", js("window.__CHIIKAWIZATOR_READY__.anime && window.__CHIIKAWIZATOR_READY__.platform==='android'"))
        assertEquals("none", text("getComputedStyle(document.querySelector('.titlebar')).display"))
        assertEquals("10", js("document.querySelectorAll('[data-character]').length"))
        for (locale in listOf("ru", "en", "ja")) {
            js("document.querySelector('#language').value='$locale';document.querySelector('#language').dispatchEvent(new Event('change'))")
            assertEquals(locale, text("document.documentElement.lang"))
            assertEquals("true", js("document.fonts.check('16px '+(document.documentElement.lang==='ja'?'ChiikawaJP':'Chiikawa'))"))
            assertEquals("false", js("/Elyum|Codex|Subscription|Skills|Навыки/.test(document.body.innerText)"))
            screenshot("create-$locale")
        }
        assertEquals("true", js("document.querySelector('#generate').disabled"))
        assertEquals("true", js("document.documentElement.scrollWidth <= innerWidth"))
    }

    @Test fun ideasAndNavigationKeepDescriptionAndSelection() {
        js("document.querySelector('#idea-buttons button').click();document.querySelector('[data-character=furuhonya]').click()")
        val description = text("document.querySelector('#description').value")
        assertTrue(description.length > 10)
        js("document.querySelector('[data-view=history]').click();document.querySelector('[data-view=settings]').click()")
        assertEquals("false", js("document.querySelector('#view-settings').hidden"))
        js("document.querySelector('#settings-language').value='ja';document.querySelector('#settings-language').dispatchEvent(new Event('change'));document.querySelector('[data-view=create]').click()")
        assertEquals(description, text("document.querySelector('#description').value"))
        assertEquals("true", text("document.querySelector('[data-character=furuhonya]').getAttribute('aria-pressed')"))
    }

    @Test fun photoModeAndNativePickerAreAvailableWithSeparateCreatureMode() {
        js("document.querySelector('#mode-photo').click()")
        assertEquals("false", js("document.querySelector('#photo-inputs').hidden"))
        assertEquals("true", js("document.querySelector('[name=photoStyle][value=classic]').checked"))
        js("document.querySelector('[name=photoStyle][value=creature]').click()")
        assertEquals("true", js("document.querySelector('[name=photoStyle][value=creature]').checked"))
        assertTrue(text("document.querySelector('#photo-style-help').textContent").isNotBlank())
        assertEquals("function", text("typeof ChiikawizatorAndroid.postMessage"))
        screenshot("photo-mode")
    }

    @Test fun nativeMultiPhotoResultImportsBothSourcesAndKeepsThemAcrossLanguageSwitch() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val fixture = File(context.filesDir, "images/selection-test.png").apply { parentFile!!.mkdirs() }
        val bitmap = Bitmap.createBitmap(320, 480, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(250, 220, 230)) }
        try { fixture.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } } finally { bitmap.recycle() }
        val second = File(fixture.parentFile, "selection-test-2.png").apply { writeBytes(fixture.readBytes()) }
        val uris = listOf(fixture, second).map { FileProvider.getUriForFile(context, "app.chiikawizator.files", it) }
        val result = Intent().apply {
            data = uris[0]
            clipData = ClipData.newUri(context.contentResolver, "Photos", uris[0]).apply { addItem(ClipData.Item(uris[1])) }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val filter = IntentFilter(Intent.ACTION_GET_CONTENT).apply { addCategory(Intent.CATEGORY_OPENABLE); addDataType("image/*") }
        val monitor = instrumentation.addMonitor(filter, Instrumentation.ActivityResult(Activity.RESULT_OK, result), true)
        try {
            js("document.querySelector('#mode-photo').click();document.querySelector('#add-photos').click()")
            waitFor("document.querySelectorAll('.photo-thumb').length===2")
            val paths = mutableListOf<String>()
            var repository: StudioRepository? = null
            scenario.onActivity { paths += it.studioModel.importedPaths; repository = it.studioModel.repository }
            assertEquals(2, paths.size)
            for (path in paths) {
                assertTrue(File(path).isFile)
                val prepared = repository!!.prepareReference(path)
                assertTrue(prepared.isNotEmpty() && prepared.size <= MAX_REFERENCE_IMAGE_BYTES)
                assertEquals(0xff, prepared[0].toInt() and 255)
            }
            js("document.querySelector('#language').value='ja';document.querySelector('#language').dispatchEvent(new Event('change'))")
            assertEquals("2", js("document.querySelectorAll('.photo-thumb').length"))
            screenshot("photo-two-imported")
        } finally { instrumentation.removeMonitor(monitor); fixture.delete(); second.delete() }
    }

    @Test fun localOriginalDisplaysFromHistoryAndSavesThroughKotlinBridge() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val image = File(context.filesDir, "offline-verification/images/r_verification.png").apply { parentFile!!.mkdirs() }
        val bitmap = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(230, 245, 251)) }
        try { image.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } } finally { bitmap.recycle() }
        // A legacy original also verifies that upgrades keep readable local history without contacting its old provider.
        val job = org.json.JSONObject().put("id", "g_verifyoriginal").put("status", "completed")
            .put("description", "Local verification drawing").put("imagePath", image.absolutePath)
            .put("createdAt", "2026-11-30T12:00:00Z")
        File(context.filesDir, "offline-verification/jobs.json").writeText(org.json.JSONArray().put(job).toString())
        scenario.close()
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java).putExtra("offline", true))
        waitFor("window.__CHIIKAWIZATOR_READY__?.ready===true")
        js("document.querySelector('[data-view=history]').click()")
        waitFor("document.querySelector('.history-card img')!==null")
        screenshot("history-local-original")
        js("document.querySelector('.history-card').click()")
        waitFor("!document.querySelector('#result-image').hidden && document.querySelector('#result-image').naturalWidth===320")
        assertEquals("false", js("document.querySelector('#export').disabled"))
        js("document.querySelector('.result-pane').scrollIntoView();document.querySelector('#export').click()")
        waitFor("!document.querySelector('#toast').hidden")
        screenshot("result-local-original")
        // No generation or paid request is available in this explicitly offline session.
        assertEquals("true", js("document.querySelector('#generate').disabled"))
    }

    @Test fun balanceControlStaysVisibleAndPageScrollsOnSmallScreens() {
        for (page in listOf("create", "history", "settings")) {
            js("document.querySelector('[data-view=$page]').click()")
            assertEquals("true", js("document.querySelector('#refresh-balance').getBoundingClientRect().height >= 44"))
            assertEquals("false", js("document.querySelector('#balance-value').hidden"))
        }
        js("document.querySelector('[data-view=create]').click();document.querySelector('details.advanced').open=true;document.querySelector('#main').scrollTop=10000")
        assertEquals("true", js("document.querySelector('#main').scrollTop>0"))
        assertEquals("true", js("document.documentElement.scrollWidth <= innerWidth"))
    }

    @Test fun nativeBridgeRejectsForeignOriginsAndArbitraryCommands() {
        assertTrue(MainActivity.trustedOrigin(Uri.parse(MainActivity.ORIGIN)))
        assertFalse(MainActivity.trustedOrigin(Uri.parse("https://appassets.androidplatform.net.evil.example")))
        assertFalse(MainActivity.trustedOrigin(Uri.parse("http://appassets.androidplatform.net")))
        assertFalse(MainActivity.trustedOrigin(Uri.parse("https://user@appassets.androidplatform.net")))
        scenario.onActivity {
            assertFalse(it.studioWebView.settings.allowFileAccess)
            assertFalse(it.studioWebView.settings.allowContentAccess)
            assertTrue(it.studioModel.offline)
        }
        js("window.__securityResponse=null;const original=ChiikawizatorAndroid.onmessage;ChiikawizatorAndroid.onmessage=e=>{const m=JSON.parse(e.data);if(m.id==='9999')window.__securityResponse=m;else original(e)};ChiikawizatorAndroid.postMessage(JSON.stringify({id:'9999',command:'read_secret',args:{}}))")
        waitFor("window.__securityResponse!==null")
        assertEquals("invalid_request", text("window.__securityResponse.error"))
    }
}
