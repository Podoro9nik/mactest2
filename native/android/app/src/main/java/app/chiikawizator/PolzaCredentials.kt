package app.chiikawizator

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** No credentials cross the WebView bridge. Runtime copies are device-bound. */
object PolzaCredentials {
    private const val ALIAS = "app.chiikawizator.polza.v5"
    fun hasConfiguredKey() = BuildConfig.POLZA_PAYLOAD.isNotEmpty()

    @Synchronized
    fun apiKey(context: Context): String {
        if (!hasConfiguredKey()) throw StudioException("auth")
        val version = MessageDigest.getInstance("SHA-256").digest(BuildConfig.POLZA_PAYLOAD.toByteArray())
            .take(12).joinToString("") { "%02x".format(it) }
        val cache = AtomicFile(File(context.noBackupFilesDir, "polza-$version.bin"))
        val protectedKey = runCatching { deviceKey() }.getOrNull()
        if (protectedKey != null && cache.baseFile.exists()) {
            val cached = runCatching {
                val data = cache.readFully()
                require(data.size in 29..4096)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, protectedKey, GCMParameterSpec(128, data.copyOfRange(0, 12)))
                cipher.doFinal(data, 12, data.size - 12)
            }.getOrNull()
            if (cached != null) return consume(cached)
        }
        val plain = unwrap()
        try {
            if (protectedKey != null) runCatching {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, protectedKey)
                val encrypted = cipher.iv + cipher.doFinal(plain)
                val stream = cache.startWrite()
                try { stream.write(encrypted); cache.finishWrite(stream) }
                catch (e: Exception) { cache.failWrite(stream); throw e }
            }
            return String(plain, Charsets.UTF_8).also { validate(it) }
        } finally { plain.fill(0) }
    }

    private fun consume(bytes: ByteArray): String = try {
        String(bytes, Charsets.UTF_8).also { validate(it) }
    } finally { bytes.fill(0) }

    private fun validate(key: String) {
        if (!key.startsWith("pza_") || key.length < 20 || key.any { it.isWhitespace() }) throw StudioException("auth")
    }

    private fun unwrap(): ByteArray {
        val wrap = Base64.decode(BuildConfig.POLZA_WRAP, Base64.NO_WRAP)
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(wrap, "AES"),
                GCMParameterSpec(128, Base64.decode(BuildConfig.POLZA_NONCE, Base64.NO_WRAP)))
            cipher.doFinal(Base64.decode(BuildConfig.POLZA_PAYLOAD, Base64.NO_WRAP))
        } catch (_: Exception) { throw StudioException("auth") }
        finally { wrap.fill(0) }
    }

    private fun deviceKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
}
