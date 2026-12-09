package app.scratchnotes.ai

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.scratchnotes.data.AppDb
import app.scratchnotes.data.AiKeys
import app.scratchnotes.data.NotesRepository
import app.scratchnotes.data.SettingsStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executors

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EnricherTest {
    private lateinit var context: Context
    private lateinit var db: AppDb
    private lateinit var repo: NotesRepository
    private lateinit var server: MockWebServer
    private lateinit var scope: CoroutineScope
    private lateinit var settings: SettingsStore
    private val executor = Executors.newSingleThreadExecutor()
    private val dispatcher = executor.asCoroutineDispatcher()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDb::class.java)
            .allowMainThreadQueries()
            .build()
        repo = NotesRepository(db)
        server = MockWebServer()
        server.start()
        scope = CoroutineScope(SupervisorJob() + dispatcher)
        settings = SettingsStore(context)
    }

    @After
    fun tearDown() {
        scope.cancel()
        dispatcher.close()
        db.close()
        server.shutdown()
    }

    @Test
    fun missingApiKeyMarksNoteFailed() = runBlocking {
        val noteId = createNote("Needs enrichment")

        enricher(apiKey = null).enrich(noteId)

        val note = awaitNote(noteId) { it.enrichStatus == "FAILED" }
        assertTrue(note.enrichError.orEmpty().contains("No API key"))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun happyPathAppliesAiTitleTagAndDoneStatus() = runBlocking {
        val noteId = createNote("Plan a hiking trip")
        server.enqueue(enrichmentResponse("  Hiking plan  ", newTags = listOf("outdoors")))

        enricher().enrich(noteId)

        val note = awaitNote(noteId) { it.enrichStatus == "DONE" }
        assertEquals("Hiking plan", note.title)
        assertEquals("AI", note.titleSource)
        assertEquals(listOf("outdoors"), repo.tagsForNote(noteId).map { it.name })
        assertEquals(null, note.enrichError)
    }

    @Test
    fun revisionGuardDoesNotApplyStaleResultAndReturnsToIdle() = runBlocking {
        val noteId = createNote("Original body")
        server.enqueue(
            enrichmentResponse("Stale title", newTags = listOf("stale"))
                .setBodyDelay(500, TimeUnit.MILLISECONDS)
        )

        enricher().enrich(noteId)
        awaitRequestCount(1)
        repo.updateBody(noteId, "Updated body")

        val note = awaitNote(noteId) { it.enrichStatus == "IDLE" && it.revision == 1L }
        assertEquals("Updated body", note.title)
        assertEquals("FALLBACK", note.titleSource)
        assertTrue(repo.tagsForNote(noteId).isEmpty())
    }

    @Test
    fun duplicateCallsForSameRevisionMakeOneRequest() = runBlocking {
        val noteId = createNote("One request")
        server.enqueue(enrichmentResponse("One title").setBodyDelay(300, TimeUnit.MILLISECONDS))
        val enricher = enricher()

        enricher.enrich(noteId)
        enricher.enrich(noteId)

        awaitNote(noteId) { it.enrichStatus == "DONE" }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun apiFailureMarksNoteFailedWithMessage() = runBlocking {
        val noteId = createNote("Will fail")
        repeat(3) {
            server.enqueue(
                MockResponse().setResponseCode(500)
                    .setBody("""{"error":{"message":"service unavailable"}}""")
            )
        }

        enricher().enrich(noteId)

        val note = awaitNote(noteId) { it.enrichStatus == "FAILED" }
        assertTrue(note.enrichError.orEmpty().contains("service unavailable"))
        assertEquals(3, server.requestCount)
    }

    @Test
    fun blankBodyDoesNotMakeRequest() = runBlocking {
        val noteId = createNote("Initially nonblank")
        repo.updateBody(noteId, "")

        enricher().enrich(noteId)
        val enrichmentLaunchFinished = CompletableDeferred<Unit>()
        scope.launch { enrichmentLaunchFinished.complete(Unit) }
        enrichmentLaunchFinished.await()

        assertEquals("IDLE", repo.getNote(noteId)?.enrichStatus)
        assertEquals(0, server.requestCount)
    }

    private fun enricher(apiKey: String? = "test-key"): Enricher {
        val keys = object : AiKeys(context) {
            override fun load(p: AiProvider): String? = apiKey
        }
        val client = GeminiClient(server.url("").toString().removeSuffix("/"), longArrayOf(1, 1))
        runBlocking { settings.setAiProvider(AiProvider.GEMINI) }
        return Enricher(scope, repo, AiRouter(settings, keys) { _, _ -> client })
    }

    private suspend fun createNote(body: String): Long =
        repo.commitDraft(body, pinned = false) ?: error("Expected note to be created")

    private suspend fun awaitNote(
        noteId: Long,
        predicate: (app.scratchnotes.data.Note) -> Boolean,
    ): app.scratchnotes.data.Note {
        var latest = repo.getNote(noteId)
        awaitCondition("note $noteId to reach expected state; latest=$latest") {
            latest = repo.getNote(noteId)
            latest?.let(predicate) == true
        }
        return checkNotNull(latest)
    }

    private suspend fun awaitRequestCount(expected: Int) {
        awaitCondition("MockWebServer to receive $expected request(s)") {
            server.requestCount >= expected
        }
    }

    private suspend fun awaitCondition(message: String, condition: suspend () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            if (condition()) return
            kotlinx.coroutines.delay(50)
        }
        fail("Timed out waiting for $message")
    }

    private fun enrichmentResponse(
        title: String,
        existingTagIds: List<Long> = emptyList(),
        newTags: List<String> = emptyList(),
    ): MockResponse {
        val result = JSONObject()
            .put("title", title)
            .put("existingTagIds", org.json.JSONArray(existingTagIds))
            .put("newTags", org.json.JSONArray(newTags))
            .toString()
        return MockResponse().setResponseCode(200).setBody(
            """{"candidates":[{"content":{"parts":[{"text":${JSONObject.quote(result)}}]}}]}"""
        )
    }
}
