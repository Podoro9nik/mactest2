package app.chiikawizator

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.MediaStore
import android.util.AtomicFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Durable local originals/history; only explicit Generate can create a paid request. */
class StudioRepository(private val context: Context) {
    private val operation = Mutex()
    private val recordsLock = Any()
    private val jobsFile = AtomicFile(File(context.filesDir, "jobs.json"))
    private val images = File(context.filesDir, "images").apply { mkdirs() }
    private val jobs = mutableListOf<StudioJob>()
    // Media downloads never use the authenticated API client. Redirects are validated individually.
    private val media = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(70, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).build()
    private fun client() = PolzaClient(PolzaCredentials.apiKey(context))

    init {
        runCatching {
            val data = JSONArray(jobsFile.openRead().use { readBounded(it, 128 * 1024 * 1024).toString(Charsets.UTF_8) })
            for (i in 0 until data.length()) runCatching { StudioJob.fromJson(data.getJSONObject(i)) }.getOrNull()?.let { jobs += it }
        }
    }

    private fun persist(job: StudioJob): StudioJob = synchronized(recordsLock) {
        val next = jobs.toMutableList()
        val index = next.indexOfFirst { it.id == job.id }
        if (index < 0) next.add(0, job) else next[index] = job
        val array = JSONArray().apply { next.forEach { put(it.json()) } }
        try {
            val stream = jobsFile.startWrite()
            try { stream.write(array.toString().toByteArray(Charsets.UTF_8)); jobsFile.finishWrite(stream) }
            catch (e: Exception) { jobsFile.failWrite(stream); throw e }
        } catch (e: Exception) { throw StudioException("storage_error") }
        jobs.clear(); jobs.addAll(next)
        job
    }

    private fun find(id: String): StudioJob = synchronized(recordsLock) {
        jobs.find { it.id == id } ?: throw StudioException("job_not_found")
    }

    suspend fun listJobs(): List<StudioJob> = withContext(Dispatchers.IO) {
        synchronized(recordsLock) { jobs.toList() }.map { job ->
            if (job.imagePath != null && runCatching { safeImage(job) }.isFailure) job.copy(imagePath = null) else job
        }
    }
    // Balance and quote never wait for the generation mutex.
    suspend fun balance(): Double = withContext(Dispatchers.IO) { client().balance() }
    suspend fun quote(request: GenerationRequest): Double = withContext(Dispatchers.IO) { client().quote(request.resolution).rub }

    private suspend fun <T> exclusive(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        if (!operation.tryLock()) throw StudioException("generation_in_progress")
        try { block() } finally { operation.unlock() }
    }
    private fun notify(progress: (StudioJob) -> Unit, job: StudioJob) { runCatching { progress(job) } }

    suspend fun generate(request: GenerationRequest, progress: (StudioJob) -> Unit): StudioJob = exclusive {
        Prompts.build(request)
        val api = client()
        val price = api.quote(request.resolution)
        SubmissionFlow.checkPrice(price.rub, request.maxCost)
        var job = persist(StudioJob(id = "r_${UUID.randomUUID()}", description = request.description, cost = price.rub, maxCost = request.maxCost))
        notify(progress, job)
        val refs = try {
            val prepared = mutableListOf<ByteArray>()
            if (request.photo) request.photos.forEach { prepared += prepareReference(it) }
            Prompts.references(request.character, prepared.size, request.customReference != null).forEach { asset ->
                prepared += PolzaImages.fromBytes(context.assets.open(asset).use { readBounded(it, MAX_IMAGE_BYTES) })
            }
            request.customReference?.let { prepared += prepareReference(it) }
            prepared
        } catch (e: Exception) {
            val code = (e as? StudioException)?.code ?: "image_invalid"
            job = persist(job.copy(status = "failed", error = code)); notify(progress, job)
            throw StudioException(code)
        }
        try {
            job = SubmissionFlow.submit(job, { saved -> persist(saved).also { notify(progress, it) } }) { intent ->
                api.submit(request, refs, price, intent)
            }
            runJob(job, api, progress)
        } finally { refs.forEach { it.fill(0) } }
    }

    suspend fun refresh(id: String, progress: (StudioJob) -> Unit = {}): StudioJob = exclusive {
        runJob(find(id), client(), progress)
    }

    suspend fun restore(remoteId: String, progress: (StudioJob) -> Unit = {}): StudioJob = exclusive {
        if (!isRemoteId(remoteId)) throw StudioException("invalid_job_id")
        val existing = synchronized(recordsLock) { jobs.find { it.provider == "polza" && it.genId == remoteId } }
        val job = existing ?: persist(StudioJob(id = "r_${UUID.randomUUID()}", status = "generating", genId = remoteId))
        runJob(job, client(), progress)
    }

    private suspend fun runJob(initial: StudioJob, api: PolzaClient, progress: (StudioJob) -> Unit): StudioJob {
        var job = initial
        val deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(10)
        try {
            if (job.status == "completed" && runCatching { safeImage(job) }.isSuccess) {
                notify(progress, job); return job
            }
            SubmissionFlow.checkResume(job)
            while (System.nanoTime() < deadline) {
                if (job.status != "downloading" || job.resultUrl == null) {
                    job = persist(api.status(job)); notify(progress, job)
                }
                if (job.status == "failed") throw StudioException(job.error ?: "generation_failed")
                if (job.status == "downloading") {
                    job = download(job); notify(progress, job); return job
                }
                delay(3000)
            }
            throw StudioException("waiting_paused")
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            val code = (e as? StudioException)?.code ?: "provider_error"
            job = persist(job.copy(error = code)); notify(progress, job)
            throw StudioException(code)
        }
    }

    private fun downloadBytes(raw: String): ByteArray {
        if (raw.startsWith("data:")) return inlineBytes(raw)
        var url = mediaUrl(raw)
        repeat(6) { redirect ->
            try {
                media.newCall(Request.Builder().url(url).get().build()).execute().use { response ->
                    if (response.code in setOf(301, 302, 303, 307, 308)) {
                        if (redirect == 5) throw StudioException("download_failed")
                        val target = response.header("Location")?.let { response.request.url.resolve(it) } ?: throw StudioException("download_failed")
                        url = mediaUrl(target.toString())
                    } else {
                        if (!response.isSuccessful) throw StudioException("download_failed")
                        val body = response.body ?: throw StudioException("download_failed")
                        if (body.contentLength() > MAX_IMAGE_BYTES) throw StudioException("image_too_large")
                        return body.byteStream().use { readBounded(it, MAX_IMAGE_BYTES) }
                    }
                }
            } catch (e: IOException) { throw StudioException("download_failed") }
        }
        throw StudioException("download_failed")
    }

    private fun download(job: StudioJob): StudioJob {
        val data = downloadBytes(job.resultUrl ?: throw StudioException("provider_response"))
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || bounds.outWidth.toLong() * bounds.outHeight > 40_000_000)
            throw StudioException("image_invalid")
        val bitmap = BitmapFactory.decodeByteArray(data, 0, data.size) ?: throw StudioException("image_invalid")
        val destination = File(images, "chiikawa_${job.id}.png")
        try {
            val atomic = AtomicFile(destination)
            val output = atomic.startWrite()
            try {
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) throw StudioException("storage_error")
                atomic.finishWrite(output)
            } catch (e: Exception) { atomic.failWrite(output); throw StudioException("storage_error") }
        } finally { bitmap.recycle(); data.fill(0) }
        return persist(job.copy(status = "completed", imagePath = destination.absolutePath, error = null,
            resultUrl = job.resultUrl?.takeUnless { it.startsWith("data:") }))
    }

    internal fun prepareReference(path: String): ByteArray = try {
        // The WebView bridge imports picker URIs into the app's private directory
        // and passes canonical file paths; older native requests may still use URIs.
        val uri = Uri.parse(path)
        val source = if (uri.scheme == null) ImageDecoder.createSource(File(path))
            else if (uri.scheme in setOf("content", "file")) ImageDecoder.createSource(context.contentResolver, uri)
            else throw StudioException("image_invalid")
        PolzaImages.prepare(source)
    } catch (e: StudioException) { throw e } catch (e: Exception) { throw StudioException("image_invalid") }

    suspend fun imageData(id: String): String = withContext(Dispatchers.IO) {
        val file = safeImage(find(id))
        val bytes = file.inputStream().use { readBounded(it, MAX_IMAGE_BYTES) }
        "data:image/png;base64,${Base64.getEncoder().encodeToString(bytes)}"
    }

    suspend fun export(id: String): Uri = export(find(id))
    suspend fun export(job: StudioJob): Uri = withContext(Dispatchers.IO) {
        val file = safeImage(job)
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, file.name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Chiikawizator")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }) ?: throw StudioException("storage_error")
        try {
            resolver.openOutputStream(uri)?.use { output -> file.inputStream().use { it.copyTo(output) } } ?: throw StudioException("storage_error")
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            uri
        } catch (e: Exception) { resolver.delete(uri, null, null); throw StudioException("storage_error") }
    }

    fun safeImage(job: StudioJob): File {
        if (job.status != "completed") throw StudioException("result_not_ready")
        val file = job.imagePath?.let { File(it).canonicalFile } ?: throw StudioException("download_failed")
        if (file.parentFile != images.canonicalFile || !file.isFile) throw StudioException("download_failed")
        return file
    }
}

