package app.chiikawizator

import org.junit.Assert.*
import org.junit.Test

class StudioTest {
    @Test fun eightPhotosAndCustomReferenceFitTheServiceLimitAndShareOneScene() {
        val request = GenerationRequest("A picnic", photo = true, photos = List(8) { "photo$it" }, customReference = "ref")
        assertTrue(Prompts.build(request).contains("Images 1 through 8"))
        assertTrue(Prompts.build(request).contains("ONE coherent new scene, not a collage"))
        assertEquals(listOf("trio-fullbody.png"), Prompts.references("own", 8, true))
    }

    @Test fun classicAndFullCreatureModesRemainDistinct() {
        val request = GenerationRequest("Friends", photo = true, photos = listOf("photo"), strength = 30)
        assertFalse(Prompts.build(request).contains("No human neck"))
        assertTrue(Prompts.build(request.copy(fullCreature = true)).contains("No human neck"))
        assertTrue(Prompts.build(request.copy(fullCreature = true)).contains("Preserve identity ONLY"))
    }

    @Test fun everyCharacterHasAReferenceAndCanTransformEightPhotos() {
        assertEquals(8, Prompts.characterIds.size)
        Prompts.characterIds.forEach { character ->
            assertEquals(listOf(Prompts.asset(character)), Prompts.references(character, 8, true))
            val prompt = Prompts.build(GenerationRequest("Picnic", true, List(8) { "photo$it" }, "ref", character, fullCreature = true))
            assertTrue(prompt.contains("ONE coherent new scene")); assertTrue(prompt.contains("No human neck"))
        }
    }

    @Test fun descriptionsCanUseFullUiLength() {
        val prompt = Prompts.build(GenerationRequest("A".repeat(1200), photo = true, photos = listOf("photo"), fullCreature = true))
        assertTrue(prompt.endsWith("A".repeat(1200)))
        try { Prompts.build(GenerationRequest("A".repeat(1201))); fail() } catch (e: StudioException) { assertEquals("prompt_too_long", e.code) }
    }

    @Test fun onlySafeLocalAndRemoteIdentifiersAreAccepted() {
        assertTrue(isJobId("r_a9bcde-f123")); assertTrue(isJobId("g_123abc"))
        assertFalse(isJobId("../../private")); assertFalse(isRemoteId("g_123abc"))
        assertTrue(isRemoteId("aig_123abc")); assertTrue(isRemoteId("gen_123abc"))
        assertFalse(isRemoteId("aig_x/../secret"))
    }
}
