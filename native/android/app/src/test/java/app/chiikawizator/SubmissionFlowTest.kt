package app.chiikawizator

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SubmissionFlowTest {
    private val prepared = StudioJob("r_123abc", maxCost = 4.5)
    private fun expect(code: String, action: () -> Unit) {
        try { action(); fail("Expected $code") } catch (e: StudioException) { assertEquals(code, e.code) }
    }

    @Test fun paidIntentIsDurableBeforePostAndAcceptedIdSurvivesRestart() {
        var stored = prepared
        var charges = 0
        val result = SubmissionFlow.submit(prepared, { stored = StudioJob.fromJson(it.json()); stored }) {
            assertEquals("uploading", stored.status); assertTrue(stored.genId.isEmpty())
            charges++; it.copy(status = "generating", genId = "aig_accepted")
        }
        assertEquals(1, charges); assertEquals(result, stored)
        SubmissionFlow.checkResume(StudioJob.fromJson(stored.json()))
    }

    @Test fun ambiguousPostAndRestartNeverCreateAgain() {
        var stored = prepared
        var charges = 0
        expect("submit_uncertain") {
            SubmissionFlow.submit(prepared, { stored = it; it }) { charges++; throw StudioException("submit_uncertain") }
        }
        val restarted = StudioJob.fromJson(stored.json())
        expect("submit_uncertain") { SubmissionFlow.checkResume(restarted) }
        assertEquals(1, charges); assertEquals("submit_uncertain", restarted.error)
    }

    @Test fun failedIntentPersistencePreventsTheCharge() {
        var charges = 0
        expect("storage") { SubmissionFlow.submit(prepared, { throw StudioException("storage") }) { charges++; it } }
        assertEquals(0, charges)
    }

    @Test fun definiteRejectionIsStoredWithoutAuthorityToRetry() {
        var stored = prepared
        expect("insufficient_credits") {
            SubmissionFlow.submit(prepared, { stored = it; it }) { throw StudioException("insufficient_credits") }
        }
        assertEquals("failed", stored.status)
        expect("insufficient_credits") { SubmissionFlow.checkResume(StudioJob.fromJson(stored.json())) }
    }

    @Test fun legacyOriginalsKeepTheirLocalImageAndDoNotMislabelCreditsAsRubles() {
        val legacy = StudioJob.fromJson(JSONObject("""{"id":"g_123abc","status":"completed","cost":9,"imagePath":"/data/images/original.png"}"""))
        assertEquals("completed", legacy.status); assertNotNull(legacy.imagePath); assertNull(legacy.cost)
        assertEquals("legacy", legacy.provider)
        expect("legacy_job") { SubmissionFlow.checkResume(legacy) }
    }

    @Test fun unfinishedLegacyPreviewsCannotReachTheNewApiOrBecomeOriginals() {
        val legacy = StudioJob.fromJson(JSONObject("""{"id":"g_123abc","status":"preview","cost":9,"imagePath":"preview.png","resultUrl":"https://example.org/preview.png","automaticOriginal":true}"""))
        assertEquals("failed", legacy.status); assertEquals("legacy_job", legacy.error)
        assertNull(legacy.imagePath); assertNull(legacy.resultUrl); assertNull(legacy.cost)
        expect("legacy_job") { SubmissionFlow.checkResume(legacy) }
    }

    @Test fun maximumCostIsFiniteAndNeverExceeded() {
        SubmissionFlow.checkPrice(0.0, 0.0)
        expect("price_changed") { SubmissionFlow.checkPrice(4.51, 4.5) }
        for (invalid in listOf(null, Double.NaN, Double.POSITIVE_INFINITY, -1.0)) {
            expect("unknown_price") { SubmissionFlow.checkPrice(invalid, 4.5) }
            expect("unknown_price") { SubmissionFlow.checkPrice(4.5, invalid) }
        }
    }
}
