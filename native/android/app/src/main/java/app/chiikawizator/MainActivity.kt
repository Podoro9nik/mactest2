package app.chiikawizator

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    lateinit var studioWebView: WebView
        private set
    lateinit var studioModel: StudioViewModel
        private set
    private var replyProxy: JavaScriptReplyProxy? = null
    private val multiplePicker = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { completePick(it) }
    private val singlePicker = registerForActivityResult(ActivityResultContracts.GetContent()) { completePick(listOfNotNull(it)) }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT))
        studioModel = ViewModelProvider(this)[StudioViewModel::class.java]
        studioModel.initialize(intent.getBooleanExtra("offline", false))
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            setContentView(TextView(this).apply {
                text = "Обновите Android System WebView.\nUpdate Android System WebView.\nAndroid System WebViewを更新してください。"
                textSize = 20f; setPadding(32, 48, 32, 32)
                typeface = android.graphics.Typeface.createFromAsset(assets, "ui/assets/fonts/ChiikawaKawaiiJP-Regular.ttf")
            })
            return
        }
        val frame = FrameLayout(this).apply { setBackgroundColor(Color.rgb(255, 250, 243)) }
        studioWebView = WebView(this).apply {
            setBackgroundColor(Color.rgb(255, 250, 243))
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                @Suppress("DEPRECATION")
                allowFileAccessFromFileURLs = false
                @Suppress("DEPRECATION")
                allowUniversalAccessFromFileURLs = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
                mediaPlaybackRequiresUserGesture = true
            }
            isVerticalScrollBarEnabled = false
            webChromeClient = WebChromeClient()
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(studioWebView, false)
        val loader = WebViewAssetLoader.Builder().addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this)).build()
        studioWebView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = !isLocalDocument(request.url)
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                if (!trustedOrigin(request.url) || !request.url.path.orEmpty().startsWith("/assets/ui/")) return blocked()
                val result = loader.shouldInterceptRequest(request.url) ?: return blocked()
                result.responseHeaders = mapOf("Content-Security-Policy" to
                    "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; font-src 'self'; connect-src 'none'; frame-src 'none'; object-src 'none'; base-uri 'none'",
                    "X-Content-Type-Options" to "nosniff")
                return result
            }
        }
        WebViewCompat.addWebMessageListener(studioWebView, "ChiikawizatorAndroid", setOf(ORIGIN)) { _, message, source, mainFrame, proxy ->
            if (!mainFrame || !trustedOrigin(source)) return@addWebMessageListener
            val raw = message.data ?: return@addWebMessageListener
            if (raw.length > 64 * 1024) return@addWebMessageListener
            val value = runCatching { JSONObject(raw) }.getOrNull() ?: return@addWebMessageListener
            val id = value.optString("id")
            if (!id.matches(Regex("[0-9]{1,12}"))) return@addWebMessageListener
            replyProxy = proxy
            val command = value.optString("command")
            val args = value.optJSONObject("args") ?: JSONObject()
            if (command == "pick_images") {
                if (studioModel.pendingPicker != null || studioModel.busy) studioModel.reply(id, error = "generation_in_progress")
                else {
                    studioModel.pendingPicker = id
                    runCatching { if (args.optBoolean("multiple")) multiplePicker.launch("image/*") else singlePicker.launch("image/*") }
                        .onFailure { studioModel.pendingPicker = null; studioModel.reply(id, error = "image_invalid") }
                }
            } else studioModel.execute(id, command, args)
        }
        lifecycleScope.launch { studioModel.messages.collect { replyProxy?.postMessage(it.toString()) } }
        frame.addView(studioWebView, FrameLayout.LayoutParams(-1, -1))
        ViewCompat.setOnApplyWindowInsetsListener(frame) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        setContentView(frame)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                studioWebView.evaluateJavascript("location.hash !== '#create' && location.hash !== ''") { different ->
                    if (different == "true") studioWebView.evaluateJavascript("document.querySelector('[data-view=create]').click()", null)
                    else { isEnabled = false; onBackPressedDispatcher.onBackPressed(); isEnabled = true }
                }
            }
        })
        studioWebView.loadUrl("$ORIGIN/assets/ui/index.html")
    }

    private fun completePick(uris: List<Uri>) {
        val id = studioModel.pendingPicker ?: return
        studioModel.pendingPicker = null
        if (uris.size > 8) { studioModel.reply(id, error = "too_many_photos"); return }
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { JSONArray().apply { uris.distinct().forEach { put(importImage(it)) } } }
                studioModel.reply(id, result)
            } catch (e: Exception) { studioModel.reply(id, error = (e as? StudioException)?.code ?: "image_invalid") }
        }
    }

    private fun importImage(uri: Uri): JSONObject {
        if (uri.scheme != "content") throw StudioException("image_invalid")
        val bytes = contentResolver.openInputStream(uri)?.use { input ->
            ByteArrayOutputStream().use { out ->
                val buffer = ByteArray(64 * 1024)
                while (true) { val count = input.read(buffer); if (count < 0) break
                    if (out.size().toLong() + count > 35L * 1024 * 1024) throw StudioException("image_too_large")
                    out.write(buffer, 0, count)
                }
                out.toByteArray()
            }
        } ?: throw StudioException("image_invalid")
        val prepared = PolzaImages.fromBytes(bytes)
        val file = File(studioModel.inputDirectory(), "photo-${UUID.randomUUID()}.jpg")
        file.outputStream().use { it.write(prepared) }
        val bitmap = BitmapFactory.decodeByteArray(prepared, 0, prepared.size) ?: throw StudioException("image_invalid")
        val scale = 200.0 / max(bitmap.width, bitmap.height)
        val thumb = Bitmap.createScaledBitmap(bitmap, max(1, (bitmap.width * scale).roundToInt()), max(1, (bitmap.height * scale).roundToInt()), true)
        val encoded = ByteArrayOutputStream().use { out -> thumb.compress(Bitmap.CompressFormat.JPEG, 82, out); Base64.getEncoder().encodeToString(out.toByteArray()) }
        if (thumb !== bitmap) thumb.recycle()
        bitmap.recycle()
        studioModel.importedPaths.add(file.canonicalPath)
        return JSONObject().put("path", file.canonicalPath).put("thumbnail", "data:image/jpeg;base64,$encoded")
    }

    override fun onDestroy() {
        replyProxy = null
        if (::studioWebView.isInitialized) {
            WebViewCompat.removeWebMessageListener(studioWebView, "ChiikawizatorAndroid")
            (studioWebView.parent as? android.view.ViewGroup)?.removeView(studioWebView)
            studioWebView.destroy()
        }
        super.onDestroy()
    }

    companion object {
        const val ORIGIN = "https://appassets.androidplatform.net"
        fun trustedOrigin(uri: Uri) = uri.scheme == "https" && uri.host == "appassets.androidplatform.net" && uri.port == -1 && uri.userInfo == null
        private fun isLocalDocument(uri: Uri) = trustedOrigin(uri) && uri.path == "/assets/ui/index.html" && uri.query == null
        private fun blocked() = WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))
    }
}
