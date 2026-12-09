package app.scratchnotes.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "settings")

class SettingsStore(private val context: Context) {
    private val textModelKey = stringPreferencesKey("text_model")
    private val audioModelKey = stringPreferencesKey("audio_model")
    private val driveFolderKey = stringPreferencesKey("drive_folder_name")
    private val driveLastSyncKey = longPreferencesKey("drive_last_sync_at")
    private val trashRetentionKey = intPreferencesKey("trash_retention_days")
    private val archiveRetentionKey = intPreferencesKey("archive_retention_days")
    private val driveAutoSyncKey = intPreferencesKey("drive_auto_sync")

    val textModel: Flow<String> =
        context.dataStore.data.map { it[textModelKey] ?: DEFAULT_TEXT_MODEL }
    val audioModel: Flow<String> =
        context.dataStore.data.map { it[audioModelKey] ?: DEFAULT_AUDIO_MODEL }
    val driveFolderName: Flow<String> =
        context.dataStore.data.map { it[driveFolderKey] ?: DEFAULT_DRIVE_FOLDER }
    /** Epoch millis of the last successful Drive sync, or null. */
    val driveLastSyncAt: Flow<Long?> =
        context.dataStore.data.map { it[driveLastSyncKey] }

    /** Days to keep trashed notes before permanent deletion; 0 = keep forever. */
    val trashRetentionDays: Flow<Int> =
        context.dataStore.data.map { it[trashRetentionKey] ?: DEFAULT_TRASH_RETENTION_DAYS }

    /** Days to keep archived notes before moving them to trash; 0 = keep forever. */
    val archiveRetentionDays: Flow<Int> =
        context.dataStore.data.map { it[archiveRetentionKey] ?: DEFAULT_ARCHIVE_RETENTION_DAYS }

    /** Whether the daily background Drive sync is enabled. */
    val driveAutoSync: Flow<Boolean> =
        context.dataStore.data.map { (it[driveAutoSyncKey] ?: 0) == 1 }

    suspend fun setTextModel(v: String) =
        context.dataStore.edit { it[textModelKey] = v.trim().ifBlank { DEFAULT_TEXT_MODEL } }

    suspend fun setAudioModel(v: String) =
        context.dataStore.edit { it[audioModelKey] = v.trim().ifBlank { DEFAULT_AUDIO_MODEL } }

    suspend fun setDriveFolderName(v: String) =
        context.dataStore.edit { it[driveFolderKey] = v.trim().ifBlank { DEFAULT_DRIVE_FOLDER } }

    suspend fun setDriveLastSyncAt(at: Long) =
        context.dataStore.edit { it[driveLastSyncKey] = at }

    suspend fun setTrashRetentionDays(days: Int) =
        context.dataStore.edit { it[trashRetentionKey] = days.coerceAtLeast(0) }

    suspend fun setArchiveRetentionDays(days: Int) =
        context.dataStore.edit { it[archiveRetentionKey] = days.coerceAtLeast(0) }

    suspend fun setDriveAutoSync(enabled: Boolean) =
        context.dataStore.edit { it[driveAutoSyncKey] = if (enabled) 1 else 0 }

    companion object {
        // "-latest" aliases track Google's current stable release so model
        // retirements don't break the app. Editable in Settings.
        const val DEFAULT_TRASH_RETENTION_DAYS = 30
        const val DEFAULT_ARCHIVE_RETENTION_DAYS = 0 // keep forever
        const val DEFAULT_TEXT_MODEL = "gemini-flash-lite-latest"
        const val DEFAULT_AUDIO_MODEL = "gemini-flash-latest"
        const val DEFAULT_DRIVE_FOLDER = "Scratch Notes"
    }
}
