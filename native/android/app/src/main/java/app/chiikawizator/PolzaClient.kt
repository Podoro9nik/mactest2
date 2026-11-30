package app.chiikawizator

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Base64
import java.util.concurrent.TimeUnit

data class PolzaPrice(val rub: Double, val provider: String)

/** Fixed-origin API. A paid POST is never retried, including after a timeout. */
class PolzaClient internal constructor(private val key: String,
    private val api: OkHttpClient = defaultClient(), private val endpoint: String = "https://polza.ai/api",
    private val retryDelay: (Long) -> Unit = { Thread.sleep(it) }) {
    companion object {
        private const val MAX_JSON_BYTES = MAX_IMAGE_BYTES * 4 / 3 + 1024 * 1024
        private const val MAX_SUBMIT_BYTES = 40 * 1024 * 1024
        fun defaultClient() = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(70, TimeUnit.SECONDS).writeTimeout(70, TimeUnit.SECONDS).callTimeout(90, TimeUnit.SECONDS)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
    }

    private fun request(path: String, payload: JSONObject? = null): JSONObject {
        if (key.isBlank()) throw StudioException("missing_key")
        val bytes = payload?.toString()?.toByteArray(Charsets.UTF_8)
        if (bytes != null && bytes.size > MAX_SUBMIT_BYTES) throw StudioException("upload_too_large")
        val paid = payload != null
        val attempts = if (paid) 1 else 3
        for (attempt in 0 until attempts) {
            try {
                val builder = Request.Builder().url("$endpoint$path").header("Authorization", "Bearer ${key.trim()}")
                    .header("Accept", "application/json")
                if (bytes != null) builder.post(bytes.toRequestBody("application/json".toMediaType()))
                api.newCall(builder.build()).execute().use { response ->
                    if (!paid && response.code in setOf(429, 500, 502, 503, 504) && attempt < attempts - 1) {
                        retryDelay((attempt + 1) * 700L)
                        return@use
                    }
                    if (paid && (response.code >= 500 || response.code in setOf(408, 409))) throw StudioException("submit_uncertain")
                    val content = response.body ?: throw StudioException(if (paid) "submit_uncertain" else "provider_response")
                    val raw = try { content.byteStream().use { readBounded(it, MAX_JSON_BYTES) }.toString(Charsets.UTF_8) }
                        catch (e: StudioException) { throw StudioException(if (paid) "submit_uncertain" else "provider_response") }
                    val data = runCatching { JSONObject(raw) }.getOrNull()
                    if (!response.isSuccessful) throw StudioException(PolzaProtocol.httpError(response.code, data?.optJSONObject("error")?.optString("code")))
                    return data ?: throw StudioException(if (paid) "submit_uncertain" else "provider_response")
                }
            } catch (e: IOException) {
                if (attempt == attempts - 1) throw StudioException(if (paid) "submit_uncertain" else "network")
                retryDelay((attempt + 1) * 700L)
            }
        }
        throw StudioException("network")
    }

    fun balance(): Double = PolzaProtocol.balance(request("/v2/balance"))
    fun quote(resolution: String): PolzaPrice {
        if (resolution !in setOf("1K", "2K", "4K")) throw StudioException("invalid_settings")
        return PolzaProtocol.price(request("/v1/models/$MODEL"), resolution)
    }

    fun submit(r: GenerationRequest, references: List<ByteArray>, price: PolzaPrice, intent: StudioJob): StudioJob {
        val payload = PolzaProtocol.body(r, references, price, intent.id)
        val data = request("/v1/media", payload)
        val id = data.nullableString("id")?.takeIf(::isRemoteId) ?: throw StudioException("submit_uncertain")
        val accepted = intent.copy(status = "generating", genId = id, cost = price.rub, error = null)
        // A known ID is durable even if an immediate-result extension is unfamiliar.
        return if (data.has("status")) runCatching { PolzaProtocol.task(data, accepted) }.getOrDefault(accepted) else accepted
    }

    fun status(job: StudioJob): StudioJob {
        SubmissionFlow.checkResume(job)
        return PolzaProtocol.task(request("/v1/media/${job.genId}"), job)
    }
}

object PolzaProtocol {
    fun balance(data: JSONObject): Double = number(data, "available") ?: throw StudioException("balance_unavailable")

    fun price(value: JSONObject, resolution: String): PolzaPrice {
        val model = when {
            value.optString("id") == MODEL -> value
            value.optJSONObject("data")?.optString("id") == MODEL -> value.getJSONObject("data")
            else -> {
                val models = value.optJSONArray("data") ?: throw StudioException("model_unavailable")
                (0 until models.length()).mapNotNull { models.optJSONObject(it) }.find { it.optString("id") == MODEL }
                    ?: throw StudioException("model_unavailable")
            }
        }
        val provider = model.optJSONObject("top_provider") ?: throw StudioException("unknown_price")
        val name = provider.nullableString("name")?.takeIf { it.length <= 80 } ?: throw StudioException("unknown_price")
        val pricing = provider.optJSONObject("pricing") ?: throw StudioException("unknown_price")
        if (pricing.optString("currency") != "RUB") throw StudioException("unknown_price")
        val tiers = pricing.optJSONArray("tiers") ?: throw StudioException("unknown_price")
        val candidates = (0 until tiers.length()).mapNotNull { tiers.optJSONObject(it) }
        val tier = candidates.find { it.optJSONArray("conditions")?.let { c -> c.length() == 1 && c.optString(0) == "image_resolution=$resolution" } == true }
            ?: candidates.find { it.optJSONArray("conditions")?.length() == 0 } ?: throw StudioException("unknown_price")
        return PolzaPrice(number(tier, "cost_rub") ?: throw StudioException("unknown_price"), name)
    }

    fun body(r: GenerationRequest, references: List<ByteArray>, price: PolzaPrice, clientId: String): JSONObject {
        val prompt = Prompts.build(r)
        SubmissionFlow.checkPrice(price.rub, r.maxCost)
        if (references.size > 10) throw StudioException("too_many_photos")
        val images = JSONArray()
        references.forEach { bytes ->
            if (bytes.isEmpty()) throw StudioException("image_invalid")
            if (bytes.size > MAX_REFERENCE_IMAGE_BYTES) throw StudioException("upload_too_large")
            images.put(JSONObject().put("type", "base64").put("data", "data:image/jpeg;base64,${Base64.getEncoder().encodeToString(bytes)}"))
        }
        return JSONObject().put("model", MODEL).put("async", true).put("user", clientId)
            .put("input", JSONObject().put("prompt", prompt).put("images", images).put("aspect_ratio", r.aspectRatio)
                .put("image_resolution", r.resolution).put("output_format", "png"))
            .put("provider", JSONObject().put("only", JSONArray().put(price.provider)).put("allow_fallbacks", false)
                .put("require_parameters", true).put("max_price", JSONObject().put("image", r.maxCost).put("request", r.maxCost)))
    }

    fun task(data: JSONObject, old: StudioJob): StudioJob {
        if (data.nullableString("id")?.let { it != old.genId } == true) throw StudioException("provider_response")
        if (data.nullableString("model")?.let { it != MODEL } == true) throw StudioException("wrong_model")
        val status = when (data.optString("status")) {
            "pending", "queued", "processing", "running" -> "generating"
            "failed", "cancelled", "canceled" -> "failed"
            "completed", "succeeded" -> "downloading"
            else -> throw StudioException("provider_response")
        }
        val cost = data.optJSONObject("usage")?.let { number(it, "cost_rub") } ?: old.cost
        var result = old.copy(status = status, cost = cost, error = if (status == "failed") "generation_failed" else null)
        if (status == "downloading") {
            val payload = data.optJSONObject("data") ?: data.optJSONArray("data")?.optJSONObject(0) ?: throw StudioException("provider_response")
            val output = payload.optJSONArray("images")?.optJSONObject(0) ?: payload
            val url = output.nullableString("url")
            val image = if (url != null) mediaUrl(url) else {
                val encoded = output.nullableString("b64_json") ?: throw StudioException("provider_response")
                val bytes = inlineBytes(encoded)
                "data:image/png;base64,${Base64.getEncoder().encodeToString(bytes)}"
            }
            result = result.copy(resultUrl = image)
        }
        return result
    }

    fun httpError(status: Int, code: String? = null): String = when (code) {
        "CONTENT_POLICY_VIOLATION", "CONTENT_REFUSED", "SAFETY_VIOLATION" -> "content_refused"
        "INSUFFICIENT_FUNDS", "INSUFFICIENT_BALANCE" -> "insufficient_credits"
        else -> when (status) {
            401 -> "auth"; 402 -> "insufficient_credits"; 403 -> "scope"; 404 -> "job_not_found"
            413 -> "upload_too_large"; 429 -> "rate_limit"; 400, 422 -> "invalid_settings"; else -> "provider_error"
        }
    }
}

internal fun readBounded(input: InputStream, limit: Int): ByteArray {
    val output = ByteArrayOutputStream()
    val chunk = ByteArray(8192)
    while (true) {
        val count = input.read(chunk)
        if (count < 0) break
        if (output.size() + count > limit) throw StudioException("image_too_large")
        output.write(chunk, 0, count)
    }
    return output.toByteArray()
}

internal fun inlineBytes(raw: String): ByteArray {
    val encoded = if (raw.startsWith("data:")) {
        val separator = raw.indexOf(',')
        if (separator < 0 || raw.substring(0, separator) !in setOf("data:image/png;base64", "data:image/jpeg;base64", "data:image/webp;base64"))
            throw StudioException("image_invalid")
        raw.substring(separator + 1)
    } else raw
    if (encoded.isBlank() || encoded.length > MAX_IMAGE_BYTES * 4 / 3 + 8) throw StudioException("image_too_large")
    val bytes = try { Base64.getDecoder().decode(encoded) } catch (e: IllegalArgumentException) { throw StudioException("image_invalid") }
    if (bytes.isEmpty() || bytes.size > MAX_IMAGE_BYTES) throw StudioException("image_too_large")
    return bytes
}
