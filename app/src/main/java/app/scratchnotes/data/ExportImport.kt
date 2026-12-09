package app.scratchnotes.data

import androidx.room.withTransaction
import org.json.JSONArray
import org.json.JSONObject

/**
 * Versioned JSON export/import. Import merges: notes are appended with new local ids,
 * tags matched by name. Notes carry a stable [Note.syncId]; importing a backup that
 * contains notes already present on this device skips them, so repeated restores
 * (e.g. from Drive) are idempotent. The API key is never exported.
 */
class ExportImport(private val db: AppDb, private val repo: NotesRepository) {

    suspend fun exportJson(): String {
        // Export everything including trash so restore is lossless.
        return db.withTransaction {
            val notes = db.noteDao().snapshotAll()
            val draft = db.draftDao().get()

            val root = JSONObject()
            root.put("schemaVersion", 4)
            root.put("exportedAt", System.currentTimeMillis())
            draft?.let {
                root.put(
                    "draft",
                    JSONObject()
                        .put("body", it.body)
                        .put("pinned", it.pinned)
                        .put("manualEventAtUtc", it.manualEventAtUtc ?: JSONObject.NULL)
                        .put("manualEventAllDay", it.manualEventAllDay)
                )
            }
            val notesArr = JSONArray()
            for (n in notes) {
                val tags = db.tagDao().tagsForNote(n.id)
                val links = db.tagDao().linksForNote(n.id).associateBy { it.tagId }
                val tagArr = JSONArray()
                for (t in tags) {
                    tagArr.put(JSONObject().put("name", t.name).put("source", links[t.id]?.source ?: "USER"))
                }
                val suppressed = JSONArray().apply {
                    db.tagDao().suppressionsFor(n.id).forEach { put(it) }
                }
                notesArr.put(
                    JSONObject()
                        .put("syncId", n.syncId)
                        .put("body", n.body)
                        .put("title", n.title)
                        .put("titleSource", n.titleSource)
                        .put("pinned", n.pinned)
                        .put("trashedAt", n.trashedAt ?: JSONObject.NULL)
                        .put("archivedAt", n.archivedAt ?: JSONObject.NULL)
                        .put("eventAtUtc", n.eventAtUtc ?: JSONObject.NULL)
                        .put("eventZone", n.eventZone ?: JSONObject.NULL)
                        .put("eventAllDay", n.eventAllDay)
                        .put("dismissedEventAtUtc", n.dismissedEventAtUtc ?: JSONObject.NULL)
                        .put("createdAt", n.createdAt)
                        .put("updatedAt", n.updatedAt)
                        .put("tags", tagArr)
                        .put("suppressedTags", suppressed)
                )
            }
            root.put("notes", notesArr)
            root.toString(2)
        }
    }

    /**
     * Returns number of notes imported. Notes whose syncId already exists locally are
     * skipped. Throws on malformed input (nothing imported).
     */
    suspend fun importJson(json: String): Int {
        val root = JSONObject(json)
        val version = root.optInt("schemaVersion", -1)
        if (version !in 1..4) throw IllegalArgumentException("Unsupported backup version: $version")
        val notesArr = root.optJSONArray("notes") ?: JSONArray()

        var count = 0
        db.withTransaction {
            val existingSyncIds = db.noteDao().allSyncIds().toMutableSet()
            for (i in 0 until notesArr.length()) {
                val o = notesArr.getJSONObject(i)
                val body = o.optString("body")
                if (body.isBlank()) continue
                val syncId = o.optString("syncId").ifBlank { java.util.UUID.randomUUID().toString() }
                if (!existingSyncIds.add(syncId)) continue // already on this device
                val id = db.noteDao().insert(
                    Note(
                        syncId = syncId,
                        body = body,
                        title = o.optString("title").ifBlank { NotesRepository.fallbackTitle(body) },
                        titleSource = o.optString("titleSource", "FALLBACK"),
                        pinned = o.optBoolean("pinned", false),
                        trashedAt = if (o.isNull("trashedAt")) null else o.optLong("trashedAt"),
                        archivedAt = if (o.isNull("archivedAt")) null else o.optLong("archivedAt"),
                        eventAtUtc = if (o.isNull("eventAtUtc")) null else o.optLong("eventAtUtc"),
                        eventZone = if (o.isNull("eventZone")) null else o.optString("eventZone"),
                        eventAllDay = o.optBoolean("eventAllDay", false),
                        dismissedEventAtUtc = if (o.isNull("dismissedEventAtUtc")) null else o.optLong("dismissedEventAtUtc"),
                        createdAt = o.optLong("createdAt", System.currentTimeMillis()),
                        updatedAt = o.optLong("updatedAt", System.currentTimeMillis()),
                    )
                )
                val tags = o.optJSONArray("tags") ?: JSONArray()
                for (j in 0 until tags.length()) {
                    val t = tags.getJSONObject(j)
                    repo.addTagToNote(id, t.optString("name"), t.optString("source", "USER"))
                }
                val suppressed = o.optJSONArray("suppressedTags") ?: JSONArray()
                for (j in 0 until suppressed.length()) {
                    db.tagDao().suppress(TagSuppression(id, suppressed.getString(j)))
                }
                count++
            }
            // Import draft only if the current draft is empty.
            root.optJSONObject("draft")?.let { d ->
                repo.importDraftIfEmpty(
                    body = d.optString("body"),
                    pinned = d.optBoolean("pinned"),
                    manualEventAtUtc = if (d.isNull("manualEventAtUtc")) null else d.optLong("manualEventAtUtc"),
                    manualEventAllDay = d.optBoolean("manualEventAllDay", false),
                )
            }
        }
        return count
    }
}
