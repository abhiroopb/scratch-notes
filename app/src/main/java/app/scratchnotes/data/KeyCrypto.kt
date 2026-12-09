package app.scratchnotes.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores one AI provider's API key encrypted with a non-exportable AndroidKeyStore AES key.
 * The default file is the original Gemini key, so existing installs keep their key.
 * Ciphertext lives in noBackupFilesDir so it is never included in backups.
 * If decryption fails (e.g. restored to a new device), the stored value is cleared.
 */
open class KeyCrypto(
    private val context: Context,
    private val fileName: String = "gemini_key.bin",
) {

    private val file: File get() = File(context.noBackupFilesDir, fileName)

    open fun store(apiKey: String) {
        if (apiKey.isBlank()) {
            file.delete(); return
        }
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val ct = cipher.doFinal(apiKey.toByteArray(Charsets.UTF_8))
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeBytes(byteArrayOf(1, cipher.iv.size.toByte()) + cipher.iv + ct)
        if (!tmp.renameTo(file)) {
            if (file.exists() && !file.delete()) {
                tmp.delete()
                throw IllegalStateException("Unable to replace encrypted key")
            }
            if (!tmp.renameTo(file)) {
                tmp.delete()
                throw IllegalStateException("Unable to store encrypted key")
            }
        }
    }

    open fun load(): String? {
        if (!file.exists()) return null
        return try {
            val bytes = file.readBytes()
            val ivLen = bytes[1].toInt()
            val iv = bytes.copyOfRange(2, 2 + ivLen)
            val ct = bytes.copyOfRange(2 + ivLen, bytes.size)
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (e: Exception) {
            file.delete()
            null
        }
    }

    open fun clear() {
        file.delete()
    }

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    companion object {
        private const val ALIAS = "scratch_gemini_key"
        private const val TRANSFORM = "AES/GCM/NoPadding"
    }
}
