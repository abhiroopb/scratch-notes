package app.scratchnotes.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExportImportTest {
    private lateinit var db: AppDb
    private lateinit var repo: NotesRepository
    private lateinit var subject: ExportImport
    private val extraDbs = mutableListOf<AppDb>()

    @Before
    fun setUp() {
        db = newDb()
        repo = NotesRepository(db)
        subject = ExportImport(db, repo)
    }

    @After
    fun tearDown() {
        db.close()
        extraDbs.forEach(AppDb::close)
    }

    @Test
    fun `full export import round trip preserves notes tags suppressions and draft`() = runTest {
        val scheduled = db.noteDao().insert(
            Note(id = 41, body = "scheduled", title = "Schedule", titleSource = "USER", pinned = true,
                eventAtUtc = 10_000L, eventZone = "Asia/Kolkata", eventAllDay = true,
                dismissedEventAtUtc = 9_000L, createdAt = 100L, updatedAt = 200L)
        )
        val trashed = db.noteDao().insert(
            Note(id = 42, body = "trashed", title = "Trash", titleSource = "AI", trashedAt = 300L)
        )
        db.noteDao().insert(
            Note(id = 43, body = "archived", title = "Archive", titleSource = "AI", archivedAt = 400L)
        )
        repo.addTagToNote(scheduled, "personal", "USER")
        repo.addTagToNote(scheduled, "generated", "AI")
        db.tagDao().suppress(TagSuppression(scheduled, "blocked"))
        repo.addTagToNote(trashed, "personal", "USER")
        repo.saveDraft("draft", true, 44_000L, true)

        val fresh = freshTarget()
        val count = fresh.third.importJson(subject.exportJson())
        assertEquals(3, count)
        val imported = fresh.first.noteDao().snapshotAll()
        assertEquals(3, imported.size)
        val importedScheduled = imported.single { it.body == "scheduled" }
        assertTrue(importedScheduled.pinned)
        assertEquals("Asia/Kolkata", importedScheduled.eventZone)
        assertTrue(importedScheduled.eventAllDay)
        assertEquals(9_000L, importedScheduled.dismissedEventAtUtc)
        assertNotEquals(scheduled, importedScheduled.id)
        val links = fresh.first.tagDao().linksForNote(importedScheduled.id)
            .associate { fresh.first.tagDao().byIds(listOf(it.tagId)).single().name to it.source }
        assertEquals(mapOf("personal" to "USER", "generated" to "AI"), links)
        assertEquals(listOf("blocked"), fresh.second.suppressionsFor(importedScheduled.id))
        assertEquals(1, fresh.first.tagDao().tagsWithCounts().count { it.name == "personal" })
        assertNotNull(imported.single { it.body == "trashed" }.trashedAt)
        assertEquals(400L, imported.single { it.body == "archived" }.archivedAt)
        val draft = fresh.second.getDraft()!!
        assertEquals("draft", draft.body)
        assertEquals(44_000L, draft.manualEventAtUtc)
        assertTrue(draft.manualEventAllDay)
    }

    @Test
    fun `import skips blank body notes`() = runTest {
        val json = """{"schemaVersion":2,"notes":[{"body":" "},{"body":"kept"}]}"""
        assertEquals(1, subject.importJson(json))
        assertEquals(listOf("kept"), db.noteDao().snapshotAll().map { it.body })
    }

    @Test
    fun `import only replaces an empty draft`() = runTest {
        val json = """{"schemaVersion":2,"draft":{"body":"incoming","pinned":true},"notes":[]}"""
        repo.saveDraft("existing", false)
        subject.importJson(json)
        assertEquals("existing", repo.getDraft()!!.body)
        repo.saveDraft("", false)
        subject.importJson(json)
        assertEquals("incoming", repo.getDraft()!!.body)
    }

    @Test
    fun `unsupported or missing schema version throws before importing`() = runTest {
        for (json in listOf(
            """{"schemaVersion":99,"notes":[{"body":"bad"}]}""",
            """{"notes":[{"body":"bad"}]}"""
        )) {
            try {
                subject.importJson(json)
                fail("Expected IllegalArgumentException")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
        assertTrue(db.noteDao().snapshotAll().isEmpty())
    }

    @Test
    fun `minimal version one JSON imports without newer event fields`() = runTest {
        val json = """{"schemaVersion":1,"notes":[{"body":"legacy","pinned":true}],"draft":{"body":"old draft"}}"""
        assertEquals(1, subject.importJson(json))
        val note = db.noteDao().snapshotAll().single()
        assertEquals("legacy", note.title)
        assertNull(note.eventZone)
        assertNull(note.eventAtUtc)
        assertFalse(note.eventAllDay)
        assertEquals("old draft", repo.observeDraft().first()!!.body)
    }

    @Test
    fun `repeated import is idempotent thanks to syncId`() = runTest {
        db.noteDao().insert(Note(body = "hello"))
        val json = subject.exportJson()

        val fresh = freshTarget()
        assertEquals(1, fresh.third.importJson(json))
        assertEquals(0, fresh.third.importJson(json))
        val imported = fresh.first.noteDao().snapshotAll().single()
        assertEquals("hello", imported.body)
        assertEquals(db.noteDao().snapshotAll().single().syncId, imported.syncId)
    }

    @Test
    fun `legacy backups without syncId get fresh ids and are not deduped`() = runTest {
        val json = """{"schemaVersion":2,"notes":[{"body":"old"}]}"""
        assertEquals(1, subject.importJson(json))
        assertEquals(1, subject.importJson(json))
        val notes = db.noteDao().snapshotAll()
        assertEquals(2, notes.size)
        assertTrue(notes.all { it.syncId.isNotBlank() })
        assertEquals(2, notes.map { it.syncId }.toSet().size)
    }

    @Test
    fun `duplicate syncIds inside one backup import only once`() = runTest {
        val json = """{"schemaVersion":3,"notes":[
            {"body":"a","syncId":"same"},{"body":"b","syncId":"same"}]}"""
        assertEquals(1, subject.importJson(json))
        assertEquals("a", db.noteDao().snapshotAll().single().body)
    }

    private fun newDb(): AppDb {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Room.inMemoryDatabaseBuilder(context, AppDb::class.java)
            .allowMainThreadQueries()
            .build()
    }

    private fun freshTarget(): Triple<AppDb, NotesRepository, ExportImport> {
        val freshDb = newDb().also(extraDbs::add)
        val freshRepo = NotesRepository(freshDb)
        return Triple(freshDb, freshRepo, ExportImport(freshDb, freshRepo))
    }
}
