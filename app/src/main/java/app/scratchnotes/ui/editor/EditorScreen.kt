package app.scratchnotes.ui.editor

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.scratchnotes.ScratchApp
import app.scratchnotes.ui.common.ChecklistText
import app.scratchnotes.ui.common.ScheduleDialog
import app.scratchnotes.ui.common.observeChecklistTaps
import app.scratchnotes.ui.theme.Faint
import app.scratchnotes.ui.theme.Paper
import kotlinx.coroutines.launch

@Composable
fun EditorScreen(
    onOpenNotes: () -> Unit,
    onSaved: () -> Unit = {},
) {
    val context = LocalContext.current
    val vm: EditorViewModel = viewModel(factory = remember {
        viewModelFactory { initializer { EditorViewModel(ScratchApp.from(context)) } }
    })
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var showSchedulePicker by remember { mutableStateOf(false) }
    val tapTracker = remember { ChecklistText.TapTracker() }

    val micPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> if (granted) vm.startRecording() }

    // Open the keyboard as soon as the draft is loaded. The focusRequester modifier may
    // not be attached yet when the draft loads quickly (warm restart, tests) — calling
    // requestFocus() then throws and would crash the app, so retry across frames.
    LaunchedEffect(vm.loaded) {
        if (!vm.loaded) return@LaunchedEffect
        repeat(10) {
            try {
                focusRequester.requestFocus()
                keyboard?.show()
                return@LaunchedEffect
            } catch (_: IllegalStateException) {
                withFrameNanos { }
            }
        }
    }

    LaunchedEffect(vm.error) {
        val e = vm.error ?: return@LaunchedEffect
        val result = if (vm.pendingAudio != null) {
            snackbar.showSnackbar(e, actionLabel = "Retry")
        } else {
            snackbar.showSnackbar(e)
        }
        if (result == SnackbarResult.ActionPerformed) vm.retryTranscribe()
        vm.consumeError()
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
        ) {
            // Top bar: hamburger left, pin right.
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onOpenNotes) {
                    Icon(Icons.Outlined.Menu, "Notes", tint = Faint)
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { vm.togglePin() }) {
                    Icon(
                        if (vm.pinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                        "Pin",
                        tint = if (vm.pinned) Paper else Faint,
                    )
                }
            }

            // The note body — the whole screen is the editor.
            Box(Modifier.weight(1f)) {
                BasicTextField(
                    value = vm.text,
                    onValueChange = { vm.onTextChange(it, fromTap = tapTracker.tappedRecently()) },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 20.dp, vertical = 8.dp)
                        .observeChecklistTaps(tapTracker)
                        .focusRequester(focusRequester),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = Paper),
                    cursorBrush = SolidColor(Paper),
                    visualTransformation = ChecklistText.strike,
                )
                if (vm.text.text.isEmpty()) {
                    Text(
                        "Start typing…",
                        Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.bodyLarge,
                        color = Faint,
                    )
                }
            }

            // Schedule row — detected or manually picked. Tap the text to edit.
            vm.effectiveDate?.let { det ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Will schedule for ${det.display}",
                        Modifier
                            .weight(1f)
                            .clickable { showSchedulePicker = true },
                        style = MaterialTheme.typography.bodySmall,
                        color = Faint,
                    )
                    TextButton(onClick = { vm.dismissDetectedDate() }) {
                        Text("Don't schedule", style = MaterialTheme.typography.bodySmall, color = Faint)
                    }
                }
            }

            if (vm.transcribing) {
                Row(
                    Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Faint)
                    Text("Transcribing…", style = MaterialTheme.typography.bodySmall, color = Faint)
                }
            }

            // Bottom toolbar: checklist, mic, clear — Save on the right.
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.background)
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { vm.toggleChecklist() }) {
                    Icon(Icons.Outlined.CheckBox, "Checklist", tint = Faint)
                }
                IconButton(
                    onClick = { showSchedulePicker = true },
                    enabled = vm.text.text.isNotBlank(),
                ) {
                    Icon(
                        Icons.Outlined.Event,
                        "Schedule",
                        tint = if (vm.manualEvent != null) Paper else Faint,
                    )
                }
                IconButton(onClick = {
                    if (vm.recording) {
                        vm.stopAndTranscribe()
                    } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
                        == PackageManager.PERMISSION_GRANTED
                    ) {
                        vm.startRecording()
                    } else {
                        micPermission.launch(Manifest.permission.RECORD_AUDIO)
                    }
                }) {
                    if (vm.recording) {
                        Icon(Icons.Filled.Stop, "Stop recording", tint = MaterialTheme.colorScheme.error)
                    } else {
                        Icon(Icons.Filled.Mic, "Record", tint = Faint)
                    }
                }
                IconButton(
                    onClick = {
                        vm.clear { cleared, wasPinned ->
                            scope.launch {
                                val r = snackbar.showSnackbar("Note cleared", actionLabel = "Undo")
                                if (r == SnackbarResult.ActionPerformed) vm.undoClear(cleared, wasPinned)
                            }
                        }
                    },
                    enabled = vm.text.text.isNotEmpty(),
                ) {
                    Icon(Icons.Outlined.DeleteOutline, "Clear", tint = Faint)
                }
                Spacer(Modifier.weight(1f))
                TextButton(
                    onClick = { vm.save(onSaved) },
                    enabled = vm.text.text.isNotBlank() && !vm.transcribing,
                ) {
                    Text("Save", style = MaterialTheme.typography.titleMedium, color = Paper)
                }
            }
        }
    }

    if (showSchedulePicker) {
        val current = vm.effectiveDate
        ScheduleDialog(
            initialMillis = current?.utcMillis,
            initialAllDay = current?.allDay ?: true,
            onConfirm = { millis, allDay ->
                vm.setManualEvent(millis, allDay)
                showSchedulePicker = false
            },
            onDismiss = { showSchedulePicker = false },
        )
    }

    // Pulse indicator while recording.
    if (vm.recording) {
        Box(
            Modifier
                .padding(24.dp)
                .size(10.dp)
                .background(MaterialTheme.colorScheme.error, CircleShape)
        )
    }
}
