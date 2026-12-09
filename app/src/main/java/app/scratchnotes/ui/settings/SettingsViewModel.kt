package app.scratchnotes.ui.settings

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.scratchnotes.ScratchApp
import app.scratchnotes.ai.AiProvider
import app.scratchnotes.data.SettingsStore
import app.scratchnotes.data.drive.DriveSyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModel(private val app: ScratchApp) : ViewModel() {
    private val providerFlow = MutableStateFlow(AiProvider.DEFAULT)
    val textModel: Flow<String> = providerFlow.flatMapLatest { app.settings.textModelFor(it) }
    val audioModel: Flow<String> = providerFlow.flatMapLatest { app.settings.audioModelFor(it) }
    val compatBaseUrl: Flow<String> = app.settings.compatBaseUrl
    val driveFolderName: Flow<String> = app.settings.driveFolderName
    val driveLastSyncAt: Flow<Long?> = app.settings.driveLastSyncAt
    val driveAutoSync: Flow<Boolean> = app.settings.driveAutoSync
    val trashRetentionDays: Flow<Int> = app.settings.trashRetentionDays
    val archiveRetentionDays: Flow<Int> = app.settings.archiveRetentionDays

    var driveBusy by mutableStateOf(false)
        private set

    /** The provider for titles and tags, and the one whose key the key field edits. */
    var provider by mutableStateOf(AiProvider.DEFAULT)
        private set

    /** "AUTO", "OFF", or an audio-capable [AiProvider] name. */
    var voiceChoice by mutableStateOf(VOICE_AUTO)
        private set

    /** What voice notes will actually use right now, for the hint under the picker. */
    var voiceResolved by mutableStateOf<AiProvider?>(null)
        private set

    var hasKey by mutableStateOf(false)
        private set
    var keyInput by mutableStateOf("")
        private set
    var testing by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set

    init {
        viewModelScope.launch {
            val p = app.ai.textProvider()
            val v = app.settings.voiceProvider.first() ?: VOICE_AUTO
            provider = p
            providerFlow.value = p
            voiceChoice = v
            refreshKeyState()
        }
    }

    private suspend fun refreshKeyState() {
        val p = provider
        val k = withContext(Dispatchers.IO) { app.aiKeys.load(p) }
        hasKey = k != null
        voiceResolved = app.ai.voiceProvider()
    }

    fun selectProvider(p: AiProvider) {
        if (p == provider) return
        provider = p
        providerFlow.value = p
        keyInput = ""
        viewModelScope.launch {
            app.settings.setAiProvider(p)
            refreshKeyState()
        }
    }

    fun selectVoice(choice: String) {
        voiceChoice = choice
        viewModelScope.launch {
            app.settings.setVoiceProvider(choice)
            refreshKeyState()
        }
    }

    fun setCompatBaseUrl(v: String) {
        viewModelScope.launch { app.settings.setCompatBaseUrl(v) }
    }

    fun onKeyInput(v: String) {
        keyInput = v
    }

    fun saveKey() {
        val key = keyInput.trim()
        if (key.isBlank()) return
        val p = provider
        viewModelScope.launch {
            withContext(Dispatchers.IO) { app.aiKeys.store(p, key) }
            keyInput = ""
            message = "${p.label} key saved on this device"
            refreshKeyState()
        }
    }

    fun clearKey() {
        val p = provider
        viewModelScope.launch {
            withContext(Dispatchers.IO) { app.aiKeys.clear(p) }
            message = "${p.label} key removed"
            refreshKeyState()
        }
    }

    fun testKey() {
        viewModelScope.launch {
            testing = true
            message = try {
                app.settings.setAiProvider(provider)
                val call = app.ai.textCall()
                call.client.testKey(call.apiKey, call.model).fold(
                    onSuccess = { "${call.provider.label} works ✓" },
                    onFailure = { it.message ?: "Key test failed" },
                )
            } catch (e: Exception) {
                e.message ?: "Key test failed"
            }
            testing = false
        }
    }

    fun setTextModel(v: String) {
        val p = provider
        viewModelScope.launch { app.settings.setTextModelFor(p, v) }
    }

    fun setAudioModel(v: String) {
        val p = provider
        viewModelScope.launch { app.settings.setAudioModelFor(p, v) }
    }

    fun exportTo(context: Context, uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val json = app.exportImport.exportJson()
                context.contentResolver.openOutputStream(uri, "wt")?.use {
                    it.write(json.toByteArray(Charsets.UTF_8))
                } ?: throw IllegalStateException("Could not open file")
                withContext(Dispatchers.Main) { message = "Exported" }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { message = "Export failed: ${e.message}" }
            }
        }
    }

    fun importFrom(context: Context, uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val json = context.contentResolver.openInputStream(uri)?.use {
                    it.readBytes().toString(Charsets.UTF_8)
                } ?: throw IllegalStateException("Could not read file")
                val count = app.exportImport.importJson(json)
                withContext(Dispatchers.Main) { message = "Imported $count notes" }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { message = "Import failed: ${e.message}" }
            }
        }
    }

    fun consumeMessage() {
        message = null
    }

    fun setDriveFolderName(v: String) {
        viewModelScope.launch { app.settings.setDriveFolderName(v) }
    }

    /** Toggles the daily background sync and (re)schedules the WorkManager job. */
    fun setDriveAutoSync(enabled: Boolean) {
        viewModelScope.launch {
            app.settings.setDriveAutoSync(enabled)
            DriveSyncWorker.updateSchedule(app, enabled)
        }
    }

    fun setTrashRetentionDays(days: Int) {
        viewModelScope.launch { app.settings.setTrashRetentionDays(days) }
    }

    fun setArchiveRetentionDays(days: Int) {
        viewModelScope.launch { app.settings.setArchiveRetentionDays(days) }
    }

    /** Reports auth failures from the Google authorization flow. */
    fun onDriveAuthFailed(reason: String?) {
        message = "Google sign-in failed: ${reason ?: "unknown error"}"
    }

    /** Reports the user dismissing the Google consent sheet without granting access. */
    fun onDriveAuthCancelled() {
        message = "Google sign-in cancelled"
    }

    fun syncToDrive(token: String) {
        if (driveBusy) return
        driveBusy = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val folder = app.settings.driveFolderName.first()
                val result = app.driveSync.sync(token, folder)
                app.settings.setDriveLastSyncAt(System.currentTimeMillis())
                withContext(Dispatchers.Main) {
                    message = "Synced ${result.uploaded} notes to Drive" +
                        if (result.deleted > 0) " (removed ${result.deleted})" else ""
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { message = "Sync failed: ${e.message}" }
            } finally {
                withContext(Dispatchers.Main) { driveBusy = false }
            }
        }
    }

    fun restoreFromDrive(token: String) {
        if (driveBusy) return
        driveBusy = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val folder = app.settings.driveFolderName.first()
                val count = app.driveSync.restore(token, folder)
                withContext(Dispatchers.Main) {
                    message = if (count == 0) "Already up to date" else "Restored $count notes from Drive"
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { message = "Restore failed: ${e.message}" }
            } finally {
                withContext(Dispatchers.Main) { driveBusy = false }
            }
        }
    }

    companion object {
        const val VOICE_AUTO = "AUTO"
        const val VOICE_OFF = SettingsStore.VOICE_OFF
    }
}
