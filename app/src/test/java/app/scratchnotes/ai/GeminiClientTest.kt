package app.scratchnotes.ai

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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
import java.io.RandomAccessFile

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GeminiClientTest {
    private lateinit var server: MockWebServer
    private lateinit var client: GeminiClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = GeminiClient(server.url("").toString().removeSuffix("/"), longArrayOf(1, 1))
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun enrichParsesHappyPath() = runBlocking {
        server.enqueue(geminiResponse("""{"title":"  T  ","existingTagIds":[1,2],"newTags":["foo"]}"""))

        val result = client.enrich("key", "test-model", "body", emptyList())

        assertEquals("T", result.title)
        assertEquals(listOf(1L, 2L), result.existingTagIds)
        assertEquals(listOf("foo"), result.newTags)
    }

    @Test
    fun concatenatesMultipleResponseParts() = runBlocking {
        server.enqueue(geminiResponseParts(
            """{"title":"T","existingTagIds":[1],""" ,
            """"newTags":["foo"]}""",
        ))

        val result = client.enrich("key", "model", "body", emptyList())

        assertEquals("T", result.title)
        assertEquals(listOf(1L), result.existingTagIds)
        assertEquals(listOf("foo"), result.newTags)
    }

    @Test
    fun enrichSendsExpectedRequest() = runBlocking {
        server.enqueue(geminiResponse(validEnrichment()))

        client.enrich("secret-key", "gemini-test", "a note", listOf(7L to "work", 8L to "ideas"))

        val request = server.takeRequest()
        assertTrue(request.path.orEmpty().contains("/v1beta/models/gemini-test:generateContent"))
        assertEquals("secret-key", request.getHeader("x-goog-api-key"))
        val body = request.body.readUtf8()
        assertTrue(body.contains("responseSchema"))
        assertEquals(500, JSONObject(body).getJSONObject("generationConfig").getInt("maxOutputTokens"))
        // Parse the prompt out of the JSON body: raw substring matching is unreliable
        // because Android's org.json escapes '/' as '\/'.
        val prompt = JSONObject(body)
            .getJSONArray("contents").getJSONObject(0)
            .getJSONArray("parts").getJSONObject(0)
            .getString("text")
        assertTrue(prompt.contains("<note>\na note\n</note>"))
        assertTrue(prompt.contains("7|work\n8|ideas"))
    }

    @Test
    fun vocabularyIsCappedAtTwoHundredEntries() = runBlocking {
        server.enqueue(geminiResponse(validEnrichment()))
        val vocabulary = (0L until 250L).map { it to "tag-name-$it" }

        client.enrich("key", "model", "body", vocabulary)

        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("199|tag-name-199"))
        assertFalse(body.contains("249|tag-name-249"))
    }

    @Test
    fun noteBodyIsTruncatedAtEightThousandCharacters() = runBlocking {
        server.enqueue(geminiResponse(validEnrichment()))
        val body = "a".repeat(8_000) + "TRUNCATED_MARKER"

        client.enrich("key", "model", body, emptyList())

        val requestBody = server.takeRequest().body.readUtf8()
        assertTrue(requestBody.contains("a".repeat(8_000)))
        assertFalse(requestBody.contains("TRUNCATED_MARKER"))
    }

    @Test
    fun retriesRateLimitAndServerErrors() = runBlocking {
        for (code in listOf(429, 500)) {
            server.enqueue(MockResponse().setResponseCode(code).setBody("{}"))
            server.enqueue(geminiResponse(validEnrichment()))
            assertEquals("T", client.enrich("key", "model", "body", emptyList()).title)
        }
        assertEquals(4, server.requestCount)
    }

    @Test
    fun clientErrorsAreNotRetriedAndHaveUsefulMessages() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(400).setBody("{}"))
        val rejected = expectGeminiException { client.enrich("key", "model", "body", emptyList()) }
        assertTrue(rejected.message.orEmpty().contains("API key rejected"))
        assertEquals(1, server.requestCount)

        server.enqueue(MockResponse().setResponseCode(404).setBody("{}"))
        val missing = expectGeminiException { client.enrich("key", "chosen-model", "body", emptyList()) }
        assertTrue(missing.message.orEmpty().contains("Model 'chosen-model' not found"))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun persistentRateLimitExhaustsThreeAttempts() = runBlocking {
        repeat(3) { server.enqueue(MockResponse().setResponseCode(429).setBody("{}")) }

        val error = expectGeminiException { client.enrich("key", "model", "body", emptyList()) }

        assertEquals(429, error.code)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun apiErrorBodyMessageIsSurfaced() = runBlocking {
        repeat(3) {
            server.enqueue(MockResponse().setResponseCode(500).setBody("""{"error":{"message":"backend exploded"}}"""))
        }

        val error = expectGeminiException { client.enrich("key", "model", "body", emptyList()) }

        assertTrue(error.message.orEmpty().contains("backend exploded"))
    }

    @Test
    fun rejectsEmptyMissingAndMalformedResponses() = runBlocking {
        val cases = listOf(
            """{"candidates":[]}""" to "Response blocked or empty",
            "{}" to "Empty response from Gemini",
            """{"candidates":[{"content":{}}]}""" to "Malformed response",
        )
        for ((body, expected) in cases) {
            server.enqueue(MockResponse().setResponseCode(200).setBody(body))
            val error = expectGeminiException { client.enrich("key", "model", "body", emptyList()) }
            assertEquals(expected, error.message)
        }
    }

    @Test
    fun testKeyReturnsSuccessAndFailureResults() = runBlocking {
        server.enqueue(geminiResponse("ok"))
        server.enqueue(MockResponse().setResponseCode(401).setBody("{}"))

        assertTrue(client.testKey("key", "model").isSuccess)
        val failure = client.testKey("bad", "model")
        assertTrue(failure.isFailure)
        assertTrue(failure.exceptionOrNull()?.message.orEmpty().contains("API key rejected"))
    }

    @Test
    fun transcribeConcatenatesPartsAndTrimsText() = runBlocking {
        val audio = File.createTempFile("gemini-audio", ".m4a").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        try {
            server.enqueue(geminiResponseParts("  hello ", "world  "))

            assertEquals("hello world", client.transcribe("key", "audio-model", audio))
            assertEquals(1, server.requestCount)
        } finally {
            audio.delete()
        }
    }

    @Test
    fun transcribeRejectsFilesOverFifteenMegabytesBeforeRequest() = runBlocking {
        val audio = File.createTempFile("gemini-large", ".m4a")
        try {
            RandomAccessFile(audio, "rw").use { it.setLength(16L * 1024 * 1024) }

            val error = expectGeminiException { client.transcribe("key", "audio-model", audio) }

            assertTrue(error.message.orEmpty().contains("Recording too large"))
            assertEquals(0, server.requestCount)
        } finally {
            audio.delete()
        }
    }

    private suspend fun expectGeminiException(block: suspend () -> Unit): GeminiException {
        try {
            block()
            fail("Expected GeminiException")
        } catch (e: GeminiException) {
            return e
        }
        throw AssertionError("unreachable")
    }

    private fun validEnrichment() = """{"title":"T","existingTagIds":[],"newTags":[]}"""

    private fun geminiResponse(text: String): MockResponse = geminiResponseParts(text)

    private fun geminiResponseParts(vararg parts: String): MockResponse {
        val partJson = parts.joinToString(",") { """{"text":${JSONObject.quote(it)}}""" }
        return MockResponse().setResponseCode(200).setBody(
            """{"candidates":[{"content":{"parts":[$partJson]}}]}"""
        )
    }
}
