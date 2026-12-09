package app.scratchnotes.ui.archive

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.scratchnotes.ScratchApp
import app.scratchnotes.data.Note
import app.scratchnotes.ui.common.NoteCard
import app.scratchnotes.ui.theme.Accent
import app.scratchnotes.ui.theme.Faint
import app.scratchnotes.ui.theme.Paper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class ArchivedViewModel(app: ScratchApp) : ViewModel() {
    private val repo = app.repo

    val notes: StateFlow<List<Note>> = repo.observeArchived()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val noteTags: StateFlow<Map<Long, List<String>>> = repo.observeNoteTagNames()
        .map { rows -> rows.groupBy({ it.noteId }, { it.name }) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    /** Notes selected via long-press; non-empty means selection mode. */
    val selectedIds = MutableStateFlow<Set<Long>>(emptySet())

    fun toggleSelected(id: Long) {
        selectedIds.value = selectedIds.value.let { if (id in it) it - id else it + id }
    }

    fun clearSelection() {
        selectedIds.value = emptySet()
    }

    fun selectAll() {
        selectedIds.value = notes.value.map { it.id }.toSet()
    }

    fun unarchiveSelected() = viewModelScope.launch {
        val ids = selectedIds.value
        selectedIds.value = emptySet()
        repo.unarchiveMany(ids)
    }

    fun trashSelected() = viewModelScope.launch {
        val ids = selectedIds.value
        selectedIds.value = emptySet()
        repo.trashMany(ids)
    }
}

@Composable
fun ArchivedScreen(
    onBack: () -> Unit,
    onOpenNote: (Long) -> Unit,
) {
    val context = LocalContext.current
    val vm: ArchivedViewModel = viewModel(factory = remember {
        viewModelFactory { initializer { ArchivedViewModel(ScratchApp.from(context)) } }
    })
    val notes by vm.notes.collectAsStateWithLifecycle()
    val noteTags by vm.noteTags.collectAsStateWithLifecycle()
    val selectedIds by vm.selectedIds.collectAsStateWithLifecycle()
    val selecting = selectedIds.isNotEmpty()

    // Back gesture exits selection mode before leaving the screen.
    BackHandler(enabled = selecting) { vm.clearSelection() }

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (selecting) {
                // Selection header: count on the left, bulk actions on the right.
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { vm.clearSelection() }) {
                        Icon(Icons.Outlined.Close, "Cancel selection", tint = Faint)
                    }
                    Text(
                        "${selectedIds.size} selected",
                        style = MaterialTheme.typography.titleLarge,
                        color = Paper,
                    )
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = { vm.selectAll() }) {
                        Icon(Icons.Outlined.SelectAll, "Select all", tint = Faint)
                    }
                    IconButton(onClick = { vm.unarchiveSelected() }) {
                        Icon(Icons.Outlined.Unarchive, "Unarchive selected", tint = Paper)
                    }
                    IconButton(onClick = { vm.trashSelected() }) {
                        Icon(Icons.Outlined.Delete, "Move selected to trash", tint = Accent)
                    }
                }
            } else {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back", tint = Faint)
                    }
                    Text("Archived", style = MaterialTheme.typography.titleLarge, color = Paper)
                }
            }

            if (notes.isEmpty()) {
                Text(
                    "No archived notes",
                    Modifier.padding(24.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Faint,
                )
            }

            LazyColumn(
                Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 32.dp),
            ) {
                items(notes, key = { it.id }) { note ->
                    NoteCard(
                        note = note,
                        tags = noteTags[note.id].orEmpty(),
                        onClick = {
                            if (selecting) vm.toggleSelected(note.id) else onOpenNote(note.id)
                        },
                        onLongClick = { vm.toggleSelected(note.id) },
                        selected = note.id in selectedIds,
                    )
                }
            }
        }
    }
}
