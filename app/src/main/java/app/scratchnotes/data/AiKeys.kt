package app.scratchnotes.data

import android.content.Context
import app.scratchnotes.ai.AiProvider

/**
 * One encrypted, device-only key per AI provider, so switching providers keeps each key.
 * Keys live in noBackupFilesDir: never exported, backed up, synced or put in the APK.
 */
open class AiKeys(private val context: Context) {
    private val cryptos = mutableMapOf<AiProvider, KeyCrypto>()

    open fun crypto(p: AiProvider): KeyCrypto = synchronized(cryptos) {
        cryptos.getOrPut(p) { KeyCrypto(context, fileFor(p)) }
    }

    open fun load(p: AiProvider): String? = crypto(p).load()?.takeIf { it.isNotBlank() }
    open fun store(p: AiProvider, key: String) = crypto(p).store(key)
    open fun clear(p: AiProvider) = crypto(p).clear()

    companion object {
        /** Gemini keeps the original file, so an existing key carries over. */
        fun fileFor(p: AiProvider): String =
            if (p == AiProvider.GEMINI) "gemini_key.bin" else "ai_key_${p.name.lowercase()}.bin"
    }
}
