package app.scratchnotes.ai

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OpenAiClientTest {
    private lateinit var server: MockWebServer
    private lateinit var client: OpenAiClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = OpenAiClient(server.url("/v1/").toString(), "OpenAI", longArrayOf(1, 1))
    }

    @After
    fun tearDown() = server.shutdown()

    @Test
    fun enrichUsesJsonModeAndBearerKey() = runBlocking {
        server.enqueue(chat("""{"title":"Groceries","existingTagIds":[],"newTags":["food"]}"""))

        val result = client.enrich("sk-o", "gpt-5-mini", "milk eggs", emptyList())

        assertEquals("Groceries", result.title)
        assertEquals(listOf("food"), result.newTags)
        val request = server.takeRequest()
        assertEquals("/v1/chat/completions", request.path)
        assertEquals("Bearer sk-o", request.getHeader("Authorization"))
        val body = JSONObject(request.body.readUtf8())
        assertEquals("json_object", body.getJSONObject("response_format").getString("type"))
        assertFalse(body.has("temperature"))
        val prompt = body.getJSONArray("messages").getJSONObject(0).getString("content")
        assertTrue(prompt.contains("JSON object"))
    }

    @Test
    fun blankKeySendsNoAuthorizationHeader() = runBlocking {
        server.enqueue(chat("ok"))
        assertTrue(client.testKey("", "local-model").isSuccess)
        assertNull(server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun transcribePostsMultipartAndReadsText() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"text":"  hello there "}"""))
        val audio = File.createTempFile("voice", ".m4a").apply { writeBytes(byteArrayOf(1, 2, 3)) }

        assertEquals("hello there", client.transcribe("sk-o", "gpt-4o-mini-transcribe", audio, "audio/mp4"))

        val request = server.takeRequest()
        assertEquals("/v1/audio/transcriptions", request.path)
        assertTrue(request.getHeader("Content-Type")!!.startsWith("multipart/form-data; boundary="))
        val body = request.body.readUtf8()
        assertTrue(body.contains("gpt-4o-mini-transcribe"))
        assertTrue(body.contains("filename=\"${audio.name}\""))
    }

    @Test
    fun missingTranscriptionEndpointSaysSo() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        val audio = File.createTempFile("voice", ".m4a").apply { writeBytes(byteArrayOf(1)) }
        val e = runCatching { client.transcribe("k", "m", audio, "audio/mp4") }.exceptionOrNull()
        assertTrue(e is AiException && e.message!!.contains("no transcription endpoint"))
    }

    private fun chat(content: String) = MockResponse().setResponseCode(200).setBody(
        JSONObject().put(
            "choices", JSONArray().put(
                JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content))
            )
        ).toString()
    )
}
