package app.scratchnotes.ai

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AnthropicClientTest {
    private lateinit var server: MockWebServer
    private lateinit var client: AnthropicClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = AnthropicClient(server.url("").toString().removeSuffix("/"), longArrayOf(1, 1))
    }

    @After
    fun tearDown() = server.shutdown()

    @Test
    fun enrichSendsStructuredOutputRequestAndParsesText() = runBlocking {
        server.enqueue(message("""{"title":"Hiking plan","existingTagIds":[7],"newTags":["outdoors"]}"""))

        val result = client.enrich("sk-test", "claude-haiku-5-5", "a note", listOf(7L to "trips"))

        assertEquals("Hiking plan", result.title)
        assertEquals(listOf(7L), result.existingTagIds)
        assertEquals(listOf("outdoors"), result.newTags)
        val request = server.takeRequest()
        assertEquals("/v1/messages", request.path)
        assertEquals("sk-test", request.getHeader("x-api-key"))
        assertEquals(AnthropicClient.API_VERSION, request.getHeader("anthropic-version"))
        val body = JSONObject(request.body.readUtf8())
        assertEquals("claude-haiku-5-5", body.getString("model"))
        assertFalse(body.has("temperature"))
        val format = body.getJSONObject("output_config").getJSONObject("format")
        assertEquals("json_schema", format.getString("type"))
        assertFalse(format.getJSONObject("schema").getBoolean("additionalProperties"))
        val prompt = body.getJSONArray("messages").getJSONObject(0).getString("content")
        assertTrue(prompt.contains("<note>\na note\n</note>"))
        assertTrue(prompt.contains("7|trips"))
    }

    @Test
    fun skipsThinkingBlocks() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                JSONObject()
                    .put("stop_reason", "end_turn")
                    .put(
                        "content", JSONArray()
                            .put(JSONObject().put("type", "thinking").put("thinking", ""))
                            .put(JSONObject().put("type", "text").put("text", """{"title":"T","existingTagIds":[],"newTags":[]}"""))
                    ).toString()
            )
        )
        assertEquals("T", client.enrich("k", "m", "b", emptyList()).title)
    }

    @Test
    fun refusalAndErrorsSurfaceUsefulMessages() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                JSONObject().put("stop_reason", "refusal").put("content", JSONArray()).toString()
            )
        )
        assertTrue(expectAiException { client.enrich("k", "m", "b", emptyList()) }.message!!.contains("declined"))

        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"type":"error","error":{"type":"authentication_error","message":"invalid x-api-key"}}"""))
        val rejected = expectAiException { client.enrich("k", "m", "b", emptyList()) }
        assertEquals(401, rejected.code)
        assertTrue(rejected.message!!.contains("API key rejected: invalid x-api-key"))
    }

    @Test
    fun retriesOverloaded() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(529).setBody("""{"error":{"message":"Overloaded"}}"""))
        server.enqueue(message("""{"title":"T","existingTagIds":[],"newTags":[]}"""))
        assertEquals("T", client.enrich("k", "m", "b", emptyList()).title)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun transcribeExplainsClaudeHasNoAudio() = runBlocking {
        val e = expectAiException { client.transcribe("k", "m", File("x.m4a"), "audio/mp4") }
        assertTrue(e.message!!.contains("can't transcribe"))
        assertEquals(0, server.requestCount)
    }

    private fun message(text: String) = MockResponse().setResponseCode(200).setBody(
        JSONObject()
            .put("stop_reason", "end_turn")
            .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", text)))
            .toString()
    )

    private suspend fun expectAiException(block: suspend () -> Unit): AiException {
        try {
            block()
            fail("Expected AiException")
        } catch (e: AiException) {
            return e
        }
        error("unreachable")
    }
}
