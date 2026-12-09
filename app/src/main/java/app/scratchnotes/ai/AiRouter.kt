package app.scratchnotes.ai

import app.scratchnotes.data.AiKeys
import app.scratchnotes.data.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Everything one AI request needs. */
data class AiCall(val provider: AiProvider, val client: AiClient, val apiKey: String, val model: String)

/**
 * Picks the provider, key and model for titles/tags ([textCall]) and voice notes ([voiceCall])
 * from Settings. Throws [AiException] with a Settings hint when something is missing.
 */
class AiRouter(
    private val settings: SettingsStore,
    private val keys: AiKeys,
    private val clientFor: (AiProvider, String) -> AiClient = { p, url -> defaultClient(p, url) },
) {
    /** Key files are read and decrypted off the main thread, whoever calls. */
    private suspend fun key(p: AiProvider): String? = withContext(Dispatchers.IO) { keys.load(p) }

    private suspend fun usable(p: AiProvider): Boolean = p == AiProvider.OPENAI_COMPATIBLE || key(p) != null

    /** The chosen provider; before any choice, Gemini when a Gemini key exists (older installs), else Anthropic. */
    suspend fun textProvider(): AiProvider =
        settings.aiProvider.first()
            ?: if (key(AiProvider.GEMINI) != null) AiProvider.GEMINI else AiProvider.DEFAULT

    /** The voice provider, or null when voice is off or no audio-capable provider has a key. */
    suspend fun voiceProvider(): AiProvider? {
        val raw = settings.voiceProvider.first()
        if (raw == SettingsStore.VOICE_OFF) return null
        AiProvider.parse(raw)?.let { pinned ->
            return pinned.takeIf { it.supportsAudio && usable(it) }
        }
        val text = textProvider()
        if (text.supportsAudio && usable(text)) return text
        // "Automatic": the first audio-capable provider that already has a key.
        return listOf(AiProvider.OPENAI, AiProvider.GEMINI).firstOrNull { key(it) != null }
    }

    suspend fun textCall(): AiCall = call(textProvider(), audio = false)

    suspend fun voiceCall(): AiCall {
        val p = voiceProvider()
            ?: throw AiException("Voice notes need OpenAI, Gemini or an OpenAI-compatible provider — pick one in Settings")
        return call(p, audio = true)
    }

    private suspend fun call(p: AiProvider, audio: Boolean): AiCall {
        val baseUrl = if (p == AiProvider.OPENAI_COMPATIBLE) settings.compatBaseUrl.first() else ""
        if (p == AiProvider.OPENAI_COMPATIBLE && baseUrl.isBlank()) {
            throw AiException("Set the server's base URL in Settings")
        }
        val key = key(p)
        // A local OpenAI-compatible server may need no key at all.
        if (key == null && p != AiProvider.OPENAI_COMPATIBLE) {
            throw AiException("No API key for ${p.label} — add one in Settings")
        }
        val model = (if (audio) settings.audioModelFor(p) else settings.textModelFor(p)).first()
        if (model.isBlank()) {
            throw AiException("Set ${if (audio) "an audio" else "a text"} model for ${p.label} in Settings")
        }
        return AiCall(p, clientFor(p, baseUrl), key ?: "", model)
    }

    companion object {
        fun defaultClient(p: AiProvider, baseUrl: String): AiClient = when (p) {
            AiProvider.ANTHROPIC -> AnthropicClient()
            AiProvider.OPENAI -> OpenAiClient()
            AiProvider.GEMINI -> GeminiClient()
            AiProvider.OPENAI_COMPATIBLE -> OpenAiClient(baseUrl, "The server")
        }
    }
}
