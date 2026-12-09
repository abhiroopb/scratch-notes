package app.scratchnotes.ai

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.scratchnotes.data.AiKeys
import app.scratchnotes.data.SettingsStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AiRouterTest {
    private lateinit var context: Context
    private lateinit var settings: SettingsStore
    private val stored = mutableMapOf<AiProvider, String>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        settings = SettingsStore(context)
        runBlocking { settings.resetAiChoices() }
        stored.clear()
    }

    private fun router() = AiRouter(settings, object : AiKeys(context) {
        override fun load(p: AiProvider): String? = stored[p]
    })

    @Test
    fun defaultsToAnthropicHaiku() = runBlocking {
        stored[AiProvider.ANTHROPIC] = "sk-ant"
        val call = router().textCall()
        assertEquals(AiProvider.ANTHROPIC, call.provider)
        assertEquals("claude-haiku-5-5", call.model)
        assertTrue(call.client is AnthropicClient)
    }

    @Test
    fun olderInstallWithGeminiKeyStaysOnGemini() = runBlocking {
        stored[AiProvider.GEMINI] = "g-key"
        assertEquals(AiProvider.GEMINI, router().textProvider())
    }

    @Test
    fun missingKeyNamesTheProvider() = runBlocking {
        settings.setAiProvider(AiProvider.OPENAI)
        val e = runCatching { router().textCall() }.exceptionOrNull()
        assertTrue(e is AiException && e.message!!.contains("No API key for OpenAI"))
    }

    @Test
    fun compatibleNeedsBaseUrlButNotAKey() = runBlocking {
        settings.setAiProvider(AiProvider.OPENAI_COMPATIBLE)
        settings.setTextModelFor(AiProvider.OPENAI_COMPATIBLE, "llama3.2")
        val e = runCatching { router().textCall() }.exceptionOrNull()
        assertTrue(e is AiException && e.message!!.contains("base URL"))

        settings.setCompatBaseUrl("http://192.0.2.1:11434/v1")
        val call = router().textCall()
        assertEquals("", call.apiKey)
        assertEquals("llama3.2", call.model)
        assertTrue(call.client is OpenAiClient)
    }

    @Test
    fun voiceFallsBackFromClaudeToAKeyedAudioProvider() = runBlocking {
        stored[AiProvider.ANTHROPIC] = "sk-ant"
        assertNull(router().voiceProvider())

        stored[AiProvider.OPENAI] = "sk-o"
        val call = router().voiceCall()
        assertEquals(AiProvider.OPENAI, call.provider)
        assertEquals("gpt-4o-mini-transcribe", call.model)

        settings.setVoiceProvider(SettingsStore.VOICE_OFF)
        assertNull(router().voiceProvider())
    }

    @Test
    fun pinnedVoiceProviderWithoutKeyIsNotOffered() = runBlocking {
        stored[AiProvider.ANTHROPIC] = "sk-ant"
        settings.setVoiceProvider(AiProvider.GEMINI.name)
        assertNull(router().voiceProvider())
        stored[AiProvider.GEMINI] = "g-key"
        assertEquals(AiProvider.GEMINI, router().voiceProvider())
    }
}
