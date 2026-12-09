package app.scratchnotes

import android.app.Application
import android.content.Context
import androidx.work.Configuration
import app.scratchnotes.ai.Enricher
import app.scratchnotes.ai.GeminiClient
import app.scratchnotes.data.AppDb
import app.scratchnotes.data.ExportImport
import app.scratchnotes.data.KeyCrypto
import app.scratchnotes.data.NotesRepository
import app.scratchnotes.data.SettingsStore
import app.scratchnotes.data.drive.DriveClient
import app.scratchnotes.data.drive.DriveSync
import app.scratchnotes.data.drive.DriveSyncWorker
import app.scratchnotes.reminders.Reminders
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class ScratchApp : Application(), Configuration.Provider {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // WorkManager on-demand initialization (the default startup initializer is
    // removed in the manifest so Robolectric tests and the app share one path).
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().build()

    val db: AppDb by lazy { AppDb.build(this) }
    val repo: NotesRepository by lazy { NotesRepository(db) }
    val keyCrypto: KeyCrypto by lazy { KeyCrypto(this) }
    val settings: SettingsStore by lazy { SettingsStore(this) }
    val gemini: GeminiClient by lazy { GeminiClient() }
    val enricher: Enricher by lazy { Enricher(appScope, repo, keyCrypto, settings, gemini) }
    val exportImport: ExportImport by lazy { ExportImport(db, repo) }
    val driveSync: DriveSync by lazy { DriveSync(DriveClient(), db, exportImport) }

    /** Text shared into the app via ACTION_SEND; consumed once by the editor. */
    val shareQueue = Channel<String>(Channel.UNLIMITED)

    /** Note ids from notification taps; consumed by AppNav. */
    val openNoteQueue = Channel<Long>(Channel.UNLIMITED)

    override fun onCreate() {
        super.onCreate()
        Reminders.ensureChannel(this)
        appScope.launch {
            repo.maintenance(
                trashRetentionDays = settings.trashRetentionDays.first(),
                archiveRetentionDays = settings.archiveRetentionDays.first(),
            )
            // Keep the daily Drive auto-sync schedule in line with the setting.
            DriveSyncWorker.updateSchedule(this@ScratchApp, settings.driveAutoSync.first())
            // Keep reminder alarms in sync with scheduled notes.
            repo.observeActive()
                .map { list ->
                    list.mapNotNull { n ->
                        n.eventAtUtc?.let { Reminders.EventKey(n.id, it, n.eventAllDay, n.eventZone) }
                    }
                }
                .distinctUntilChanged()
                .collect { events -> Reminders.sync(this@ScratchApp, events) }
        }
    }

    companion object {
        fun from(context: Context): ScratchApp = context.applicationContext as ScratchApp
    }
}
