package app.scratchnotes.ai

import app.scratchnotes.data.NotesRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Runs one title+tags enrichment per explicit user action (Save / Refresh AI).
 * Revision-guarded: results are dropped if the note changed while the call ran.
 */
class Enricher(
    private val scope: CoroutineScope,
    private val repo: NotesRepository,
    private val router: AiRouter,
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
                    val call = try {
                        router.textCall()
                    } catch (e: AiException) {
                        repo.setEnrichStatus(noteId, "FAILED", e.message ?: "AI is not set up")
                        null
                    }
                    if (call != null) {
                        repo.setEnrichStatus(noteId, "RUNNING")
                        try {
                            // Repository order is preserved; the prompt enforces the vocabulary cap.
                            val vocab = repo.tagsWithCounts().map { it.id to it.name }
                            val suppressed = repo.suppressionsFor(noteId).toSet()
                            val result = call.client.enrich(call.apiKey, call.model, note.body, vocab)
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
