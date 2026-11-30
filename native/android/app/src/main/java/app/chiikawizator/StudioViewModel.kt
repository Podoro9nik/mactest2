package app.chiikawizator

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Kotlin owns all network calls, credentials and durable jobs; the WebView receives UI data only. */
class StudioViewModel(application: Application) : AndroidViewModel(application) {
    private val outgoing = MutableSharedFlow<JSONObject>(extraBufferCapacity = 128)
    val messages = outgoing.asSharedFlow()
    private var initialized = false
    var offline = false
        private set
    private lateinit var storageContext: Context
    lateinit var repository: StudioRepository
        private set
    val importedPaths = ConcurrentHashMap.newKeySet<String>()
    var pendingPicker: String? = null
    var activeJob: StudioJob? = null
        private set
    var busy = false
        private set
    var readyReport: JSONObject? = null
        private set

    fun initialize(isOffline: Boolean) {
        if (initialized) return
        initialized = true
        offline = isOffline
        val app = getApplication<Application>()
        storageContext = if (offline) object : ContextWrapper(app) {
            override fun getFilesDir() = File(app.filesDir, "offline-verification").apply { mkdirs() }
            override fun getCacheDir() = File(app.cacheDir, "offline-verification").apply { mkdirs() }
            override fun getApplicationContext(): Context = this
        } else app
        repository = StudioRepository(storageContext)
    }

    fun inputDirectory() = File(storageContext.cacheDir, "selected-photos").apply { mkdirs() }

    fun reply(id: String, result: Any? = null, error: String? = null) {
        val data = JSONObject().put("id", id)
        if (error == null) data.put("result", result ?: JSONObject.NULL) else data.put("error", error)
        outgoing.tryEmit(data)
    }

    private fun progress(job: StudioJob) {
        activeJob = job
        outgoing.tryEmit(JSONObject().put("event", "job-progress").put("payload", job.uiJson()))
    }

    fun execute(id: String, command: String, args: JSONObject) {
        if (command in setOf("generate", "resume_job", "restore_job")) {
            if (busy) { reply(id, error = "generation_in_progress"); return }
            if (offline) { reply(id, error = "offline"); return }
            if (command == "generate") activeJob = null
            busy = true
            viewModelScope.launch {
                try {
                    val job = when (command) {
                        "generate" -> repository.generate(request(args.getJSONObject("request")), ::progress)
                        "resume_job" -> repository.refresh(args.getString("jobId"), ::progress)
                        else -> repository.restore(args.getString("jobId"), ::progress)
                    }
                    progress(job)
                    reply(id, job.uiJson())
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { reply(id, error = (e as? StudioException)?.code ?: "network") }
                finally {
                    busy = false
                    outgoing.tryEmit(JSONObject().put("event", "job-finished")
                        .put("payload", JSONObject().put("job", activeJob?.uiJson() ?: JSONObject.NULL)))
                }
            }
            return
        }
        viewModelScope.launch {
            try {
                val value: Any? = when (command) {
                    "app_info" -> JSONObject().put("version", BuildConfig.VERSION_NAME)
                        .put("outputDir", File(storageContext.filesDir, "images").absolutePath)
                        .put("hasConfiguredKey", PolzaCredentials.hasConfiguredKey())
                        .put("offline", offline).put("platform", "android")
                        .put("modelName", "Nano Banana 2.1").put("model", MODEL)
                        .put("activeJob", activeJob?.uiJson() ?: JSONObject.NULL).put("busy", busy)
                    "account" -> {
                        if (offline) throw StudioException("offline")
                        JSONObject().put("balance", repository.balance()).put("currency", "RUB")
                    }
                    "quote" -> {
                        if (offline) throw StudioException("offline")
                        JSONObject().put("credits", repository.quote(request(args.getJSONObject("request"))))
                            .put("currency", "RUB").put("model", MODEL)
                    }
                    "list_jobs" -> JSONArray().apply { repository.listJobs().forEach { put(it.uiJson()) } }
                    "image_data" -> repository.imageData(args.getString("jobId"))
                    "save_image" -> { repository.export(args.getString("jobId")); true }
                    "ui_ready" -> { readyReport = args.optJSONObject("report"); null }
                    else -> throw StudioException("invalid_request")
                }
                reply(id, value)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { reply(id, error = (e as? StudioException)?.code ?: "network") }
        }
    }

    private fun request(value: JSONObject): GenerationRequest {
        val photos = value.optJSONArray("photos") ?: JSONArray()
        if (photos.length() > 8) throw StudioException("too_many_photos")
        fun allowed(path: String): String {
            val canonical = File(path).canonicalPath
            if (canonical !in importedPaths) throw StudioException("image_invalid")
            return canonical
        }
        return GenerationRequest(description = value.optString("description"), photo = value.optString("mode") == "photo",
            photos = (0 until photos.length()).map { allowed(photos.getString(it)) },
            customReference = value.nullableString("customReference")?.let(::allowed),
            character = value.optString("character", "own"), background = value.optString("background", "scene"),
            emotion = value.optString("emotion", "scene"), strength = value.optInt("strength", 50),
            fullCreature = value.optBoolean("fullCreature"), aspectRatio = value.optString("aspectRatio", "1:1"),
            resolution = value.optString("resolution", "2K"), maxCost = number(value, "maxCost"))
    }
}
