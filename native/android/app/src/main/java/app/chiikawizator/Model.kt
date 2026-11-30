package app.chiikawizator

import org.json.JSONObject
import java.time.Instant
import java.net.URI

const val MODEL = "google/gemini-nano-banana-2.1"
const val MAX_REFERENCE_IMAGE_BYTES = 2_900_000
const val MAX_IMAGE_BYTES = 35 * 1024 * 1024
class StudioException(val code: String) : Exception(code)

data class GenerationRequest(
    val description: String, val photo: Boolean = false, val photos: List<String> = emptyList(),
    val customReference: String? = null, val character: String = "own", val background: String = "scene",
    val emotion: String = "scene", val strength: Int = 50, val fullCreature: Boolean = false,
    val aspectRatio: String = "1:1", val resolution: String = "2K", val maxCost: Double? = null
)

data class StudioJob(
    val id: String, val status: String = "preparing", val genId: String = "", val cost: Double? = null,
    val resultUrl: String? = null, val imagePath: String? = null,
    val createdAt: String = Instant.now().toString(), val description: String = "",
    val error: String? = null, val maxCost: Double? = null, val provider: String = "polza"
) {
    fun json() = JSONObject().put("schema", 5).put("provider", provider).put("id", id).put("status", status).put("genId", genId)
        .put("cost", cost ?: JSONObject.NULL).put("resultUrl", resultUrl ?: JSONObject.NULL)
        .put("imagePath", imagePath ?: JSONObject.NULL).put("createdAt", createdAt)
        .put("description", description).put("error", error ?: JSONObject.NULL).put("maxCost", maxCost ?: JSONObject.NULL)

    fun uiJson() = JSONObject().put("id", id).put("stage", status).put("remoteId", genId.takeIf { provider == "polza" && it.isNotBlank() } ?: JSONObject.NULL)
        .put("cost", cost ?: JSONObject.NULL).put("imagePath", imagePath ?: JSONObject.NULL).put("createdAt", createdAt)
        .put("description", description).put("error", error ?: JSONObject.NULL)

    companion object {
        fun fromJson(o: JSONObject): StudioJob {
            val id = o.getString("id")
            if (!isJobId(id)) throw StudioException("invalid_job_id")
            val provider = o.optString("provider", "legacy")
            val legacy = provider != "polza"
            val oldStatus = o.optString("status", "preparing")
            val complete = oldStatus == "completed"
            return StudioJob(id = id, status = if (legacy && !complete) "failed" else oldStatus,
                genId = o.optString("genId"), cost = if (legacy) null else number(o, "cost"),
                resultUrl = if (legacy) null else o.nullableString("resultUrl"),
                imagePath = if (!legacy || complete) o.nullableString("imagePath") else null,
                createdAt = o.optString("createdAt", Instant.now().toString()), description = o.optString("description"),
                error = if (legacy && !complete) "legacy_job" else o.nullableString("error"),
                maxCost = if (legacy) null else number(o, "maxCost"), provider = provider)
        }
    }
}

fun JSONObject.nullableString(name: String): String? = if (isNull(name)) null else optString(name).takeIf { it.isNotBlank() }
fun number(o: JSONObject, name: String): Double? = when (val value = o.opt(name)) {
    is Number -> value.toDouble()
    is String -> value.toDoubleOrNull()
    else -> null
}?.takeIf { it.isFinite() && it >= 0 }
fun isJobId(id: String) = Regex("[rg]_[A-Za-z0-9_-]{6,150}").matches(id)
fun isRemoteId(id: String) = Regex("(?:gen_|aig_)[A-Za-z0-9_-]{1,146}").matches(id)

/** Only public HTTPS download targets; credentials never follow a media URL. */
fun mediaUrl(raw: String?): String {
    val value = raw ?: throw StudioException("provider_response")
    val uri = runCatching { URI(value) }.getOrNull() ?: throw StudioException("provider_response")
    val host = uri.host?.lowercase() ?: throw StudioException("provider_response")
    if (uri.scheme != "https" || uri.userInfo != null || uri.port !in setOf(-1, 443) ||
        !host.contains('.') || host.endsWith(".localhost") || host.endsWith(".local") || host.endsWith(".internal") || host.contains(':'))
        throw StudioException("provider_response")
    if (Regex("[0-9.]+").matches(host)) {
        val parts = host.split('.').mapNotNull { it.toIntOrNull() }
        if (parts.size != 4 || parts.any { it !in 0..255 } || parts[0] in setOf(0, 10, 127) || parts[0] >= 224 ||
            (parts[0] == 169 && parts[1] == 254) || (parts[0] == 172 && parts[1] in 16..31) || (parts[0] == 192 && parts[1] == 168))
            throw StudioException("provider_response")
    }
    return value
}
