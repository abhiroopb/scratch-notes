package app.scratchnotes

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import app.scratchnotes.reminders.Reminders
import app.scratchnotes.ui.AppNav
import app.scratchnotes.ui.theme.ScratchTheme

class MainActivity : ComponentActivity() {

    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleShare(intent)
        handleOpenNote(intent)
        requestNotificationPermission()
        setContent {
            ScratchTheme {
                AppNav()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
        handleOpenNote(intent)
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun handleShare(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        if (intent.getBooleanExtra(EXTRA_HANDLED, false)) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
        if (text.isNotEmpty()) {
            ScratchApp.from(this).shareQueue.trySend(text)
        }
        intent.putExtra(EXTRA_HANDLED, true)
    }

    /** Notification tap → open the note it was about. */
    private fun handleOpenNote(intent: Intent?) {
        if (intent == null) return
        val id = intent.getLongExtra(Reminders.EXTRA_NOTE_ID, -1)
        if (id < 0) return
        if (intent.getBooleanExtra(EXTRA_HANDLED, false)) return
        ScratchApp.from(this).openNoteQueue.trySend(id)
        intent.putExtra(EXTRA_HANDLED, true)
    }

    companion object {
        private const val EXTRA_HANDLED = "app.scratchnotes.SHARE_HANDLED"
    }
}
