package app.scratchnotes.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface DraftDao {
    @Query("SELECT * FROM draft WHERE id = 0")
    suspend fun get(): Draft?

    @Query("SELECT * FROM draft WHERE id = 0")
    fun observe(): Flow<Draft?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(draft: Draft)

    @Query("DELETE FROM draft WHERE id = 0")
    suspend fun clear()
}

@Dao
interface NoteDao {
    @Insert
    suspend fun insert(note: Note): Long

    @Update
    suspend fun update(note: Note)

    @Query("SELECT * FROM notes WHERE id = :id")
    suspend fun get(id: Long): Note?

    @Query("SELECT * FROM notes WHERE id = :id")
    fun observe(id: Long): Flow<Note?>

    @Query(
        """SELECT * FROM notes WHERE trashedAt IS NULL AND archivedAt IS NULL
           ORDER BY pinned DESC, updatedAt DESC"""
    )
    fun observeActive(): Flow<List<Note>>

    @Query(
        """SELECT * FROM notes WHERE trashedAt IS NULL AND archivedAt IS NOT NULL
           ORDER BY archivedAt DESC"""
    )
    fun observeArchived(): Flow<List<Note>>

    /** Searches active AND archived notes (archived sort last, badged in the UI). */
    @Query(
        """SELECT DISTINCT n.* FROM notes n
           LEFT JOIN note_tags nt ON nt.noteId = n.id
           LEFT JOIN tags t ON t.id = nt.tagId
           WHERE n.trashedAt IS NULL AND (
             n.title LIKE :q ESCAPE '\' OR
             n.body LIKE :q ESCAPE '\' OR
             t.name LIKE :q ESCAPE '\'
           )
           ORDER BY (n.archivedAt IS NOT NULL), n.pinned DESC, n.updatedAt DESC"""
    )
    fun search(q: String): Flow<List<Note>>

    @Query(
        """SELECT n.* FROM notes n
           JOIN note_tags nt ON nt.noteId = n.id
           WHERE n.trashedAt IS NULL AND n.archivedAt IS NULL AND nt.tagId = :tagId
           ORDER BY n.pinned DESC, n.updatedAt DESC"""
    )
    fun observeByTag(tagId: Long): Flow<List<Note>>

    @Query("SELECT * FROM notes WHERE trashedAt IS NOT NULL ORDER BY trashedAt DESC")
    fun observeTrash(): Flow<List<Note>>

    @Query("SELECT COUNT(*) FROM notes WHERE trashedAt IS NULL AND archivedAt IS NULL")
    fun observeActiveCount(): Flow<Int>

    @Query(
        """UPDATE notes SET trashedAt = :at,
           dismissedEventAtUtc = COALESCE(eventAtUtc, dismissedEventAtUtc),
           eventAtUtc = NULL
           WHERE id = :id"""
    )
    suspend fun trash(id: Long, at: Long)

    @Query(
        """UPDATE notes SET trashedAt = :at,
           dismissedEventAtUtc = COALESCE(eventAtUtc, dismissedEventAtUtc),
           eventAtUtc = NULL
           WHERE id IN (:ids)"""
    )
    suspend fun trashByIds(ids: List<Long>, at: Long)

    /** Restoring from trash also un-archives, so the note reappears on Home. */
    @Query("UPDATE notes SET trashedAt = NULL, archivedAt = NULL WHERE id = :id")
    suspend fun restore(id: Long)

    @Query("UPDATE notes SET archivedAt = :at WHERE id IN (:ids)")
    suspend fun archiveByIds(ids: List<Long>, at: Long)

    @Query("UPDATE notes SET archivedAt = NULL WHERE id = :id")
    suspend fun unarchive(id: Long)

    @Query("UPDATE notes SET archivedAt = NULL WHERE id IN (:ids)")
    suspend fun unarchiveByIds(ids: List<Long>)

    @Query("DELETE FROM notes WHERE trashedAt IS NOT NULL AND trashedAt < :cutoff")
    suspend fun purgeTrash(cutoff: Long)

    @Query("SELECT id FROM notes WHERE trashedAt IS NOT NULL AND trashedAt < :cutoff")
    suspend fun trashIdsBefore(cutoff: Long): List<Long>

    @Query("SELECT id FROM notes WHERE archivedAt IS NOT NULL AND trashedAt IS NULL AND archivedAt < :cutoff")
    suspend fun archivedIdsBefore(cutoff: Long): List<Long>

    @Query("DELETE FROM notes WHERE id = :id")
    suspend fun deleteForever(id: Long)

    // Pinning is a display preference, not an edit: deliberately leaves
    // updatedAt (and the card's "last updated" label) untouched.
    @Query("UPDATE notes SET pinned = :pinned WHERE id = :id")
    suspend fun setPinned(id: Long, pinned: Boolean)

    @Query("SELECT * FROM notes ORDER BY createdAt ASC")
    suspend fun snapshotAll(): List<Note>

    @Query("SELECT syncId FROM notes")
    suspend fun allSyncIds(): List<String>

    // Targeted column updates — never read-copy-write whole rows, so concurrent
    // autosave and AI enrichment can't clobber each other's fields.

    @Query(
        """UPDATE notes SET body = :body,
           revision = revision + 1,
           updatedAt = :now,
           title = CASE WHEN titleSource = 'FALLBACK' THEN :fallbackTitle ELSE title END
           WHERE id = :id AND body <> :body"""
    )
    suspend fun updateBody(id: Long, body: String, fallbackTitle: String, now: Long)

    @Query("UPDATE notes SET title = :title, titleSource = :source, updatedAt = :now WHERE id = :id")
    suspend fun updateTitle(id: Long, title: String, source: String, now: Long)

    @Query("UPDATE notes SET eventAtUtc = :atUtc, eventZone = :zone, eventAllDay = :allDay, updatedAt = :now WHERE id = :id")
    suspend fun updateEvent(id: Long, atUtc: Long?, zone: String?, allDay: Boolean, now: Long)

    @Query("UPDATE notes SET dismissedEventAtUtc = :millis WHERE id = :id")
    suspend fun updateDismissedEvent(id: Long, millis: Long)

    @Query("UPDATE notes SET enrichStatus = :status, enrichError = :error WHERE id = :id")
    suspend fun updateEnrichStatus(id: Long, status: String, error: String?)

    @Query("UPDATE notes SET title = :title, titleSource = 'AI', enrichStatus = 'DONE', enrichError = NULL WHERE id = :id")
    suspend fun applyAiTitle(id: Long, title: String)

    @Query("UPDATE notes SET enrichStatus = 'DONE', enrichError = NULL WHERE id = :id")
    suspend fun markEnriched(id: Long)

    /** All non-trashed, non-archived notes that still have a schedule (for reminder rescheduling). */
    @Query("SELECT * FROM notes WHERE trashedAt IS NULL AND archivedAt IS NULL AND eventAtUtc IS NOT NULL")
    suspend fun activeWithEvents(): List<Note>

    @Query("UPDATE notes SET dismissedEventAtUtc = eventAtUtc, eventAtUtc = NULL WHERE id IN (:ids)")
    suspend fun clearEventsByIds(ids: List<Long>)
}

@Dao
interface TagDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(tag: Tag): Long

    @Query("SELECT * FROM tags WHERE name = :name")
    suspend fun byName(name: String): Tag?

    @Query("SELECT * FROM tags WHERE id IN (:ids)")
    suspend fun byIds(ids: List<Long>): List<Tag>

    @Query(
        """SELECT t.id AS id, t.name AS name, COUNT(nt.noteId) AS count
           FROM tags t
           JOIN note_tags nt ON nt.tagId = t.id
           JOIN notes n ON n.id = nt.noteId AND n.trashedAt IS NULL AND n.archivedAt IS NULL
           GROUP BY t.id, t.name
           ORDER BY count DESC, t.name ASC"""
    )
    fun observeTagsWithCounts(): Flow<List<TagWithCount>>

    @Query(
        """SELECT t.id AS id, t.name AS name, COUNT(nt.noteId) AS count
           FROM tags t
           JOIN note_tags nt ON nt.tagId = t.id
           JOIN notes n ON n.id = nt.noteId AND n.trashedAt IS NULL AND n.archivedAt IS NULL
           GROUP BY t.id, t.name
           ORDER BY count DESC, t.name ASC"""
    )
    suspend fun tagsWithCounts(): List<TagWithCount>

    @Query(
        """SELECT t.* FROM tags t JOIN note_tags nt ON nt.tagId = t.id
           WHERE nt.noteId = :noteId ORDER BY t.name"""
    )
    fun observeTagsForNote(noteId: Long): Flow<List<Tag>>

    /** Includes archived notes so their cards (Archived screen, search) still show tags. */
    @Query(
        """SELECT nt.noteId AS noteId, t.name AS name
           FROM note_tags nt
           JOIN tags t ON t.id = nt.tagId
           JOIN notes n ON n.id = nt.noteId AND n.trashedAt IS NULL
           ORDER BY t.name"""
    )
    fun observeNoteTagNames(): Flow<List<NoteTagName>>

    @Query(
        """SELECT t.* FROM tags t JOIN note_tags nt ON nt.tagId = t.id
           WHERE nt.noteId = :noteId"""
    )
    suspend fun tagsForNote(noteId: Long): List<Tag>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun link(noteTag: NoteTag)

    @Query("DELETE FROM note_tags WHERE noteId = :noteId AND tagId = :tagId")
    suspend fun unlink(noteId: Long, tagId: Long)

    @Query("DELETE FROM note_tags WHERE noteId = :noteId AND source = 'AI'")
    suspend fun unlinkAiTags(noteId: Long)

    @Query("SELECT * FROM note_tags WHERE noteId = :noteId")
    suspend fun linksForNote(noteId: Long): List<NoteTag>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun suppress(s: TagSuppression)

    @Query("DELETE FROM tag_suppressions WHERE noteId = :noteId AND tagName = :tagName")
    suspend fun unsuppress(noteId: Long, tagName: String)

    @Query("SELECT tagName FROM tag_suppressions WHERE noteId = :noteId")
    suspend fun suppressionsFor(noteId: Long): List<String>

    @Query("DELETE FROM tag_suppressions WHERE noteId IN (:noteIds)")
    suspend fun deleteSuppressionsForNotes(noteIds: List<Long>)

    @Query(
        """DELETE FROM tags WHERE id NOT IN (SELECT DISTINCT tagId FROM note_tags)"""
    )
    suspend fun deleteOrphans()
}
