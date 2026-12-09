package app.scratchnotes.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/**
 * Minimal client for OpenAI's API and any server that speaks the same protocol
 * (OpenRouter, Groq, Together, a local Ollama or LM Studio, ...). [baseUrl] includes the
 * version path, for example https://api.openai.com/v1.
 *
 * Titles and tags use Chat Completions in JSON mode; voice notes use
 * /audio/transcriptions, which some compatible servers do not offer.
 */
class OpenAiClient(
    baseUrl: String = OPENAI_BASE_URL,
    private val providerName: String = "OpenAI",
    private val retryDelaysMillis: LongArray = longArrayOf(1_000, 3_000),
) : AiClient {
    private val base = baseUrl.trim().trimEnd('/')

    override suspend fun enrich(
        apiKey: String,
        model: String,
        noteBody: String,
        vocabulary: List<Pair<Long, String>>,
    ): EnrichmentResult = withContext(Dispatchers.IO) {
        val body = chat(model, EnrichPrompt.build(noteBody, vocabulary, jsonHint = true))
            .put("response_format", JSONObject().put("type", "json_object"))
        EnrichPrompt.parse(withRetries(retryDelaysMillis) { chatOnce(apiKey, model, body) })
    }

    override suspend fun transcribe(apiKey: String, model: String, audioFile: File, mimeType: String): String =
        withContext(Dispatchers.IO) {
            checkAudioSize(audioFile)
            withRetries(retryDelaysMillis) { transcribeOnce(apiKey, model, audioFile, mimeType) }.trim()
        }

    override suspend fun testKey(apiKey: String, model: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val body = chat(model, "Reply with the word ok")
            withRetries(retryDelaysMillis) { chatOnce(apiKey, model, body) }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // No temperature or token cap: reasoning models reject temperature, and the two
    // token-cap field names differ between OpenAI and compatible servers.
    private fun chat(model: String, prompt: String): JSONObject = JSONObject()
        .put("model", model)
        .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))

    private fun open(path: String, apiKey: String): HttpURLConnection {
        val conn = URL("$base$path").openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 20_000
        conn.readTimeout = 120_000
        if (apiKey.isNotBlank()) conn.setRequestProperty("Authorization", "Bearer $apiKey")
        return conn
    }

    private fun chatOnce(apiKey: String, model: String, body: JSONObject): String {
        val conn = open("/chat/completions", apiKey)
        try {
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val (code, text) = conn.readResponse()
            if (code !in 200..299) throw httpError(providerName, code, model, text)
            val choices = JSONObject(text).optJSONArray("choices")
            if (choices == null || choices.length() == 0) throw AiException("Empty response from $providerName")
            val message = choices.getJSONObject(0).optJSONObject("message")
                ?: throw AiException("Malformed response")
            if (!message.isNull("refusal") && message.optString("refusal").isNotBlank()) throw AiException("$providerName declined this note")
            if (message.isNull("content")) throw AiException("Empty response from $providerName")
            return message.optString("content").ifBlank { throw AiException("Empty response from $providerName") }
        } finally {
            conn.disconnect()
        }
    }

    private fun transcribeOnce(apiKey: String, model: String, audioFile: File, mimeType: String): String {
        val boundary = "scratch-" + UUID.randomUUID()
        val conn = open("/audio/transcriptions", apiKey)
        try {
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            conn.outputStream.use { out ->
                fun line(s: String) = out.write((s + "\r\n").toByteArray(Charsets.UTF_8))
                line("--$boundary")
                line("Content-Disposition: form-data; name=\"model\"")
                line("")
                line(model)
                line("--$boundary")
                line("Content-Disposition: form-data; name=\"response_format\"")
                line("")
                line("json")
                line("--$boundary")
                line("Content-Disposition: form-data; name=\"file\"; filename=\"${audioFile.name}\"")
                line("Content-Type: $mimeType")
                line("")
                audioFile.inputStream().use { it.copyTo(out) }
                line("")
                line("--$boundary--")
            }
            val (code, text) = conn.readResponse()
            if (code == 404) throw AiException("This server has no transcription endpoint — pick another voice provider")
            if (code !in 200..299) throw httpError(providerName, code, model, text)
            return try {
                JSONObject(text).optString("text")
            } catch (e: Exception) {
                text
            }
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        const val OPENAI_BASE_URL = "https://api.openai.com/v1"
    }
}
