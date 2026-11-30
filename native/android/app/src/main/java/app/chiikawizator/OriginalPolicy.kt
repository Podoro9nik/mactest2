package app.chiikawizator

/** A durable intent is written BEFORE the one paid POST. Restart never repeats it. */
object SubmissionFlow {
    fun submit(prepared: StudioJob, save: (StudioJob) -> StudioJob, post: (StudioJob) -> StudioJob): StudioJob {
        val intent = save(prepared.copy(status = "uploading", error = null))
        val accepted = try { post(intent) } catch (e: Exception) {
            val code = (e as? StudioException)?.code ?: "submit_uncertain"
            save(intent.copy(status = if (code == "submit_uncertain") "uploading" else "failed", error = code))
            throw StudioException(code)
        }
        return save(accepted)
    }

    fun checkResume(job: StudioJob) {
        if (job.provider != "polza") throw StudioException("legacy_job")
        if (job.status == "uploading" && job.genId.isBlank()) throw StudioException("submit_uncertain")
        if (!isRemoteId(job.genId)) throw StudioException(job.error ?: "interrupted")
    }

    fun checkPrice(price: Double?, maximum: Double?) {
        if (price == null || maximum == null || !price.isFinite() || !maximum.isFinite() || price < 0 || maximum < 0)
            throw StudioException("unknown_price")
        if (price > maximum + 0.000001) throw StudioException("price_changed")
    }
}
