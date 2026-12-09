package app.scratchnotes.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "notes",
    indices = [
        Index(value = ["trashedAt", "pinned", "updatedAt"]),
        Index(value = ["eventAtUtc"]),
        Index(value = ["syncId"], unique = true),
    ],
)
data class Note(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** Stable device-independent id used to match notes across Drive sync. */
    @androidx.room.ColumnInfo(defaultValue = "")
    val syncId: String = java.util.UUID.randomUUID().toString(),
    val body: String = "",
    val title: String = "",
    /** AI | USER | FALLBACK */
    val titleSource: String = "FALLBACK",
    val pinned: Boolean = false,
    val trashedAt: Long? = null,
    /** Archived notes are hidden from Home/search/upcoming but kept forever. */
    val archivedAt: Long? = null,
    /** Confirmed schedule. For all-day notes this is local midnight in eventZone. */
    val eventAtUtc: Long? = null,
    val eventZone: String? = null,
    val eventAllDay: Boolean = false,
    /** Millis of a dismissed date suggestion, so we don't re-offer the same instant. */
    val dismissedEventAtUtc: Long? = null,
    /** IDLE | RUNNING | FAILED | DONE */
    val enrichStatus: String = "IDLE",
    val enrichError: String? = null,
    val revision: Long = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

/** Singleton scratch draft; survives until explicitly saved or cleared. */
@Entity(tableName = "draft")
data class Draft(
    @PrimaryKey val id: Int = 0,
    val body: String = "",
    val pinned: Boolean = false,
    /** Manually chosen schedule; overrides text detection and survives restarts. */
    val manualEventAtUtc: Long? = null,
    val manualEventAllDay: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "tags", indices = [Index(value = ["name"], unique = true)])
data class Tag(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** Normalized: NFC, trimmed, lowercase, no leading '#'. */
    val name: String,
    val createdAt: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "note_tags",
    primaryKeys = ["noteId", "tagId"],
    foreignKeys = [
        ForeignKey(entity = Note::class, parentColumns = ["id"], childColumns = ["noteId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = Tag::class, parentColumns = ["id"], childColumns = ["tagId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("tagId")]
)
data class NoteTag(
    val noteId: Long,
    val tagId: Long,
    /** AI | USER */
    val source: String = "AI",
)

/** Tags the user removed from a note; AI must never re-apply them. */
@Entity(tableName = "tag_suppressions", primaryKeys = ["noteId", "tagName"])
data class TagSuppression(
    val noteId: Long,
    val tagName: String,
)

data class TagWithCount(
    val id: Long,
    val name: String,
    val count: Int,
)

/** Projection for building a noteId → tag-names map for list screens. */
data class NoteTagName(
    val noteId: Long,
    val name: String,
)
