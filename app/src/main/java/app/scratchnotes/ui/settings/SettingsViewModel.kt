package app.scratchnotes.ui.settings

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.scratchnotes.ScratchApp
import app.scratchnotes.data.drive.DriveSyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsViewModel(private val app: ScratchApp) : ViewModel() {
    val textModel: Flow<String> = app.settings.textModel
    val audioModel: Flow<String> = app.settings.audioModel
    val driveFolderName: Flow<String> = app.settings.driveFolderName
    val driveLastSyncAt: Flow<Long?> = app.settings.driveLastSyncAt
    val driveAutoSync: Flow<Boolean> = app.settings.driveAutoSync
    val trashRetentionDays: Flow<Int> = app.settings.trashRetentionDays
    val archiveRetentionDays: Flow<Int> = app.settings.archiveRetentionDays

    var driveBusy by mutableStateOf(false)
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
        viewModelScope.launch(Dispatchers.IO) {
            val k = app.keyCrypto.load()
            withContext(Dispatchers.Main) { hasKey = k != null }
        }
    }

    fun onKeyInput(v: String) {
        keyInput = v
    }

    fun saveKey() {
        val key = keyInput.trim()
        if (key.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            app.keyCrypto.store(key)
            withContext(Dispatchers.Main) {
                hasKey = true
                keyInput = ""
                message = "API key saved"
            }
        }
    }

    fun clearKey() {
        viewModelScope.launch(Dispatchers.IO) {
            app.keyCrypto.clear()
            withContext(Dispatchers.Main) {
                hasKey = false
                message = "API key removed"
            }
        }
    }

    fun testKey() {
        viewModelScope.launch {
            testing = true
            val key = withContext(Dispatchers.IO) { app.keyCrypto.load() }
            if (key == null) {
                message = "No key stored"
                testing = false
                return@launch
            }
            val model = app.settings.textModel.first()
            val result = app.gemini.testKey(key, model)
            message = result.fold(
                onSuccess = { "Key works ✓" },
                onFailure = { it.message ?: "Key test failed" },
            )
            testing = false
        }
    }

    fun setTextModel(v: String) {
        viewModelScope.launch { app.settings.setTextModel(v) }
    }

    fun setAudioModel(v: String) {
        viewModelScope.launch { app.settings.setAudioModel(v) }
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
}
