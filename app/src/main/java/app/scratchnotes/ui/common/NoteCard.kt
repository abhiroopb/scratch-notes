// FlowRowOverflow is deprecated but its replacement (ContextualFlowRow) is also
// deprecated upstream; keep the working overflow until Compose ships a stable API.
@file:Suppress("DEPRECATION")

package app.scratchnotes.ui.common

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowOverflow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.scratchnotes.data.Note
import app.scratchnotes.dates.DateDetector
import app.scratchnotes.ui.theme.Accent
import app.scratchnotes.ui.theme.Card
import app.scratchnotes.ui.theme.ChipBg
import app.scratchnotes.ui.theme.Faint
import app.scratchnotes.ui.theme.OnAccent
import app.scratchnotes.ui.theme.Paper

/**
 * Shared note card: title, snippet, accent schedule pill, and a footer with
 * the relative last-updated time on the left and tag chips on the right.
 * Long-press (when [onLongClick] is set) enters selection mode; a [selected]
 * card is outlined and tinted.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun NoteCard(
    note: Note,
    tags: List<String>,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    selected: Boolean = false,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(if (selected) ChipBg else Card, MaterialTheme.shapes.medium)
            .then(
                if (selected) Modifier.border(1.dp, Paper, MaterialTheme.shapes.medium)
                else Modifier
            )
            .then(
                if (onLongClick != null) {
                    Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)
                } else {
                    Modifier.clickable(onClick = onClick)
                }
            )
            .padding(horizontal = 18.dp, vertical = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                note.title.ifBlank { "Untitled" },
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium,
                color = Paper,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (note.archivedAt != null) {
                Text(
                    "Archived",
                    Modifier
                        .padding(start = 8.dp)
                        .background(ChipBg, RoundedCornerShape(50))
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = Faint,
                )
            }
            if (note.pinned) {
                Icon(Icons.Filled.PushPin, "Pinned", Modifier.size(14.dp), tint = Faint)
            }
        }

        val snippet = note.body.lineSequence()
            .map { it.trim() }.filter { it.isNotEmpty() }
            .drop(if (note.body.lineSequence().firstOrNull()?.trim() == note.title) 1 else 0)
            .joinToString(" · ").take(120)
        if (snippet.isNotEmpty()) {
            Text(
                snippet,
                Modifier.padding(top = 6.dp),
                style = MaterialTheme.typography.bodySmall,
                color = Faint,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (note.eventAtUtc != null) {
            SchedulePill(
                DateDetector.format(note.eventAtUtc, note.eventAllDay),
                Modifier.padding(top = 10.dp),
            )
        }

        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(relativeTime(note.updatedAt), style = MaterialTheme.typography.bodySmall, color = Faint)
            Spacer(Modifier.size(12.dp))
            // One line of chips, right-aligned; anything that doesn't fit is dropped.
            FlowRow(
                Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                maxLines = 1,
                overflow = FlowRowOverflow.Clip,
            ) {
                tags.forEach { name ->
                    Text(
                        "#$name",
                        Modifier
                            .background(ChipBg, RoundedCornerShape(50))
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = Faint,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
fun SchedulePill(label: String, modifier: Modifier = Modifier) {
    Row(
        modifier
            .background(Accent, RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(Icons.Outlined.Notifications, null, Modifier.size(12.dp), tint = OnAccent)
        Text(label, style = MaterialTheme.typography.bodySmall, color = OnAccent)
    }
}

/** "just now", "41m ago", "3h ago", "2d ago", then a short date. Future timestamps (clock skew) read "just now". */
fun relativeTime(millis: Long, now: Long = System.currentTimeMillis()): String {
    val min = (now - millis).coerceAtLeast(0) / 60_000
    return when {
        min < 1 -> "just now"
        min < 60 -> "${min}m ago"
        min < 24 * 60 -> "${min / 60}h ago"
        min < 7 * 24 * 60 -> "${min / (24 * 60)}d ago"
        else -> {
            val zone = java.time.ZoneId.systemDefault()
            val d = java.time.Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
            val nowDate = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            val month = d.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.getDefault())
            if (d.year == nowDate.year) "$month ${d.dayOfMonth}"
            else "$month ${d.dayOfMonth}, ${d.year}"
        }
    }
}
