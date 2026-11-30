package app.chiikawizator

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CredentialsTest {
    @Test fun credentialIsCachedWithDeviceBoundEncryptionAndRecoversAfterCacheCorruption() {
        assumeTrue(PolzaCredentials.hasConfiguredKey())
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val first = PolzaCredentials.apiKey(context)
        assertTrue(first.startsWith("pza_"))
        val files = context.noBackupFilesDir.listFiles()!!.filter { it.name.startsWith("polza-") && it.extension == "bin" }
        assertTrue("Device-bound credential cache was not written", files.isNotEmpty())
        files.forEach { assertFalse(it.readBytes().toString(Charsets.UTF_8).contains(first)) }
        assertEquals(first, PolzaCredentials.apiKey(context))
        files.forEach { it.writeBytes(byteArrayOf(0, 1, 2)) }
        assertEquals(first, PolzaCredentials.apiKey(context))
    }
}
