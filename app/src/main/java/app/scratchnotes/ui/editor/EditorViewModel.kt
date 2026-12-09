package app.scratchnotes.ui.editor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.scratchnotes.ScratchApp
import app.scratchnotes.ai.GeminiException
import app.scratchnotes.audio.VoiceRecorder
import app.scratchnotes.dates.DateDetector
import app.scratchnotes.dates.DetectedDate
import app.scratchnotes.ui.common.ChecklistText
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import java.time.ZoneId

class EditorViewModel(private val app: ScratchApp) : ViewModel() {
    private val repo = app.repo
    private val recorder = VoiceRecorder(app)
    private var autosaveJob: Job? = null

    var text by mutableStateOf(TextFieldValue(""))
        private set
    var pinned by mutableStateOf(false)
        private set
    var loaded by mutableStateOf(false)
        private set
    var recording by mutableStateOf(false)
        private set
    var transcribing by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var pendingAudio: File? = null
        private set
    private var dismissedDetectedMillis by mutableStateOf<Long?>(null)

    /** Manually chosen schedule; overrides text detection. Persisted with the draft. */
    var manualEvent by mutableStateOf<DetectedDate?>(null)
        private set

    /** Deterministic on-device date detection, recomputed as you type. */
    val detectedDate: DetectedDate?
        get() = DateDetector.detect(text.text)?.takeIf { it.utcMillis != dismissedDetectedMillis }

    /** What Save will actually schedule: manual pick wins over detection. */
    val effectiveDate: DetectedDate?
        get() = manualEvent ?: detectedDate

    private var userEdited = false

    init {
        viewModelScope.launch {
            val d = repo.getDraft()
            // Never clobber text the user managed to type before the load finished.
            if (d != null && !userEdited && text.text.isEmpty()) {
                text = TextFieldValue(d.body, TextRange(d.body.length))
                pinned = d.pinned
                d.manualEventAtUtc?.let {
                    manualEvent = DetectedDate(it, d.manualEventAllDay, DateDetector.format(it, d.manualEventAllDay))
                }
            }
            loaded = true
            // Consume text shared into the app (ACTION_SEND).
            for (shared in app.shareQueue) {
                val body = if (text.text.isBlank()) shared else text.text.trimEnd() + "\n\n" + shared
                text = TextFieldValue(body, TextRange(body.length))
                repo.saveDraft(body, pinned, manualEvent?.utcMillis, manualEvent?.allDay ?: false)
            }
        }
    }

    fun onTextChange(v: TextFieldValue, fromTap: Boolean = false) {
        userEdited = true
        val next = ChecklistText.transform(text, v)
            ?: (if (fromTap) ChecklistText.toggleOnTap(text, v) else null)
            ?: v
        val changed = next.text != text.text
        text = next
        if (changed) scheduleAutosave()
    }

    fun togglePin() {
        pinned = !pinned
        scheduleAutosave()
    }

    private fun scheduleAutosave() {
        autosaveJob?.cancel()
        autosaveJob = viewModelScope.launch {
            delay(400)
            // Epoch guard: if a Save/Clear commits while this write waits on the
            // draft mutex, the stale write is dropped instead of resurrecting
            // the old draft.
            repo.saveDraft(
                text.text, pinned, manualEvent?.utcMillis, manualEvent?.allDay ?: false,
                epoch = repo.draftEpoch(),
            )
        }
    }

    /** User picked a date/time from the schedule dialog. */
    fun setManualEvent(utcMillis: Long, allDay: Boolean) {
        manualEvent = DetectedDate(utcMillis, allDay, DateDetector.format(utcMillis, allDay))
        viewModelScope.launch {
            autosaveJob?.cancel()
            repo.saveDraft(text.text, pinned, utcMillis, allDay)
        }
    }

    fun save(onSaved: () -> Unit = {}) {
        autosaveJob?.cancel()
        val body = text.text
        if (body.isBlank()) return
        val wasPinned = pinned
        val det = effectiveDate
        // Reset the editor synchronously so anything typed during the async
        // commit lands in a fresh draft instead of being wiped afterwards.
        text = TextFieldValue("")
        pinned = false
        dismissedDetectedMillis = null
        manualEvent = null
        viewModelScope.launch {
            val id = repo.commitDraft(body, wasPinned) ?: return@launch
            if (det != null) {
                repo.setEvent(id, det.utcMillis, ZoneId.systemDefault().id, det.allDay)
            }
            app.enricher.enrich(id)
            onSaved()
        }
    }

    fun clear(onCleared: (String, Boolean) -> Unit) {
        // Snapshot the live editor state (not the DB) so Undo can't restore
        // a stale draft from before the last debounced autosave.
        autosaveJob?.cancel()
        val snapshotBody = text.text
        val snapshotPinned = pinned
        clearedManualEvent = manualEvent
        // Reset synchronously — typing during the async clear starts a new draft.
        text = TextFieldValue("")
        pinned = false
        dismissedDetectedMillis = null
        manualEvent = null
        viewModelScope.launch {
            repo.clearDraft()
            if (snapshotBody.isNotEmpty()) onCleared(snapshotBody, snapshotPinned)
        }
    }

    private var clearedManualEvent: DetectedDate? = null

    fun undoClear(body: String, wasPinned: Boolean) {
        viewModelScope.launch {
            text = TextFieldValue(body, TextRange(body.length))
            pinned = wasPinned
            manualEvent = clearedManualEvent
            repo.saveDraft(body, wasPinned, manualEvent?.utcMillis, manualEvent?.allDay ?: false)
        }
    }

    /** "Don't schedule": drops a manual pick and mutes the current detection. */
    fun dismissDetectedDate() {
        dismissedDetectedMillis = DateDetector.detect(text.text)?.utcMillis
        if (manualEvent != null) {
            manualEvent = null
            viewModelScope.launch {
                autosaveJob?.cancel()
                repo.saveDraft(text.text, pinned, null, false)
            }
        }
    }

    // ---- Checklist ----

    /** Cycles the current line: plain → ☐ → ☑ → plain. */
    fun toggleChecklist() {
        val v = text
        val body = v.text
        val cursor = v.selection.start.coerceIn(0, body.length)
        val lineStart = body.lastIndexOf('\n', (cursor - 1).coerceAtLeast(0)).let { if (it < 0) 0 else it + 1 }
        val lineEnd = body.indexOf('\n', lineStart).let { if (it < 0) body.length else it }
        val line = body.substring(lineStart, lineEnd)
        val (newLine, delta) = when {
            line.startsWith("☐ ") -> "☑ " + line.substring(2) to 0
            line.startsWith("☑ ") -> line.substring(2) to -2
            else -> "☐ $line" to 2
        }
        val newBody = body.substring(0, lineStart) + newLine + body.substring(lineEnd)
        val newCursor = (cursor + delta).coerceIn(lineStart, newBody.length)
        text = TextFieldValue(newBody, TextRange(newCursor))
        scheduleAutosave()
    }

    // ---- Voice ----

    fun startRecording() {
        try {
            recorder.start(onLimitReached = { stopAndTranscribe() })
            recording = true
        } catch (e: Exception) {
            error = "Could not start recording: ${e.message}"
        }
    }

    fun stopAndTranscribe() {
        recording = false
        val file = recorder.stop()
        if (file == null) {
            error = "Recording was too short"
            return
        }
        transcribe(file)
    }

    private fun transcribe(file: File) {
        viewModelScope.launch {
            transcribing = true
            try {
                val key = app.keyCrypto.load()
                    ?: throw GeminiException("No API key — add one in Settings")
                val model = app.settings.audioModel.first()
                val transcript = app.gemini.transcribe(key, model, file)
                if (transcript.isBlank()) throw GeminiException("Transcription came back empty")
                val body = if (text.text.isBlank()) transcript
                else text.text.trimEnd() + "\n\n" + transcript
                text = TextFieldValue(body, TextRange(body.length))
                repo.saveDraft(body, pinned, manualEvent?.utcMillis, manualEvent?.allDay ?: false)
                file.delete()
                pendingAudio = null
            } catch (e: Exception) {
                pendingAudio = file
                error = e.message ?: "Transcription failed"
            } finally {
                transcribing = false
            }
        }
    }

    fun retryTranscribe() {
        pendingAudio?.let { transcribe(it) }
    }

    fun consumeError() {
        error = null
    }

    override fun onCleared() {
        recorder.stopSafely()
        // Flush a pending debounced autosave so app exit never loses draft text.
        if (loaded) {
            val bodyText = text.text
            val p = pinned
            val ev = manualEvent
            autosaveJob?.cancel()
            app.appScope.launch { repo.saveDraft(bodyText, p, ev?.utcMillis, ev?.allDay ?: false) }
        }
        super.onCleared()
    }
}
