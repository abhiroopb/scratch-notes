package app.scratchnotes.data

import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.text.Normalizer
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * Single owner of all note/draft persistence. Draft writes are serialized with a
 * mutex so a pending autosave can never race Save/Clear.
 */
class NotesRepository(private val db: AppDb) {
    private val draftMutex = Mutex()
    @Volatile private var draftEpoch = 0L
    private val draftDao = db.draftDao()
    private val noteDao = db.noteDao()
    private val tagDao = db.tagDao()

    // ---- Draft ----

    fun observeDraft(): Flow<Draft?> = draftDao.observe()

    fun draftEpoch(): Long = draftEpoch

    suspend fun getDraft(): Draft? = draftMutex.withLock { draftDao.get() }

    suspend fun saveDraft(
        body: String,
        pinned: Boolean,
        manualEventAtUtc: Long? = null,
        manualEventAllDay: Boolean = false,
        epoch: Long? = null,
    ) = draftMutex.withLock {
        if (epoch != null && epoch != draftEpoch) return@withLock
        if (body.isEmpty()) draftDao.clear()
        else draftDao.upsert(
            Draft(
                body = body,
                pinned = pinned,
                manualEventAtUtc = manualEventAtUtc,
                manualEventAllDay = manualEventAllDay,
                updatedAt = System.currentTimeMillis(),
            )
        )
    }

    suspend fun appendToDraft(text: String) = draftMutex.withLock {
        val existing = draftDao.get()
        val body = if (existing == null || existing.body.isBlank()) text
        else existing.body.trimEnd() + "\n\n" + text
        draftDao.upsert(
            Draft(
                body = body,
                pinned = existing?.pinned ?: false,
                manualEventAtUtc = existing?.manualEventAtUtc,
                manualEventAllDay = existing?.manualEventAllDay ?: false,
            )
        )
    }

    /** Returns the cleared draft body so the caller can offer undo. */
    suspend fun clearDraft(): String? = draftMutex.withLock {
        draftEpoch++
        val d = draftDao.get()
        draftDao.clear()
        d?.body?.takeIf { it.isNotEmpty() }
    }

    suspend fun restoreDraft(body: String, pinned: Boolean) = saveDraft(body, pinned)

    /** Commits the draft as a new note. Returns the new note id, or null if empty. */
    suspend fun commitDraft(body: String, pinned: Boolean): Long? = draftMutex.withLock {
        draftEpoch++
        if (body.isBlank()) return@withLock null
        db.withTransaction {
            val now = System.currentTimeMillis()
            val id = noteDao.insert(
                Note(
                    body = body,
                    title = fallbackTitle(body),
                    titleSource = "FALLBACK",
                    pinned = pinned,
                    createdAt = now,
                    updatedAt = now,
                )
            )
            draftDao.clear()
            id
        }
    }

    suspend fun importDraftIfEmpty(
        body: String,
        pinned: Boolean,
        manualEventAtUtc: Long? = null,
        manualEventAllDay: Boolean = false,
    ) = draftMutex.withLock {
        if (draftDao.get()?.body.isNullOrBlank()) {
            draftDao.upsert(
                Draft(
                    body = body,
                    pinned = pinned,
                    manualEventAtUtc = manualEventAtUtc,
                    manualEventAllDay = manualEventAllDay,
                )
            )
        }
    }

    // ---- Notes ----

    fun observeNote(id: Long): Flow<Note?> = noteDao.observe(id)
    suspend fun getNote(id: Long): Note? = noteDao.get(id)
    fun observeActive(): Flow<List<Note>> = noteDao.observeActive()
    fun observeArchived(): Flow<List<Note>> = noteDao.observeArchived()
    fun observeTrash(): Flow<List<Note>> = noteDao.observeTrash()
    fun observeActiveCount(): Flow<Int> = noteDao.observeActiveCount()
    fun observeByTag(tagId: Long): Flow<List<Note>> = noteDao.observeByTag(tagId)

    fun search(raw: String): Flow<List<Note>> {
        val escaped = raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        return noteDao.search("%$escaped%")
    }

    suspend fun updateBody(id: Long, body: String) {
        noteDao.updateBody(id, body, fallbackTitle(body), System.currentTimeMillis())
    }

    suspend fun setTitle(id: Long, title: String, source: String) {
        noteDao.updateTitle(id, title, source, System.currentTimeMillis())
    }

    suspend fun setPinned(id: Long, pinned: Boolean) = noteDao.setPinned(id, pinned)

    suspend fun trash(id: Long) = noteDao.trash(id, System.currentTimeMillis())

    suspend fun trashMany(ids: Collection<Long>) {
        if (ids.isNotEmpty()) noteDao.trashByIds(ids.toList(), System.currentTimeMillis())
    }

    suspend fun archiveMany(ids: Collection<Long>) {
        if (ids.isNotEmpty()) noteDao.archiveByIds(ids.toList(), System.currentTimeMillis())
    }

    suspend fun unarchive(id: Long) = noteDao.unarchive(id)

    suspend fun unarchiveMany(ids: Collection<Long>) {
        if (ids.isNotEmpty()) noteDao.unarchiveByIds(ids.toList())
    }

    suspend fun restore(id: Long) = noteDao.restore(id)
    suspend fun deleteForever(id: Long) = db.withTransaction {
        tagDao.deleteSuppressionsForNotes(listOf(id))
        noteDao.deleteForever(id)
    }

    suspend fun setEvent(id: Long, atUtc: Long?, zone: String?, allDay: Boolean) {
        noteDao.updateEvent(id, atUtc, zone, allDay, System.currentTimeMillis())
    }

    suspend fun dismissEventSuggestion(id: Long, suggestedUtc: Long) {
        noteDao.updateDismissedEvent(id, suggestedUtc)
    }

    suspend fun setEnrichStatus(id: Long, status: String, error: String? = null) {
        noteDao.updateEnrichStatus(id, status, error)
    }

    suspend fun activeWithEvents(): List<Note> = noteDao.activeWithEvents()

    /** Clears schedules whose date has passed (timed: instant; all-day: end of day). */
    suspend fun clearExpiredEvents(now: Long = System.currentTimeMillis()) {
        val ids = noteDao.activeWithEvents()
            .filter { eventExpired(it.eventAtUtc!!, it.eventAllDay, it.eventZone, now) }
            .map { it.id }
        if (ids.isNotEmpty()) noteDao.clearEventsByIds(ids)
    }

    /**
     * Retention housekeeping, called at app start:
     * - archived notes older than [archiveRetentionDays] move to trash (0 = keep forever)
     * - trashed notes older than [trashRetentionDays] are purged (0 = keep forever)
     * - orphaned tags are dropped and expired schedules cleared
     */
    suspend fun maintenance(
        trashRetentionDays: Int = 30,
        archiveRetentionDays: Int = 0,
        now: Long = System.currentTimeMillis(),
    ) {
        db.withTransaction {
            if (archiveRetentionDays > 0) {
                val cutoff = now - archiveRetentionDays * DAY_MS
                val ids = noteDao.archivedIdsBefore(cutoff)
                if (ids.isNotEmpty()) noteDao.trashByIds(ids, now)
            }
            if (trashRetentionDays > 0) {
                val cutoff = now - trashRetentionDays * DAY_MS
                val ids = noteDao.trashIdsBefore(cutoff)
                if (ids.isNotEmpty()) tagDao.deleteSuppressionsForNotes(ids)
                noteDao.purgeTrash(cutoff)
            }
        }
        tagDao.deleteOrphans()
        clearExpiredEvents(now)
    }

    // ---- Tags ----

    fun observeTagsWithCounts(): Flow<List<TagWithCount>> = tagDao.observeTagsWithCounts()
    fun observeNoteTagNames(): Flow<List<NoteTagName>> = tagDao.observeNoteTagNames()
    suspend fun tagsWithCounts(): List<TagWithCount> = tagDao.tagsWithCounts()
    fun observeTagsForNote(noteId: Long): Flow<List<Tag>> = tagDao.observeTagsForNote(noteId)
    suspend fun tagsForNote(noteId: Long): List<Tag> = tagDao.tagsForNote(noteId)
    suspend fun suppressionsFor(noteId: Long): List<String> = tagDao.suppressionsFor(noteId)

    suspend fun addTagToNote(noteId: Long, rawName: String, source: String) {
        val name = normalizeTag(rawName) ?: return
        db.withTransaction {
            val tag = tagDao.byName(name) ?: run {
                val id = tagDao.insert(Tag(name = name))
                if (id > 0) Tag(id = id, name = name) else tagDao.byName(name)!!
            }
            tagDao.link(NoteTag(noteId = noteId, tagId = tag.id, source = source))
            tagDao.unsuppress(noteId, name)
        }
    }

    suspend fun removeTagFromNote(noteId: Long, tag: Tag) {
        db.withTransaction {
            tagDao.unlink(noteId, tag.id)
            tagDao.suppress(TagSuppression(noteId = noteId, tagName = tag.name))
        }
    }

    /**
     * Applies an AI enrichment result. Only applied if the note body hasn't changed
     * since the request (revision guard) and only over non-user-owned metadata.
     */
    suspend fun applyEnrichment(
        noteId: Long,
        requestRevision: Long,
        title: String?,
        existingTagIds: List<Long>,
        newTags: List<String>,
    ): Boolean = db.withTransaction {
        val note = noteDao.get(noteId) ?: return@withTransaction false
        if (note.trashedAt != null) return@withTransaction false
        if (note.revision != requestRevision) return@withTransaction false

        if (!title.isNullOrBlank() && note.titleSource != "USER") {
            noteDao.applyAiTitle(noteId, title.trim().take(80))
        } else {
            noteDao.markEnriched(noteId)
        }

        val suppressed = tagDao.suppressionsFor(noteId).toSet()
        val userTagIds = tagDao.linksForNote(noteId).filter { it.source == "USER" }.map { it.tagId }.toSet()

        // Replace previous AI tags with the new set.
        tagDao.unlinkAiTags(noteId)

        var slots = MAX_TAGS_PER_NOTE - userTagIds.size
        val validExisting = tagDao.byIds(existingTagIds.distinct())
        for (tag in validExisting) {
            if (slots <= 0) break
            if (tag.name in suppressed || tag.id in userTagIds) continue
            tagDao.link(NoteTag(noteId = noteId, tagId = tag.id, source = "AI"))
            slots--
        }
        for (raw in newTags) {
            if (slots <= 0) break
            val name = normalizeTag(raw) ?: continue
            if (name in suppressed) continue
            val tag = tagDao.byName(name) ?: run {
                val id = tagDao.insert(Tag(name = name))
                if (id > 0) Tag(id = id, name = name) else tagDao.byName(name)!!
            }
            if (tag.id in userTagIds) continue
            tagDao.link(NoteTag(noteId = noteId, tagId = tag.id, source = "AI"))
            slots--
        }
        true
    }

    companion object {
        const val MAX_TAGS_PER_NOTE = 6
        private const val DAY_MS = 24L * 60 * 60 * 1000

        /**
         * True when a schedule's day has fully passed. Both timed and all-day
         * events stay live until the end of their local day, so something
         * scheduled for 9 AM today still shows in Upcoming all day.
         */
        fun eventExpired(
            atUtc: Long,
            allDay: Boolean,
            zone: String? = null,
            now: Long = System.currentTimeMillis(),
        ): Boolean {
            val eventZone = try {
                zone?.let(ZoneId::of) ?: ZoneId.systemDefault()
            } catch (_: Exception) {
                ZoneId.systemDefault()
            }
            val endOfDay = Instant.ofEpochMilli(atUtc)
                .atZone(eventZone)
                .toLocalDate()
                .plusDays(1)
                .atStartOfDay(eventZone)
                .toInstant()
                .toEpochMilli()
            return endOfDay <= now
        }

        fun fallbackTitle(body: String): String {
            val line = body.lineSequence().map { it.trim().removePrefix("☐").removePrefix("☑").trim() }
                .firstOrNull { it.isNotEmpty() } ?: return "Untitled"
            return line.take(60)
        }

        fun normalizeTag(raw: String): String? {
            var s = Normalizer.normalize(raw, Normalizer.Form.NFC)
                .trim().removePrefix("#").trim()
                .lowercase(Locale.ROOT)
                .replace(Regex("\\s+"), "-")
                .replace(Regex("[^\\p{L}\\p{N}_-]"), "")
                .replace(Regex("-{2,}"), "-")
            if (s.length > 30) s = s.take(30)
            s = s.trim('-')
            return s.takeIf { it.isNotBlank() && it.any { c -> c != '_' } }
        }
    }
}
