package app.chiikawizator

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64
import java.util.concurrent.TimeUnit

class PolzaClientTest {
    private val request = GenerationRequest("A gentle picnic", maxCost = 4.5)
    private val price = PolzaPrice(4.5, "fixture-provider")
    private val intent = StudioJob("r_123abc", status = "uploading", maxCost = 4.5)
    private fun expect(code: String, action: () -> Unit) {
        try { action(); fail("Expected $code") } catch (e: StudioException) { assertEquals(code, e.code) }
    }
    private fun client(server: MockWebServer) = PolzaClient("test-key", PolzaClient.defaultClient(), server.url("/api").toString(), {})
    private fun catalog(conditions: String = "[\"image_resolution=2K\"]") = JSONObject("""{
      "id":"$MODEL","top_provider":{"name":"fixture-provider","pricing":{"currency":"RUB",
      "tiers":[{"conditions":$conditions,"cost_rub":"4.50"}]}}} """)

    @Test fun photosAreInlineOrderedAndProviderAndPriceArePinnedInOnePaidPost() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"id":"aig_test123","status":"pending"}"""))
            val photos = listOf("first-photo", "second-photo", "style-reference").map { it.toByteArray() }
            val accepted = client(server).submit(request.copy(photo = true, photos = listOf("one", "two")), photos, price, intent)
            assertEquals("aig_test123", accepted.genId)
            assertEquals("generating", accepted.status)
            val sent = server.takeRequest(1, TimeUnit.SECONDS)!!
            assertEquals("POST", sent.method); assertEquals("/api/v1/media", sent.path)
            assertEquals("Bearer test-key", sent.getHeader("Authorization"))
            val body = JSONObject(sent.body.readUtf8())
            assertEquals(MODEL, body.getString("model")); assertTrue(body.getBoolean("async"))
            val input = body.getJSONObject("input")
            assertTrue(input.getString("prompt").contains("Images 1 through 2"))
            assertEquals("2K", input.getString("image_resolution")); assertEquals("png", input.getString("output_format"))
            val images = input.getJSONArray("images")
            assertEquals(3, images.length())
            photos.forEachIndexed { index, bytes ->
                assertEquals("base64", images.getJSONObject(index).getString("type"))
                val data = images.getJSONObject(index).getString("data")
                assertTrue(data.startsWith("data:image/jpeg;base64,"))
                assertArrayEquals(bytes, Base64.getDecoder().decode(data.substringAfter(',')))
            }
            val provider = body.getJSONObject("provider")
            assertEquals("fixture-provider", provider.getJSONArray("only").getString(0))
            assertFalse(provider.getBoolean("allow_fallbacks")); assertTrue(provider.getBoolean("require_parameters"))
            assertEquals(4.5, provider.getJSONObject("max_price").getDouble("image"), 0.0001)
            assertEquals(4.5, provider.getJSONObject("max_price").getDouble("request"), 0.0001)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun ambiguousPaidFailuresNeverRetry() {
        for (reply in listOf(MockResponse().setResponseCode(503), MockResponse().setResponseCode(409),
            MockResponse().setBody("not json"), MockResponse().setBody("{}"),
            MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))) {
            MockWebServer().use { server ->
                server.enqueue(reply)
                expect("submit_uncertain") { client(server).submit(request, emptyList(), price, intent) }
                assertEquals(1, server.requestCount)
            }
        }
    }

    @Test fun explicitInsufficientBalanceDoesNotRetryOrLeakProviderMessage() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(402).setBody("""{"error":{"code":"INSUFFICIENT_FUNDS","message":"private diagnostic"}}"""))
            expect("insufficient_credits") { client(server).submit(request, emptyList(), price, intent) }
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun balanceReadRetriesAndUsesAvailableAfterReservations() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(503))
            server.enqueue(MockResponse().setBody("""{"amount":"100.25","available":"54.62"}"""))
            assertEquals(54.62, client(server).balance(), 0.0001)
            repeat(2) { assertEquals("GET", server.takeRequest().method) }
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun authenticatedRequestsNeverFollowRedirects() {
        MockWebServer().use { server -> MockWebServer().use { second ->
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", second.url("/secret")))
            expect("provider_error") { client(server).balance() }
            assertEquals(0, second.requestCount)
        } }
    }

    @Test fun quoteUsesExactModelCatalogAndFixedRubTier() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(catalog().toString()))
            assertEquals(price, client(server).quote("2K"))
            val read = server.takeRequest()
            assertEquals("/api/v1/models/$MODEL", read.path); assertEquals("GET", read.method)
        }
    }

    @Test fun missingOrTokenPricingIsNeverInventedAsFixedCost() {
        expect("unknown_price") { PolzaProtocol.price(catalog(), "4K") }
        val foreign = catalog().also { it.getJSONObject("top_provider").getJSONObject("pricing").put("currency", "USD") }
        expect("unknown_price") { PolzaProtocol.price(foreign, "2K") }
        val tokens = catalog().also { it.getJSONObject("top_provider").getJSONObject("pricing").remove("tiers") }
        expect("unknown_price") { PolzaProtocol.price(tokens, "2K") }
        assertEquals(price, PolzaProtocol.price(catalog("[]"), "4K"))
    }

    @Test fun unknownAndRaisedPricesFailBeforeAnyNetworkCall() {
        MockWebServer().use { server ->
            expect("price_changed") { client(server).submit(request.copy(maxCost = 4.0), emptyList(), price, intent) }
            expect("unknown_price") { client(server).submit(request.copy(maxCost = null), emptyList(), price, intent) }
            expect("too_many_photos") { client(server).submit(request, List(11) { byteArrayOf(1) }, price, intent) }
            expect("upload_too_large") { client(server).submit(request, listOf(ByteArray(MAX_REFERENCE_IMAGE_BYTES + 1)), price, intent) }
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun statusReadsNeverRepeatCreationAndRecognizeOriginalUrl() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"id":"gen_test123","model":"$MODEL","status":"completed",
                "data":{"url":"https://images.example.org/original.png"},"usage":{"cost_rub":"4.25"}}"""))
            val result = client(server).status(intent.copy(status = "generating", genId = "gen_test123", cost = 4.5))
            assertEquals("downloading", result.status)
            assertEquals("https://images.example.org/original.png", result.resultUrl)
            assertEquals(4.25, result.cost!!, 0.0001)
            val read = server.takeRequest()
            assertEquals("GET", read.method); assertEquals("/api/v1/media/gen_test123", read.path)
        }
    }

    @Test fun immediateUnknownResponseStillRetainsAcceptedRemoteId() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"id":"aig_accepted","status":"new-status"}"""))
            val job = client(server).submit(request, emptyList(), price, intent)
            assertEquals("aig_accepted", job.genId); assertEquals("generating", job.status)
        }
    }

    @Test fun bothResultShapesSupportInlineOriginalAndRejectWrongModelOrJob() {
        val job = intent.copy(genId = "aig_fixture", status = "generating")
        val result = JSONObject().put("status", "completed").put("data", JSONArray().put(JSONObject().put("b64_json", "YWJj")))
        assertEquals("data:image/png;base64,YWJj", PolzaProtocol.task(result, job).resultUrl)
        expect("wrong_model") { PolzaProtocol.task(JSONObject(result.toString()).put("model", "other"), job) }
        expect("provider_response") { PolzaProtocol.task(JSONObject(result.toString()).put("id", "aig_other"), job) }
        expect("image_invalid") { inlineBytes("not-base64!") }
        expect("image_invalid") { inlineBytes("data:text/plain;base64,YWJj") }
    }

    @Test fun balanceMustBeAvailableAndZeroIsValid() {
        assertEquals(0.0, PolzaProtocol.balance(JSONObject().put("available", "0")), 0.0)
        for (data in listOf(JSONObject().put("amount", 99), JSONObject().put("available", -1), JSONObject().put("available", "NaN")))
            expect("balance_unavailable") { PolzaProtocol.balance(data) }
    }

    @Test fun mediaTargetsRejectLocalServicesAndCredentials() {
        for (url in listOf("http://example.org/a.png", "https://key@example.org/a.png", "https://localhost/a.png", "https://127.0.0.1/a.png",
            "https://192.168.1.1/a.png", "https://10.2.3.4/a.png", "https://machine.local/a.png", "https://example.org:8080/a.png"))
            expect("provider_response") { mediaUrl(url) }
        assertEquals("https://images.example.org/image.png", mediaUrl("https://images.example.org/image.png"))
    }
}
