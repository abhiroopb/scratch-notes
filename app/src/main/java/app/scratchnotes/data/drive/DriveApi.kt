package app.scratchnotes.data.drive

/** A file or folder in Google Drive as seen by this app. */
data class DriveFile(
    val id: String,
    val name: String,
    val appProperties: Map<String, String> = emptyMap(),
)

class DriveException(message: String, val code: Int? = null) : Exception(message)

/**
 * The minimal slice of the Drive v3 REST API that sync needs.
 * Interface so [DriveSync] is testable with a fake.
 */
interface DriveApi {
    /** Lists non-trashed children of [parentId] (or Drive root when null) matching [mimeType]/[name] filters. */
    suspend fun list(
        token: String,
        parentId: String?,
        mimeType: String? = null,
        name: String? = null,
    ): List<DriveFile>

    suspend fun createFolder(token: String, name: String, parentId: String?): DriveFile

    /**
     * Creates a file with content. When [contentMimeType] differs from
     * [mimeType], Drive converts the uploaded bytes into the target type —
     * e.g. `text/markdown` content with a [DOC_MIME] target becomes a
     * Google Doc with formatting preserved.
     */
    suspend fun createFile(
        token: String,
        name: String,
        mimeType: String,
        content: ByteArray,
        parentId: String,
        appProperties: Map<String, String> = emptyMap(),
        contentMimeType: String = mimeType,
    ): DriveFile

    /** Updates content (and optionally name) of an existing file. */
    suspend fun updateFile(
        token: String,
        fileId: String,
        name: String?,
        mimeType: String,
        content: ByteArray,
    ): DriveFile

    suspend fun download(token: String, fileId: String): ByteArray

    suspend fun delete(token: String, fileId: String)

    companion object {
        const val FOLDER_MIME = "application/vnd.google-apps.folder"
        const val DOC_MIME = "application/vnd.google-apps.document"
        const val MARKDOWN_MIME = "text/markdown"
    }
}
