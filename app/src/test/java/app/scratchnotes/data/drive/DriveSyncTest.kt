package app.scratchnotes.data.drive

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.scratchnotes.data.AppDb
import app.scratchnotes.data.ExportImport
import app.scratchnotes.data.Note
import app.scratchnotes.data.NotesRepository
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** In-memory Drive: enough behavior for DriveSync's list/create/update/delete calls. */
private class FakeDriveApi : DriveApi {
    data class Entry(
        var file: DriveFile,
        val parentId: String,
        val mimeType: String,
        var content: ByteArray,
    )

    val entries = mutableMapOf<String, Entry>()
    private var nextId = 1

    override suspend fun list(
        token: String,
        parentId: String?,
        mimeType: String?,
        name: String?,
    ): List<DriveFile> = entries.values.filter {
        it.parentId == (parentId ?: "root") &&
            (mimeType == null || it.mimeType == mimeType) &&
            (name == null || it.file.name == name)
    }.map { it.file }

    override suspend fun createFolder(token: String, name: String, parentId: String?): DriveFile =
        put(name, DriveApi.FOLDER_MIME, parentId ?: "root", emptyMap(), ByteArray(0))

    override suspend fun createFile(
        token: String,
        name: String,
        mimeType: String,
        content: ByteArray,
        parentId: String,
        appProperties: Map<String, String>,
        contentMimeType: String,
    ): DriveFile = put(name, mimeType, parentId, appProperties, content)

    override suspend fun updateFile(
        token: String,
        fileId: String,
        name: String?,
        mimeType: String,
        content: ByteArray,
    ): DriveFile {
        val e = entries.getValue(fileId)
        if (name != null) e.file = e.file.copy(name = name)
        e.content = content
        return e.file
    }

    override suspend fun download(token: String, fileId: String): ByteArray =
        entries.getValue(fileId).content

    override suspend fun delete(token: String, fileId: String) {
        entries.remove(fileId)
    }

    private fun put(
        name: String,
        mime: String,
        parentId: String,
        props: Map<String, String>,
        content: ByteArray,
    ): DriveFile {
        val f = DriveFile("id-${nextId++}", name, props)
        entries[f.id] = Entry(f, parentId, mime, content)
        return f
    }

    fun byName(name: String): Entry? = entries.values.firstOrNull { it.file.name == name }
    fun children(parentId: String, mime: String? = null): List<Entry> =
        entries.values.filter { it.parentId == parentId && (mime == null || it.mimeType == mime) }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DriveSyncTest {
    private lateinit var db: AppDb
    private lateinit var repo: NotesRepository
    private lateinit var api: FakeDriveApi
    private lateinit var subject: DriveSync
    private val extraDbs = mutableListOf<AppDb>()

    @Before
    fun setUp() {
        db = newDb()
        repo = NotesRepository(db)
        api = FakeDriveApi()
        subject = DriveSync(api, db, ExportImport(db, repo))
    }

    @After
    fun tearDown() {
        db.close()
        extraDbs.forEach(AppDb::close)
    }

    @Test
    fun `first sync creates section tree backup and md plus doc per active note`() = runTest {
        val id = db.noteDao().insert(Note(body = "buy milk", title = "Groceries"))
        repo.addTagToNote(id, "errands", "AI")
        db.noteDao().insert(Note(body = "gone", title = "Trashed", trashedAt = 1L))

        val result = subject.sync("tok", "My Notes")

        assertEquals(1, result.uploaded)
        assertEquals(0, result.deleted)
        val root = api.byName("My Notes")!!
        assertEquals(DriveApi.FOLDER_MIME, root.mimeType)
        // Notes/ and Archived/ under the root, each with a Markdown/ subfolder.
        val notesId = folderId(root.file.id, DriveSync.NOTES_FOLDER)
        val notesMdId = folderId(notesId, DriveSync.MARKDOWN_SUBFOLDER)
        val archivedId = folderId(root.file.id, DriveSync.ARCHIVED_FOLDER)
        folderId(archivedId, DriveSync.MARKDOWN_SUBFOLDER)
        val backup = api.byName(DriveSync.BACKUP_FILE_NAME)!!
        assertEquals(root.file.id, backup.parentId)
        assertTrue(backup.content.toString(Charsets.UTF_8).contains("buy milk"))

        val note = db.noteDao().snapshotAll().single { it.trashedAt == null }

        val md = api.children(notesMdId).single()
        assertEquals(note.syncId, md.file.appProperties[DriveSync.PROP_SYNC_ID])
        assertTrue(md.file.name.endsWith(".md"))
        assertEquals(DriveApi.MARKDOWN_MIME, md.mimeType)
        val text = md.content.toString(Charsets.UTF_8)
        assertTrue(text.startsWith("# Groceries"))
        assertTrue(text.contains("buy milk"))
        assertTrue(text.contains("#errands"))

        // Google Docs live directly in Notes/, next to the Markdown/ subfolder.
        val doc = api.children(notesId).single { it.mimeType != DriveApi.FOLDER_MIME }
        assertEquals(note.syncId, doc.file.appProperties[DriveSync.PROP_SYNC_ID])
        assertEquals(DriveApi.DOC_MIME, doc.mimeType)
        assertFalse(doc.file.name.contains("."))
        // Doc content is uploaded as the same markdown; Drive converts it.
        assertEquals(text, doc.content.toString(Charsets.UTF_8))
    }

    @Test
    fun `archived notes mirror into the Archived section`() = runTest {
        db.noteDao().insert(Note(body = "active", title = "Active"))
        db.noteDao().insert(Note(body = "old stuff", title = "Old", archivedAt = 1L))

        val result = subject.sync("tok", "My Notes")

        assertEquals(2, result.uploaded)
        val root = api.byName("My Notes")!!
        val archivedId = folderId(root.file.id, DriveSync.ARCHIVED_FOLDER)
        val archivedMdId = folderId(archivedId, DriveSync.MARKDOWN_SUBFOLDER)
        val doc = api.children(archivedId).single { it.mimeType != DriveApi.FOLDER_MIME }
        assertEquals(DriveApi.DOC_MIME, doc.mimeType)
        assertTrue(doc.file.name.startsWith("Old-"))
        val md = api.children(archivedMdId).single()
        assertTrue(md.file.name.startsWith("Old-"))
        assertTrue(md.content.toString(Charsets.UTF_8).contains("old stuff"))
    }

    @Test
    fun `archiving a note moves its mirrors from Notes to Archived`() = runTest {
        val id = db.noteDao().insert(Note(body = "text", title = "Moving"))
        subject.sync("tok", "My Notes")
        db.noteDao().archiveByIds(listOf(id), System.currentTimeMillis())

        val result = subject.sync("tok", "My Notes")

        assertEquals(1, result.uploaded)
        assertEquals(2, result.deleted) // .md + Doc removed from Notes/
        val root = api.byName("My Notes")!!
        val notesId = folderId(root.file.id, DriveSync.NOTES_FOLDER)
        val notesMdId = folderId(notesId, DriveSync.MARKDOWN_SUBFOLDER)
        assertTrue(api.children(notesId).none { it.mimeType != DriveApi.FOLDER_MIME })
        assertTrue(api.children(notesMdId).isEmpty())
        val archivedId = folderId(root.file.id, DriveSync.ARCHIVED_FOLDER)
        val archivedMdId = folderId(archivedId, DriveSync.MARKDOWN_SUBFOLDER)
        assertEquals(1, api.children(archivedId).count { it.mimeType != DriveApi.FOLDER_MIME })
        assertEquals(1, api.children(archivedMdId).size)
    }

    @Test
    fun `second sync updates existing files instead of duplicating`() = runTest {
        val id = db.noteDao().insert(Note(body = "v1", title = "Doc"))
        subject.sync("tok", "My Notes")
        db.noteDao().updateBody(id, "v2", "Doc", System.currentTimeMillis())

        subject.sync("tok", "My Notes")

        val root = api.byName("My Notes")!!
        val notesId = folderId(root.file.id, DriveSync.NOTES_FOLDER)
        val notesMdId = folderId(notesId, DriveSync.MARKDOWN_SUBFOLDER)
        assertEquals(1, api.children(notesMdId).size)
        assertTrue(
            api.children(notesMdId).single().content.toString(Charsets.UTF_8).contains("v2")
        )
        assertEquals(1, api.children(notesId).count { it.mimeType != DriveApi.FOLDER_MIME })
        // Exactly one backup file too.
        assertEquals(1, api.entries.values.count { it.file.name == DriveSync.BACKUP_FILE_NAME })
    }

    @Test
    fun `renamed note keeps one Drive file per mirror with the new name`() = runTest {
        val id = db.noteDao().insert(Note(body = "text", title = "Old title"))
        subject.sync("tok", "My Notes")
        db.noteDao().updateTitle(id, "New title", "USER", System.currentTimeMillis())

        subject.sync("tok", "My Notes")

        val root = api.byName("My Notes")!!
        val notesId = folderId(root.file.id, DriveSync.NOTES_FOLDER)
        val notesMdId = folderId(notesId, DriveSync.MARKDOWN_SUBFOLDER)
        val md = api.children(notesMdId).single()
        assertTrue(md.file.name.startsWith("New title-"))
        val doc = api.children(notesId).single { it.mimeType != DriveApi.FOLDER_MIME }
        assertTrue(doc.file.name.startsWith("New title-"))
    }

    @Test
    fun `legacy flat notes and docs subfolders are deleted on sync`() = runTest {
        db.noteDao().insert(Note(body = "content", title = "Note"))
        // Simulate the old layout left behind by a previous app version.
        val root = api.createFolder("tok", "My Notes", null)
        val legacyNotes = api.createFolder("tok", "notes", root.id)
        val legacyDocs = api.createFolder("tok", "docs", root.id)

        subject.sync("tok", "My Notes")

        assertFalse(api.entries.containsKey(legacyNotes.id))
        assertFalse(api.entries.containsKey(legacyDocs.id))
        // The new sectioned tree exists alongside.
        val notesId = folderId(root.id, DriveSync.NOTES_FOLDER)
        assertEquals(1, api.children(folderId(notesId, DriveSync.MARKDOWN_SUBFOLDER)).size)
    }

    @Test
    fun `trashed note's mirrors are deleted on next sync but stay in backup`() = runTest {
        val keep = db.noteDao().insert(Note(body = "keep", title = "Keep"))
        val gone = db.noteDao().insert(Note(body = "gone", title = "Gone"))
        subject.sync("tok", "My Notes")
        db.noteDao().trash(gone, System.currentTimeMillis())

        val result = subject.sync("tok", "My Notes")

        assertEquals(1, result.uploaded)
        assertEquals(2, result.deleted) // .md + Google Doc
        val root = api.byName("My Notes")!!
        val notesId = folderId(root.file.id, DriveSync.NOTES_FOLDER)
        val notesMdId = folderId(notesId, DriveSync.MARKDOWN_SUBFOLDER)
        val remaining = api.children(notesMdId).single()
        assertEquals(
            db.noteDao().get(keep)!!.syncId,
            remaining.file.appProperties[DriveSync.PROP_SYNC_ID],
        )
        assertEquals(1, api.children(notesId).count { it.mimeType != DriveApi.FOLDER_MIME })
        assertTrue(
            api.byName(DriveSync.BACKUP_FILE_NAME)!!.content.toString(Charsets.UTF_8).contains("gone")
        )
    }

    @Test
    fun `restore imports backup into a fresh database and repeat restore is a no-op`() = runTest {
        db.noteDao().insert(Note(body = "roaming note", title = "Roam"))
        subject.sync("tok", "My Notes")

        val freshDb = newDb().also(extraDbs::add)
        val freshRepo = NotesRepository(freshDb)
        val freshSync = DriveSync(api, freshDb, ExportImport(freshDb, freshRepo))

        assertEquals(1, freshSync.restore("tok", "My Notes"))
        assertEquals(0, freshSync.restore("tok", "My Notes"))
        assertEquals("roaming note", freshDb.noteDao().snapshotAll().single().body)
    }

    @Test
    fun `restore without folder or backup reports a clear error`() = runTest {
        try {
            subject.restore("tok", "Nope")
            fail("Expected DriveException")
        } catch (e: DriveException) {
            assertTrue(e.message!!.contains("Nope"))
        }

        // Folder exists but has no backup file.
        api.createFolder("tok", "Empty", null)
        try {
            subject.restore("tok", "Empty")
            fail("Expected DriveException")
        } catch (e: DriveException) {
            assertTrue(e.message!!.contains("No backup"))
        }
    }

    @Test
    fun `blank folder name falls back to default`() = runTest {
        db.noteDao().insert(Note(body = "x", title = "X"))
        subject.sync("tok", "   ")
        assertNotNull(api.byName(DriveSync.DEFAULT_FOLDER_NAME))
    }

    @Test
    fun `file names are sanitized and unique per note`() {
        val n = Note(syncId = "abcdef1234567890", title = """Bad/name: <with*weird> "chars"?#[]""")
        assertEquals("Bad name with weird chars-abcdef12.md", DriveSync.markdownFileName(n))
        assertEquals("Bad name with weird chars-abcdef12", DriveSync.docFileName(n))
        assertEquals("note-abcdef12.md", DriveSync.markdownFileName(Note(syncId = "abcdef1234567890", title = "  ")))
        // Long titles are capped.
        val long = DriveSync.markdownFileName(Note(syncId = "abcdef1234567890", title = "x".repeat(200)))
        assertTrue(long.length <= 60 + 1 + 8 + 3)
    }

    @Test
    fun `renderMarkdown includes heading schedule line and tags`() {
        val note = Note(
            title = "Meeting",
            body = "agenda",
            eventAtUtc = 1_767_252_600_000L, // 2026-01-01 07:30 UTC
            eventZone = "Asia/Kolkata",      // = 13:00 IST
        )
        val text = DriveSync.renderMarkdown(note, listOf("work"))
        assertTrue(text.startsWith("# Meeting\n"))
        assertTrue(text.contains("*Scheduled:"))
        assertTrue(text.contains("1:00 PM") || text.contains("1:00\u202FPM"))
        assertTrue(text.endsWith("#work\n"))
    }

    @Test
    fun `renderMarkdown converts checklist glyphs to task list syntax`() {
        val note = Note(
            title = "Todo",
            body = "☐ buy milk\n☑ call mom\nplain line",
        )
        val text = DriveSync.renderMarkdown(note, emptyList())
        assertTrue(text.contains("- [ ] buy milk"))
        assertTrue(text.contains("- [x] call mom"))
        assertTrue(text.contains("plain line"))
        assertFalse(text.contains("☐"))
        assertFalse(text.contains("☑"))
    }

    /** Resolves a child folder's id by exact name under [parentId]. */
    private fun folderId(parentId: String, name: String): String =
        api.children(parentId, DriveApi.FOLDER_MIME).first { it.file.name == name }.file.id

    private fun newDb(): AppDb {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Room.inMemoryDatabaseBuilder(context, AppDb::class.java)
            .allowMainThreadQueries()
            .build()
    }
}
