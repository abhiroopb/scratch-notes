package app.scratchnotes.ai

import app.scratchnotes.data.KeyCrypto
import app.scratchnotes.data.NotesRepository
import app.scratchnotes.data.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Runs one title+tags enrichment per explicit user action (Save / Refresh AI).
 * Revision-guarded: results are dropped if the note changed while the call ran.
 */
class Enricher(
    private val scope: CoroutineScope,
    private val repo: NotesRepository,
    private val keyCrypto: KeyCrypto,
    private val settings: SettingsStore,
    private val client: GeminiClient = GeminiClient(),
) {
    private val enrichmentLock = Any()
    private val inFlightRevisions = mutableMapOf<Long, Long>()
    private val pendingRevisions = mutableMapOf<Long, Long>()

    fun enrich(noteId: Long) {
        scope.launch {
            val initialNote = repo.getNote(noteId) ?: return@launch
            val shouldRun = synchronized(enrichmentLock) {
                val activeRevision = inFlightRevisions[noteId]
                when {
                    activeRevision == null -> {
                        inFlightRevisions[noteId] = initialNote.revision
                        true
                    }
                    initialNote.revision > activeRevision -> {
                        val pendingRevision = pendingRevisions[noteId]
                        if (pendingRevision == null || initialNote.revision > pendingRevision) {
                            pendingRevisions[noteId] = initialNote.revision
                        }
                        false
                    }
                    else -> false
                }
            }
            if (!shouldRun) return@launch

            var requestRevision = initialNote.revision
            while (true) {
                val note = repo.getNote(noteId)
                if (note != null && note.revision == requestRevision && note.body.isNotBlank()) {
                    val apiKey = keyCrypto.load()
                    if (apiKey.isNullOrBlank()) {
                        repo.setEnrichStatus(noteId, "FAILED", "No API key — add one in Settings")
                    } else {
                        repo.setEnrichStatus(noteId, "RUNNING")
                        try {
                            val model = settings.textModel.first()
                            // Repository order is preserved; GeminiClient enforces the vocabulary cap.
                            val vocab = repo.tagsWithCounts().map { it.id to it.name }
                            val suppressed = repo.suppressionsFor(noteId).toSet()
                            val result = client.enrich(apiKey, model, note.body, vocab)
                            val applied = repo.applyEnrichment(
                                noteId = noteId,
                                requestRevision = requestRevision,
                                title = result.title,
                                existingTagIds = result.existingTagIds,
                                newTags = result.newTags.filter {
                                    NotesRepository.normalizeTag(it) !in suppressed
                                },
                            )
                            if (!applied) {
                                // Note changed while we were enriching; leave it alone.
                                repo.setEnrichStatus(noteId, "IDLE")
                            }
                        } catch (e: Exception) {
                            repo.setEnrichStatus(noteId, "FAILED", e.message ?: "Enrichment failed")
                        }
                    }
                }

                val nextRevision = synchronized(enrichmentLock) {
                    val pending = pendingRevisions.remove(noteId)
                    if (pending == null) {
                        inFlightRevisions.remove(noteId)
                    } else {
                        inFlightRevisions[noteId] = pending
                    }
                    pending
                } ?: break
                requestRevision = nextRevision
            }
        }
    }
}
