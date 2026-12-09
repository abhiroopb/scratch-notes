package app.scratchnotes.ui.notes

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.scratchnotes.ScratchApp
import app.scratchnotes.dates.DateDetector
import app.scratchnotes.ui.common.ChecklistText
import app.scratchnotes.ui.common.ScheduleDialog
import app.scratchnotes.ui.common.observeChecklistTaps
import app.scratchnotes.ui.theme.Card
import app.scratchnotes.ui.theme.ChipBg
import app.scratchnotes.ui.theme.Faint
import app.scratchnotes.ui.theme.Paper

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NoteDetailScreen(
    noteId: Long,
    onBack: () -> Unit,
    onOpenTag: (Long, String) -> Unit,
) {
    val context = LocalContext.current
    val vm: NoteDetailViewModel = viewModel(key = "note-$noteId", factory = remember {
        viewModelFactory { initializer { NoteDetailViewModel(ScratchApp.from(context), noteId) } }
    })
    val note by vm.note.collectAsStateWithLifecycle()
    val tags by vm.tags.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var editingTitle by remember { mutableStateOf(false) }
    var titleDraft by remember { mutableStateOf("") }
    var addingTag by remember { mutableStateOf(false) }
    var tagDraft by remember { mutableStateOf("") }
    var showSchedulePicker by remember { mutableStateOf(false) }
    val tapTracker = remember { ChecklistText.TapTracker() }

    LaunchedEffect(note?.enrichError) {
        note?.enrichError?.let { snackbar.showSnackbar(it) }
    }

    val n = note
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (n == null) return@Scaffold
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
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
                Spacer(Modifier.weight(1f))
                if (n.enrichStatus == "RUNNING") {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Faint)
                    Spacer(Modifier.size(8.dp))
                }
                IconButton(onClick = { vm.togglePin() }) {
                    Icon(
                        if (n.pinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                        "Pin",
                        tint = if (n.pinned) Paper else Faint,
                    )
                }
                IconButton(onClick = {
                    vm.trash()
                    onBack()
                }) {
                    Icon(Icons.Outlined.DeleteOutline, "Move to trash", tint = Faint)
                }
            }

            // Title — tap to edit (edits become user-owned; AI won't overwrite).
            Text(
                n.title.ifBlank { "Untitled" },
                Modifier
                    .fillMaxWidth()
                    .clickable {
                        titleDraft = n.title
                        editingTitle = true
                    }
                    .padding(horizontal = 20.dp, vertical = 4.dp),
                style = MaterialTheme.typography.titleLarge,
                color = Paper,
            )

            // Body editor with autosave.
            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
            ) {
                BasicTextField(
                    value = vm.body,
                    onValueChange = { vm.onBodyChange(it, fromTap = tapTracker.tappedRecently()) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp)
                        .observeChecklistTaps(tapTracker),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = Paper),
                    cursorBrush = SolidColor(Paper),
                    visualTransformation = ChecklistText.strike,
                )
            }

            // Scheduled date row.
            if (n.eventAtUtc != null) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Scheduled: ${DateDetector.format(n.eventAtUtc, n.eventAllDay)}",
                        Modifier
                            .weight(1f)
                            .clickable { showSchedulePicker = true },
                        style = MaterialTheme.typography.bodySmall,
                        color = Paper,
                    )
                    TextButton(onClick = { vm.clearEvent() }) {
                        Text("Remove", style = MaterialTheme.typography.bodySmall, color = Faint)
                    }
                }
            } else {
                vm.suggestedDate(n)?.let { det ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Schedule for ${det.display}?",
                            style = MaterialTheme.typography.bodySmall,
                            color = Faint,
                        )
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { vm.acceptSuggestedDate(det) }) {
                            Text("Schedule", style = MaterialTheme.typography.bodySmall, color = Paper)
                        }
                        TextButton(onClick = { vm.dismissSuggestedDate(det) }) {
                            Text("Dismiss", style = MaterialTheme.typography.bodySmall, color = Faint)
                        }
                    }
                }
            }

            // Tag chips along the bottom.
            FlowRow(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                tags.forEach { tag ->
                    Row(
                        Modifier
                            .background(ChipBg, MaterialTheme.shapes.large)
                            .clickable { onOpenTag(tag.id, tag.name) }
                            .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("#${tag.name}", style = MaterialTheme.typography.bodySmall, color = Paper)
                        Icon(
                            Icons.Outlined.Close,
                            "Remove tag",
                            Modifier
                                .padding(start = 4.dp)
                                .size(14.dp)
                                .clickable { vm.removeTag(tag) },
                            tint = Faint,
                        )
                    }
                }
                Text(
                    "+ tag",
                    Modifier
                        .background(Card, MaterialTheme.shapes.large)
                        .clickable {
                            tagDraft = ""
                            addingTag = true
                        }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = Faint,
                )
            }

            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { vm.toggleChecklist() }) {
                    Icon(Icons.Outlined.CheckBox, "Checklist", tint = Faint)
                }
                IconButton(onClick = { showSchedulePicker = true }) {
                    Icon(
                        Icons.Outlined.Event,
                        "Schedule",
                        tint = if (n.eventAtUtc != null) Paper else Faint,
                    )
                }
            }
        }
    }

    if (showSchedulePicker && n != null) {
        ScheduleDialog(
            initialMillis = n.eventAtUtc,
            initialAllDay = if (n.eventAtUtc != null) n.eventAllDay else true,
            onConfirm = { millis, allDay ->
                vm.setEvent(millis, allDay)
                showSchedulePicker = false
            },
            onDismiss = { showSchedulePicker = false },
        )
    }

    if (editingTitle) {
        AlertDialog(
            onDismissRequest = { editingTitle = false },
            title = { Text("Title") },
            text = {
                OutlinedTextField(
                    value = titleDraft,
                    onValueChange = { titleDraft = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.setTitle(titleDraft)
                    editingTitle = false
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { editingTitle = false }) { Text("Cancel") }
            },
        )
    }

    if (addingTag) {
        AlertDialog(
            onDismissRequest = { addingTag = false },
            title = { Text("Add tag") },
            text = {
                OutlinedTextField(
                    value = tagDraft,
                    onValueChange = { tagDraft = it },
                    singleLine = true,
                    placeholder = { Text("e.g. groceries") },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.addTag(tagDraft)
                    addingTag = false
                }) { Text("Add") }
            },
            dismissButton = {
                TextButton(onClick = { addingTag = false }) { Text("Cancel") }
            },
        )
    }
}
