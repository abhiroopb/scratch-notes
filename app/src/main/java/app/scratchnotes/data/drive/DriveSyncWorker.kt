package app.scratchnotes.data.drive

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.scratchnotes.ScratchApp
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.tasks.await
import java.util.concurrent.TimeUnit

/**
 * Daily background Drive sync. Reuses the Drive authorization the user granted
 * in Settings: once consent exists, [Identity.getAuthorizationClient] returns
 * an access token silently, with no UI. If consent was revoked (the request
 * needs a resolution), the sync is skipped quietly — the next manual "Sync now"
 * in Settings re-runs the consent sheet.
 */
class DriveSyncWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val app = ScratchApp.from(applicationContext)
        if (!app.settings.driveAutoSync.first()) return Result.success()

        val request = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(DRIVE_SCOPE)))
            .build()
        val auth = try {
            Identity.getAuthorizationClient(applicationContext).authorize(request).await()
        } catch (e: Exception) {
            // Play services unavailable or transient failure — try again later.
            return if (runAttemptCount < MAX_RETRIES) Result.retry() else Result.failure()
        }
        // Needs interactive consent — can't do that from the background; skip.
        if (auth.hasResolution()) return Result.success()
        val token = auth.accessToken ?: return Result.success()

        return try {
            app.driveSync.sync(token, app.settings.driveFolderName.first())
            app.settings.setDriveLastSyncAt(System.currentTimeMillis())
            Result.success()
        } catch (e: Exception) {
            if (runAttemptCount < MAX_RETRIES) Result.retry() else Result.failure()
        }
    }

    companion object {
        const val DRIVE_SCOPE = "https://www.googleapis.com/auth/drive.file"
        private const val WORK_NAME = "drive-auto-sync"
        private const val MAX_RETRIES = 3

        /** Enqueues or cancels the daily sync to match the Settings toggle. */
        fun updateSchedule(context: Context, enabled: Boolean) {
            val wm = WorkManager.getInstance(context)
            if (!enabled) {
                wm.cancelUniqueWork(WORK_NAME)
                return
            }
            val request = PeriodicWorkRequestBuilder<DriveSyncWorker>(24, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .build()
            wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
