package app.scratchnotes.data.drive

import app.scratchnotes.data.AppDb
import app.scratchnotes.data.ExportImport
import app.scratchnotes.data.Note
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Uploads notes to a user-chosen Google Drive folder and restores them on
 * another device.
 *
 * Layout inside the chosen folder:
 * - `scratch-notes-backup.json` — full lossless export (see [ExportImport])
 * - `Notes/<title>-<syncId8>` — active notes as Google Docs, converted from
 *   Markdown by Drive so formatting (headings, checklists) is preserved
 * - `Notes/Markdown/<title>-<syncId8>.md` — the same notes as Markdown files
 * - `Archived/…` + `Archived/Markdown/…` — same pair for archived notes
 *
 * Sync is one-way (device → Drive) for the note mirrors; the JSON backup is
 * the restore path. Mirror files for trashed/deleted notes are removed from
 * Drive on the next sync, and archiving/unarchiving a note moves its mirrors
 * between the two sections. Each mirror carries the note's syncId in
 * appProperties so renames don't create duplicates. Legacy flat `notes/` and
 * `docs/` subfolders from older versions are deleted on sync; their content
 * is regenerated under the new layout.
 */
class DriveSync(
    private val api: DriveApi,
    private val db: AppDb,
    private val exportImport: ExportImport,
) {
    data class SyncResult(val uploaded: Int, val deleted: Int)

    private data class Folders(
        val rootId: String,
        val notesDocsId: String,
        val notesMdId: String,
        val archivedDocsId: String,
        val archivedMdId: String,
    )

    /**
     * Finds the sync folder by name, creating the section tree when missing.
     * Also deletes legacy flat `notes`/`docs` subfolders from older versions.
     */
    private suspend fun ensureFolders(token: String, folderName: String): Folders {
        val name = folderName.trim().ifBlank { DEFAULT_FOLDER_NAME }
        val root = api.list(token, parentId = null, mimeType = DriveApi.FOLDER_MIME, name = name)
            .firstOrNull { it.name == name } ?: api.createFolder(token, name, parentId = null)

        for (f in api.list(token, root.id, mimeType = DriveApi.FOLDER_MIME)) {
            if (f.name in LEGACY_SUBFOLDERS) api.delete(token, f.id)
        }

        suspend fun child(parentId: String, childName: String): DriveFile =
            api.list(token, parentId, mimeType = DriveApi.FOLDER_MIME, name = childName)
                .firstOrNull { it.name == childName } ?: api.createFolder(token, childName, parentId)

        val notes = child(root.id, NOTES_FOLDER)
        val archived = child(root.id, ARCHIVED_FOLDER)
        return Folders(
            rootId = root.id,
            notesDocsId = notes.id,
            notesMdId = child(notes.id, MARKDOWN_SUBFOLDER).id,
            archivedDocsId = archived.id,
            archivedMdId = child(archived.id, MARKDOWN_SUBFOLDER).id,
        )
    }

    suspend fun sync(token: String, folderName: String): SyncResult {
        val folders = ensureFolders(token, folderName)

        // 1. Full JSON backup (create or overwrite in place).
        val json = exportImport.exportJson().toByteArray(Charsets.UTF_8)
        val existingBackup = api.list(token, folders.rootId, name = BACKUP_FILE_NAME).firstOrNull()
        if (existingBackup != null) {
            api.updateFile(token, existingBackup.id, name = null, mimeType = "application/json", content = json)
        } else {
            api.createFile(token, BACKUP_FILE_NAME, "application/json", json, folders.rootId)
        }

        // 2. Markdown + Google Doc mirrors, keyed by syncId, split by section.
        val all = db.noteDao().snapshotAll().filter { it.trashedAt == null }
        val sections = listOf(
            Triple(all.filter { it.archivedAt == null }, folders.notesDocsId, folders.notesMdId),
            Triple(all.filter { it.archivedAt != null }, folders.archivedDocsId, folders.archivedMdId),
        )

        var uploaded = 0
        var deleted = 0
        for ((notes, docsFolderId, mdFolderId) in sections) {
            val remoteDocs = remoteBySyncId(token, docsFolderId)
            val remoteMd = remoteBySyncId(token, mdFolderId)

            for (n in notes) {
                val tags = db.tagDao().tagsForNote(n.id).map { it.name }.sorted()
                val content = renderMarkdown(n, tags).toByteArray(Charsets.UTF_8)

                val mdName = markdownFileName(n)
                val existingMd = remoteMd[n.syncId]
                if (existingMd != null) {
                    api.updateFile(
                        token, existingMd.id,
                        name = if (existingMd.name == mdName) null else mdName,
                        mimeType = DriveApi.MARKDOWN_MIME, content = content,
                    )
                } else {
                    api.createFile(
                        token, mdName, DriveApi.MARKDOWN_MIME, content, mdFolderId,
                        appProperties = mapOf(PROP_SYNC_ID to n.syncId),
                    )
                }

                val docName = docFileName(n)
                val existingDoc = remoteDocs[n.syncId]
                if (existingDoc != null) {
                    // Uploading markdown content into a Google Doc re-converts it.
                    api.updateFile(
                        token, existingDoc.id,
                        name = if (existingDoc.name == docName) null else docName,
                        mimeType = DriveApi.MARKDOWN_MIME, content = content,
                    )
                } else {
                    api.createFile(
                        token, docName, DriveApi.DOC_MIME, content, docsFolderId,
                        appProperties = mapOf(PROP_SYNC_ID to n.syncId),
                        contentMimeType = DriveApi.MARKDOWN_MIME,
                    )
                }
                uploaded++
            }

            // Remove mirrors that don't belong in this section anymore: trashed,
            // deleted, or moved to the other section (archived/unarchived).
            val sectionSyncIds = notes.map { it.syncId }.toSet()
            for (remote in listOf(remoteMd, remoteDocs)) {
                for ((syncId, file) in remote) {
                    if (syncId !in sectionSyncIds) {
                        api.delete(token, file.id)
                        deleted++
                    }
                }
            }
        }
        return SyncResult(uploaded, deleted)
    }

    private suspend fun remoteBySyncId(token: String, folderId: String): Map<String, DriveFile> =
        api.list(token, folderId)
            .filter { it.appProperties.containsKey(PROP_SYNC_ID) }
            .associateBy { it.appProperties.getValue(PROP_SYNC_ID) }

    /** Downloads the JSON backup from the folder and merges it. Returns notes imported. */
    suspend fun restore(token: String, folderName: String): Int {
        val name = folderName.trim().ifBlank { DEFAULT_FOLDER_NAME }
        val folder = api.list(token, parentId = null, mimeType = DriveApi.FOLDER_MIME, name = name)
            .firstOrNull() ?: throw DriveException("Folder \"$name\" not found in Drive")
        val backup = api.list(token, folder.id, name = BACKUP_FILE_NAME).firstOrNull()
            ?: throw DriveException("No backup found in \"$name\"")
        val json = api.download(token, backup.id).toString(Charsets.UTF_8)
        return exportImport.importJson(json)
    }

    companion object {
        const val DEFAULT_FOLDER_NAME = "Scratch Notes"
        const val BACKUP_FILE_NAME = "scratch-notes-backup.json"
        const val NOTES_FOLDER = "Notes"
        const val ARCHIVED_FOLDER = "Archived"
        const val MARKDOWN_SUBFOLDER = "Markdown"
        /** Flat subfolders from the pre-sectioned layout; removed on sync. */
        val LEGACY_SUBFOLDERS = setOf("notes", "docs")
        const val PROP_SYNC_ID = "scratchSyncId"

        /** `<sanitized title>-<syncId prefix>`, stable across renames via appProperties. */
        fun baseFileName(note: Note): String {
            val safe = note.title
                .replace(Regex("""[\\/:*?"<>|#\[\]]"""), " ")
                .replace(Regex("""\s+"""), " ")
                .trim()
                .take(60)
                .ifBlank { "note" }
            return "$safe-${note.syncId.take(8)}"
        }

        fun markdownFileName(note: Note): String = "${baseFileName(note)}.md"

        /** Google Docs have no file extension. */
        fun docFileName(note: Note): String = baseFileName(note)

        /**
         * Renders a note as Markdown: title heading, optional schedule line,
         * body with checklist glyphs converted to task-list syntax, and tags
         * as a trailing hashtag line.
         */
        fun renderMarkdown(note: Note, tags: List<String>): String = buildString {
            appendLine("# ${note.title.ifBlank { "Untitled" }}")
            note.eventAtUtc?.let { at ->
                val zone = runCatching { ZoneId.of(note.eventZone ?: "UTC") }
                    .getOrDefault(ZoneId.of("UTC"))
                val when_ = Instant.ofEpochMilli(at).atZone(zone)
                val fmt = if (note.eventAllDay) DateTimeFormatter.ofPattern("EEE, MMM d yyyy")
                else DateTimeFormatter.ofPattern("EEE, MMM d yyyy h:mm a")
                appendLine()
                appendLine("*Scheduled: ${fmt.format(when_)}*")
            }
            appendLine()
            appendLine(bodyToMarkdown(note.body.trimEnd()))
            if (tags.isNotEmpty()) {
                appendLine()
                appendLine(tags.joinToString(" ") { "#$it" })
            }
        }

        /** Converts the editor's checklist glyphs to Markdown task-list items. */
        fun bodyToMarkdown(body: String): String = body.lines().joinToString("\n") { line ->
            when {
                line.startsWith("☐ ") -> "- [ ] " + line.substring(2)
                line.startsWith("☑ ") -> "- [x] " + line.substring(2)
                else -> line
            }
        }
    }
}
