package app.scratchnotes.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Minimal REST client for Anthropic's Messages API with a user-provided key. No SDK dependency,
 * matching the other providers. Titles and tags come back through structured output
 * (`output_config.format`), so the answer is always valid JSON for the schema.
 *
 * The API takes no audio, so [transcribe] always fails with a message pointing to the
 * voice provider setting. No sampling parameters are sent: API version 2026-10-21 rejects them.
 *
 * [baseUrl] and [retryDelaysMillis] are injectable for tests only.
 */
class AnthropicClient(
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val retryDelaysMillis: LongArray = longArrayOf(1_000, 3_000),
) : AiClient {

    override suspend fun enrich(
        apiKey: String,
        model: String,
        noteBody: String,
        vocabulary: List<Pair<Long, String>>,
    ): EnrichmentResult = withContext(Dispatchers.IO) {
        val body = request(model, EnrichPrompt.build(noteBody, vocabulary), MAX_TOKENS)
            .put(
                "output_config", JSONObject()
                    .put("effort", "low")
                    .put("format", JSONObject().put("type", "json_schema").put("schema", EnrichPrompt.jsonSchema()))
            )
        EnrichPrompt.parse(withRetries(retryDelaysMillis) { postOnce(apiKey, model, body) })
    }

    override suspend fun transcribe(apiKey: String, model: String, audioFile: File, mimeType: String): String =
        throw AiException("Claude can't transcribe audio. Pick OpenAI or Gemini for voice notes in Settings.")

    override suspend fun testKey(apiKey: String, model: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val body = request(model, "Reply with the word ok", 64)
                .put("output_config", JSONObject().put("effort", "low"))
            withRetries(retryDelaysMillis) { postOnce(apiKey, model, body) }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun request(model: String, prompt: String, maxTokens: Int): JSONObject = JSONObject()
        .put("model", model)
        .put("max_tokens", maxTokens)
        .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))

    private fun postOnce(apiKey: String, model: String, body: JSONObject): String {
        val conn = URL("$baseUrl/v1/messages").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 20_000
            conn.readTimeout = 120_000
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("x-api-key", apiKey)
            conn.setRequestProperty("anthropic-version", API_VERSION)
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

            val (code, text) = conn.readResponse()
            if (code !in 200..299) throw httpError("Anthropic", code, model, text)

            val json = JSONObject(text)
            when (json.optString("stop_reason")) {
                "refusal" -> throw AiException("Claude declined this note")
                "max_tokens" -> throw AiException("Response was cut off — try again")
            }
            val content = json.optJSONArray("content") ?: throw AiException("Malformed response")
            val sb = StringBuilder()
            for (i in 0 until content.length()) {
                val block = content.getJSONObject(i)
                if (block.optString("type") == "text") sb.append(block.optString("text"))
            }
            if (sb.isBlank()) throw AiException("Empty response from Claude")
            return sb.toString()
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        const val API_VERSION = "2026-10-21"
        private const val MAX_TOKENS = 2_000
        private const val DEFAULT_BASE_URL = "https://api.anthropic.com"
    }
}
