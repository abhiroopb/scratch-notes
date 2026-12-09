package app.scratchnotes.ui.notes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.scratchnotes.ScratchApp
import app.scratchnotes.data.Note
import app.scratchnotes.data.Tag
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import app.scratchnotes.dates.DateDetector
import app.scratchnotes.dates.DetectedDate
import app.scratchnotes.ui.common.ChecklistText
import java.time.ZoneId

class NoteDetailViewModel(private val app: ScratchApp, private val noteId: Long) : ViewModel() {
    private val repo = app.repo
    private var autosaveJob: Job? = null
    private var bodyInitialized = false

    val note: StateFlow<Note?> =
        repo.observeNote(noteId).stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val tags: StateFlow<List<Tag>> =
        repo.observeTagsForNote(noteId).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    var body by mutableStateOf(TextFieldValue(""))
        private set
    private var initialBody: String? = null
    private var userEdited = false

    init {
        viewModelScope.launch {
            val n = repo.getNote(noteId)
            if (n != null) {
                // Never clobber text the user typed before the load finished;
                // their version autosaves over the DB copy instead.
                if (!userEdited) {
                    body = TextFieldValue(n.body, TextRange(n.body.length))
                }
                initialBody = n.body
                bodyInitialized = true
            }
        }
    }

    fun onBodyChange(v: TextFieldValue, fromTap: Boolean = false) {
        userEdited = true
        bodyInitialized = true
        val next = ChecklistText.transform(body, v)
            ?: (if (fromTap) ChecklistText.toggleOnTap(body, v) else null)
            ?: v
        val changed = next.text != body.text
        body = next
        if (changed) {
            autosaveJob?.cancel()
            autosaveJob = viewModelScope.launch {
                delay(400)
                repo.updateBody(noteId, body.text)
            }
        }
    }

    fun setTitle(title: String) {
        viewModelScope.launch {
            repo.setTitle(noteId, title.trim().ifBlank { "Untitled" }, "USER")
        }
    }

    fun togglePin() {
        viewModelScope.launch {
            val n = note.value ?: return@launch
            repo.setPinned(noteId, !n.pinned)
        }
    }

    fun trash() {
        // App scope: must survive the immediate back-navigation that clears this VM.
        val bodyText = body.text
        autosaveJob?.cancel()
        trashed = true
        app.appScope.launch {
            repo.updateBody(noteId, bodyText)
            repo.trash(noteId)
        }
    }

    private var trashed = false

    fun addTag(raw: String) {
        viewModelScope.launch { repo.addTagToNote(noteId, raw, "USER") }
    }

    fun removeTag(tag: Tag) {
        viewModelScope.launch { repo.removeTagFromNote(noteId, tag) }
    }

    fun clearEvent() {
        viewModelScope.launch { repo.setEvent(noteId, null, null, false) }
    }

    /** User picked a date/time from the schedule dialog. */
    fun setEvent(utcMillis: Long, allDay: Boolean) {
        viewModelScope.launch {
            repo.setEvent(noteId, utcMillis, ZoneId.systemDefault().id, allDay)
        }
    }

    fun suggestedDate(n: Note): DetectedDate? =
        DateDetector.detect(body.text)?.takeIf { it.utcMillis != n.dismissedEventAtUtc }

    fun acceptSuggestedDate(det: DetectedDate) {
        viewModelScope.launch {
            repo.setEvent(noteId, det.utcMillis, ZoneId.systemDefault().id, det.allDay)
        }
    }

    fun dismissSuggestedDate(det: DetectedDate) {
        viewModelScope.launch { repo.dismissEventSuggestion(noteId, det.utcMillis) }
    }

    override fun onCleared() {
        // Flush any pending debounced edit so backing out never loses typing,
        // then re-run title/tag enrichment automatically if the body changed.
        if (!trashed && bodyInitialized) {
            val bodyText = body.text
            val changed = bodyText != initialBody
            autosaveJob?.cancel()
            app.appScope.launch {
                repo.updateBody(noteId, bodyText)
                if (changed && bodyText.isNotBlank()) app.enricher.enrich(noteId)
            }
        }
        super.onCleared()
    }

    /** Cycles the current line: plain → ☐ → ☑ → plain. */
    fun toggleChecklist() {
        val v = body
        val text = v.text
        val cursor = v.selection.start.coerceIn(0, text.length)
        val lineStart = text.lastIndexOf('\n', (cursor - 1).coerceAtLeast(0)).let { if (it < 0) 0 else it + 1 }
        val lineEnd = text.indexOf('\n', lineStart).let { if (it < 0) text.length else it }
        val line = text.substring(lineStart, lineEnd)
        val (newLine, delta) = when {
            line.startsWith("☐ ") -> "☑ " + line.substring(2) to 0
            line.startsWith("☑ ") -> line.substring(2) to -2
            else -> "☐ $line" to 2
        }
        val newText = text.substring(0, lineStart) + newLine + text.substring(lineEnd)
        val newCursor = (cursor + delta).coerceIn(lineStart, newText.length)
        onBodyChange(TextFieldValue(newText, TextRange(newCursor)))
    }
}
