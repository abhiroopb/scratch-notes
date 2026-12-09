package app.scratchnotes.audio

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import java.io.File

/**
 * Foreground-only voice recorder. Recording stops (and the file is kept) if the
 * screen leaves the editor. Files live in filesDir/recordings until the
 * transcript is safely inserted or the user discards them.
 */
class VoiceRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    var currentFile: File? = null
        private set
    var startedAt: Long = 0
        private set

    val isRecording: Boolean get() = recorder != null

    fun start(onLimitReached: () -> Unit): File {
        stopSafely() // never two at once
        val dir = File(context.filesDir, "recordings").apply { mkdirs() }
        val file = File(dir, "note-${System.currentTimeMillis()}.m4a")
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
        r.setAudioSource(MediaRecorder.AudioSource.MIC)
        r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        r.setAudioChannels(1)
        r.setAudioSamplingRate(16_000)
        r.setAudioEncodingBitRate(48_000)
        r.setMaxDuration(MAX_DURATION_MS)
        r.setOutputFile(file.absolutePath)
        r.setOnInfoListener { _, what, _ ->
            if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) onLimitReached()
        }
        r.prepare()
        r.start()
        recorder = r
        currentFile = file
        startedAt = System.currentTimeMillis()
        return file
    }

    /** Returns the recorded file, or null if the recording was too short/failed. */
    fun stop(): File? {
        val r = recorder ?: return null
        recorder = null
        val file = currentFile
        return try {
            r.stop()
            r.release()
            file?.takeIf { it.exists() && it.length() > 0 }
        } catch (e: Exception) {
            // stop() throws for very short recordings; discard the corrupt file.
            runCatching { r.release() }
            file?.delete()
            null
        }
    }

    fun stopSafely() {
        if (recorder != null) stop()
    }

    fun discard() {
        stopSafely()
        currentFile?.delete()
        currentFile = null
    }

    companion object {
        const val MAX_DURATION_MS = 10 * 60 * 1000 // 10 minutes
    }
}
