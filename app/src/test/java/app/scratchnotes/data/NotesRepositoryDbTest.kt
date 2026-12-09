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
import java.time.LocalDate
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotesRepositoryDbTest {
    private lateinit var db: AppDb
    private lateinit var repo: NotesRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDb::class.java)
            .allowMainThreadQueries()
            .build()
        repo = NotesRepository(db)
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `saveDraft and getDraft round trip all fields`() = runTest {
        repo.saveDraft("remember this", true, 1234L, true)
        val draft = repo.getDraft()!!
        assertEquals("remember this", draft.body)
        assertTrue(draft.pinned)
        assertEquals(1234L, draft.manualEventAtUtc)
        assertTrue(draft.manualEventAllDay)
    }

    @Test
    fun `saving an empty body clears the draft`() = runTest {
        repo.saveDraft("text", false)
        repo.saveDraft("", true)
        assertNull(repo.getDraft())
    }

    @Test
    fun `commit bumps epoch and rejects a stale autosave`() = runTest {
        repo.saveDraft("draft", false)
        val staleEpoch = repo.draftEpoch()
        assertNotNull(repo.commitDraft("committed", false))
        repo.saveDraft("resurrected", false, epoch = staleEpoch)
        assertNull(repo.getDraft())
    }

    @Test
    fun `clearDraft returns body bumps epoch and rejects a stale write`() = runTest {
        repo.saveDraft("undo me", true)
        val staleEpoch = repo.draftEpoch()
        assertEquals("undo me", repo.clearDraft())
        assertTrue(repo.draftEpoch() > staleEpoch)
        repo.saveDraft("stale", false, epoch = staleEpoch)
        assertNull(repo.getDraft())
    }

    @Test
    fun `commitDraft creates fallback titled note clears draft and returns id`() = runTest {
        repo.saveDraft("old draft", false)
        val id = repo.commitDraft("  First line  \nsecond", true)!!
        val note = repo.getNote(id)!!
        assertEquals("First line", note.title)
        assertEquals("FALLBACK", note.titleSource)
        assertTrue(note.pinned)
        assertNull(repo.getDraft())
    }

    @Test
    fun `commitDraft ignores blank body and creates nothing`() = runTest {
        assertNull(repo.commitDraft(" \n ", false))
        assertEquals(0, repo.observeActiveCount().first())
    }

    @Test
    fun `appendToDraft uses text when empty and blank line when nonempty`() = runTest {
        repo.appendToDraft("one")
        assertEquals("one", repo.getDraft()!!.body)
        repo.appendToDraft("two")
        assertEquals("one\n\ntwo", repo.getDraft()!!.body)
    }

    @Test
    fun `importDraftIfEmpty preserves nonblank draft and fills empty draft`() = runTest {
        repo.saveDraft("keep", true)
        repo.importDraftIfEmpty("ignore", false, 10L, true)
        assertEquals("keep", repo.getDraft()!!.body)
        repo.saveDraft("", false)
        repo.importDraftIfEmpty("imported", false, 10L, true)
        assertEquals("imported", repo.getDraft()!!.body)
        assertEquals(10L, repo.getDraft()!!.manualEventAtUtc)
    }

    @Test
    fun `updateBody updates fallback title timestamp and revision`() = runTest {
        val id = repo.commitDraft("old", false)!!
        val before = repo.getNote(id)!!
        Thread.sleep(2)
        repo.updateBody(id, "new title\nbody")
        val after = repo.getNote(id)!!
        assertEquals("new title", after.title)
        assertTrue(after.updatedAt > before.updatedAt)
        assertEquals(before.revision + 1, after.revision)
    }

    @Test
    fun `pin trash and restore round trip`() = runTest {
        val id = repo.commitDraft("note", false)!!
        val beforePin = repo.getNote(id)!!
        repo.setPinned(id, true)
        val pinned = repo.getNote(id)!!
        assertTrue(pinned.pinned)
        // Pinning is a display preference, not an edit: updatedAt must not move.
        assertEquals(beforePin.updatedAt, pinned.updatedAt)
        repo.trash(id)
        assertNotNull(repo.getNote(id)!!.trashedAt)
        repo.restore(id)
        assertNull(repo.getNote(id)!!.trashedAt)
    }

    @Test
    fun `trashing moves active event to dismissed event`() = runTest {
        val id = repo.commitDraft("scheduled", false)!!
        repo.setEvent(id, 55_000L, "America/Los_Angeles", false)
        repo.trash(id)
        val note = repo.getNote(id)!!
        assertNull(note.eventAtUtc)
        assertEquals(55_000L, note.dismissedEventAtUtc)
        assertEquals("America/Los_Angeles", note.eventZone)
    }

    @Test
    fun `deleteForever removes note and its suppressions`() = runTest {
        val id = repo.commitDraft("note", false)!!
        db.tagDao().suppress(TagSuppression(id, "never"))
        repo.deleteForever(id)
        assertNull(repo.getNote(id))
        assertTrue(db.tagDao().suppressionsFor(id).isEmpty())
    }

    @Test
    fun `search treats percent and underscore as literals`() = runTest {
        val percent = repo.commitDraft("cost is 10%", false)!!
        val underscore = repo.commitDraft("snake_case", false)!!
        repo.commitDraft("ordinary value", false)
        assertEquals(listOf(percent), repo.search("%").first().map { it.id })
        assertEquals(listOf(underscore), repo.search("_").first().map { it.id })
    }

    @Test
    fun `archived notes leave active list but stay searchable after active matches`() = runTest {
        val keep = repo.commitDraft("keep me findable", false)!!
        val archive = repo.commitDraft("archive me findable", false)!!
        repo.archiveMany(listOf(archive))

        assertEquals(listOf(keep), repo.observeActive().first().map { it.id })
        assertEquals(listOf(archive), repo.observeArchived().first().map { it.id })
        // Archived notes still match search, ordered after active ones.
        assertEquals(listOf(keep, archive), repo.search("findable").first().map { it.id })

        repo.unarchive(archive)
        assertEquals(setOf(keep, archive), repo.observeActive().first().map { it.id }.toSet())
        assertTrue(repo.observeArchived().first().isEmpty())
    }

    @Test
    fun `unarchiveMany restores several archived notes to the active list`() = runTest {
        val a = repo.commitDraft("first", false)!!
        val b = repo.commitDraft("second", false)!!
        val c = repo.commitDraft("third", false)!!
        repo.archiveMany(listOf(a, b, c))
        assertTrue(repo.observeActive().first().isEmpty())

        repo.unarchiveMany(listOf(a, c))

        assertEquals(setOf(a, c), repo.observeActive().first().map { it.id }.toSet())
        assertEquals(listOf(b), repo.observeArchived().first().map { it.id })

        // Empty input is a no-op rather than an error.
        repo.unarchiveMany(emptyList())
        assertEquals(listOf(b), repo.observeArchived().first().map { it.id })
    }

    @Test
    fun `trashed notes never appear in search even when archived`() = runTest {
        val id = repo.commitDraft("secret findable", false)!!
        repo.archiveMany(listOf(id))
        repo.trashMany(listOf(id))
        assertTrue(repo.search("findable").first().isEmpty())
    }

    @Test
    fun `bulk trash and restore clear both trashed and archived state`() = runTest {
        val a = repo.commitDraft("first", false)!!
        val b = repo.commitDraft("second", false)!!
        repo.archiveMany(listOf(a))
        repo.trashMany(listOf(a, b))

        assertTrue(repo.observeActive().first().isEmpty())
        assertTrue(repo.observeArchived().first().isEmpty())
        assertEquals(setOf(a, b), repo.observeTrash().first().map { it.id }.toSet())

        repo.restore(a)
        val restored = repo.getNote(a)!!
        assertNull(restored.trashedAt)
        assertNull(restored.archivedAt)
        assertEquals(listOf(a), repo.observeActive().first().map { it.id })
    }

    @Test
    fun `clearExpiredEvents handles timed and zone aware all day boundaries`() = runTest {
        val zone = ZoneId.of("America/Los_Angeles")
        val today = LocalDate.of(2026, 7, 11)
        val start = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val noon = today.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        val nextMidnight = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val yesterday = repo.commitDraft("yesterday", false)!!
        val earlierToday = repo.commitDraft("earlier today", false)!!
        val laterToday = repo.commitDraft("later today", false)!!
        val allDay = repo.commitDraft("today", false)!!
        repo.setEvent(yesterday, start - 1, zone.id, false)
        repo.setEvent(earlierToday, noon - 1, zone.id, false)
        repo.setEvent(laterToday, noon + 1, zone.id, false)
        repo.setEvent(allDay, start, zone.id, true)

        repo.clearExpiredEvents(noon)
        // Yesterday's timed event is gone, but anything dated today survives all
        // day — even if its time has already passed.
        assertNull(repo.getNote(yesterday)!!.eventAtUtc)
        assertNotNull(repo.getNote(earlierToday)!!.eventAtUtc)
        assertNotNull(repo.getNote(laterToday)!!.eventAtUtc)
        assertNotNull(repo.getNote(allDay)!!.eventAtUtc)
        repo.clearExpiredEvents(nextMidnight)
        assertNull(repo.getNote(earlierToday)!!.eventAtUtc)
        assertNull(repo.getNote(laterToday)!!.eventAtUtc)
        assertNull(repo.getNote(allDay)!!.eventAtUtc)
    }

    @Test
    fun `maintenance purges old trash and suppressions keeps recent and deletes orphan tags`() = runTest {
        val now = System.currentTimeMillis()
        val old = db.noteDao().insert(Note(body = "old", title = "old", trashedAt = now - 31L * DAY))
        val recent = db.noteDao().insert(Note(body = "recent", title = "recent", trashedAt = now - 29L * DAY))
        db.tagDao().suppress(TagSuppression(old, "old-tag"))
        db.tagDao().suppress(TagSuppression(recent, "recent-tag"))
        db.tagDao().insert(Tag(name = "orphan"))
        repo.maintenance()
        assertNull(repo.getNote(old))
        assertTrue(repo.suppressionsFor(old).isEmpty())
        assertNotNull(repo.getNote(recent))
        assertEquals(listOf("recent-tag"), repo.suppressionsFor(recent))
        assertNull(db.tagDao().byName("orphan"))
    }

    @Test
    fun `maintenance honors a custom trash retention and zero keeps trash forever`() = runTest {
        val now = System.currentTimeMillis()
        val old = db.noteDao().insert(Note(body = "old", title = "old", trashedAt = now - 10L * DAY))
        val recent = db.noteDao().insert(Note(body = "new", title = "new", trashedAt = now - 5L * DAY))

        repo.maintenance(trashRetentionDays = 7, now = now)
        assertNull(repo.getNote(old))
        assertNotNull(repo.getNote(recent))

        repo.maintenance(trashRetentionDays = 0, now = now + 400L * DAY)
        assertNotNull(repo.getNote(recent))
    }

    @Test
    fun `maintenance moves expired archived notes to trash and keeps them with zero retention`() = runTest {
        val now = System.currentTimeMillis()
        val oldArchived = db.noteDao().insert(
            Note(body = "old archive", title = "old archive", archivedAt = now - 100L * DAY)
        )
        val recentArchived = db.noteDao().insert(
            Note(body = "recent archive", title = "recent archive", archivedAt = now - 10L * DAY)
        )

        // Default (0) keeps archived notes forever.
        repo.maintenance(now = now)
        assertNull(repo.getNote(oldArchived)!!.trashedAt)

        repo.maintenance(archiveRetentionDays = 90, now = now)
        assertNotNull(repo.getNote(oldArchived)!!.trashedAt)
        assertNull(repo.getNote(recentArchived)!!.trashedAt)
        assertEquals(
            listOf(oldArchived),
            repo.observeTrash().first().map { it.id },
        )
        // Freshly trashed — not purged by the trash cutoff in the same run.
        assertNotNull(repo.getNote(oldArchived))
    }

    @Test
    fun `tag add normalizes reuses and unsuppresses while remove suppresses`() = runTest {
        val first = repo.commitDraft("first", false)!!
        val second = repo.commitDraft("second", false)!!
        repo.addTagToNote(first, " #Hello World ", "USER")
        val tag = repo.tagsForNote(first).single()
        assertEquals("hello-world", tag.name)
        repo.removeTagFromNote(first, tag)
        assertTrue(repo.tagsForNote(first).isEmpty())
        assertEquals(listOf("hello-world"), repo.suppressionsFor(first))
        repo.addTagToNote(first, "Hello World", "USER")
        repo.addTagToNote(second, "hello world", "AI")
        assertTrue(repo.suppressionsFor(first).isEmpty())
        assertEquals(tag.id, repo.tagsForNote(first).single().id)
        assertEquals(tag.id, repo.tagsForNote(second).single().id)
    }

    @Test
    fun `applyEnrichment replaces AI tags preserves user tags skips suppressed and caps total`() = runTest {
        val id = repo.commitDraft("body", false)!!
        repo.addTagToNote(id, "user", "USER")
        repo.addTagToNote(id, "old-ai", "AI")
        repo.addTagToNote(id, "blocked", "USER")
        val blocked = repo.tagsForNote(id).first { it.name == "blocked" }
        repo.removeTagFromNote(id, blocked)
        val existing = db.tagDao().insert(Tag(name = "existing"))
        val applied = repo.applyEnrichment(
            id, 0, " AI title ", listOf(existing),
            listOf("blocked", "new-1", "new-2", "new-3", "new-4", "new-5", "new-6")
        )
        assertTrue(applied)
        val note = repo.getNote(id)!!
        assertEquals("AI title", note.title)
        assertEquals("AI", note.titleSource)
        val names = repo.tagsForNote(id).map { it.name }.toSet()
        assertTrue("user" in names)
        assertTrue("existing" in names)
        assertFalse("old-ai" in names)
        assertFalse("blocked" in names)
        assertEquals(NotesRepository.MAX_TAGS_PER_NOTE, names.size)
    }

    @Test
    fun `applyEnrichment guards revision trash and user title`() = runTest {
        val mismatch = repo.commitDraft("mismatch", false)!!
        assertFalse(repo.applyEnrichment(mismatch, 1, "changed", emptyList(), listOf("tag")))
        assertEquals("mismatch", repo.getNote(mismatch)!!.title)
        assertTrue(repo.tagsForNote(mismatch).isEmpty())

        val trashed = repo.commitDraft("trashed", false)!!
        repo.trash(trashed)
        assertFalse(repo.applyEnrichment(trashed, 0, "changed", emptyList(), emptyList()))

        val userTitle = repo.commitDraft("body", false)!!
        repo.setTitle(userTitle, "Mine", "USER")
        assertTrue(repo.applyEnrichment(userTitle, 0, "AI", emptyList(), emptyList()))
        assertEquals("Mine", repo.getNote(userTitle)!!.title)
        assertEquals("USER", repo.getNote(userTitle)!!.titleSource)
    }

    private companion object {
        const val DAY = 24L * 60 * 60 * 1000
    }
}
