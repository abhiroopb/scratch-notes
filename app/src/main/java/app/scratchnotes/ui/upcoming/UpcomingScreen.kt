package app.scratchnotes.ui.upcoming

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.scratchnotes.ScratchApp
import app.scratchnotes.data.Note
import app.scratchnotes.data.NotesRepository
import app.scratchnotes.ui.common.NoteCard
import app.scratchnotes.ui.theme.Faint
import app.scratchnotes.ui.theme.Paper
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

class UpcomingViewModel(app: ScratchApp) : ViewModel() {
    private val repo = app.repo

    /** Scheduled notes whose day hasn't passed (today's stay all day), soonest first. */
    val notes: StateFlow<List<Note>> = repo.observeActive().map { list ->
        val now = System.currentTimeMillis()
        list.filter {
            it.eventAtUtc != null &&
                !NotesRepository.eventExpired(it.eventAtUtc, it.eventAllDay, it.eventZone, now)
        }.sortedBy { it.eventAtUtc }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val noteTags: StateFlow<Map<Long, List<String>>> = repo.observeNoteTagNames()
        .map { rows -> rows.groupBy({ it.noteId }, { it.name }) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())
}

@Composable
fun UpcomingScreen(
    onBack: () -> Unit,
    onOpenNote: (Long) -> Unit,
) {
    val context = LocalContext.current
    val vm: UpcomingViewModel = viewModel(factory = remember {
        viewModelFactory { initializer { UpcomingViewModel(ScratchApp.from(context)) } }
    })
    val notes by vm.notes.collectAsStateWithLifecycle()
    val noteTags by vm.noteTags.collectAsStateWithLifecycle()

    // Group by day, preserving soonest-first order.
    val groups = remember(notes) {
        notes.groupBy { dayLabel(it.eventAtUtc!!) }
    }

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back", tint = Faint)
                }
                Text("Upcoming", style = MaterialTheme.typography.titleLarge, color = Paper)
            }

            if (notes.isEmpty()) {
                Text(
                    "Nothing scheduled",
                    Modifier.padding(24.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Faint,
                )
            }

            LazyColumn(
                Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
            ) {
                groups.forEach { (label, group) ->
                    item(key = "h-$label") {
                        Text(
                            label,
                            Modifier.padding(start = 4.dp, top = 10.dp, bottom = 2.dp),
                            style = MaterialTheme.typography.labelMedium,
                            color = Faint,
                        )
                    }
                    items(group, key = { it.id }) { note ->
                        NoteCard(
                            note = note,
                            tags = noteTags[note.id].orEmpty(),
                            onClick = { onOpenNote(note.id) },
                        )
                    }
                }
            }
        }
    }
}

private fun dayLabel(millis: Long): String {
    val d = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDate()
    val today = LocalDate.now()
    return when (d) {
        today -> "Today"
        today.plusDays(1) -> "Tomorrow"
        else -> {
            val dow = d.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault())
            val month = d.month.getDisplayName(TextStyle.SHORT, Locale.getDefault())
            if (d.year == today.year) "$dow, $month ${d.dayOfMonth}"
            else "$dow, $month ${d.dayOfMonth} ${d.year}"
        }
    }
}
