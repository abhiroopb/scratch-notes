package app.scratchnotes.ui.settings

import android.Manifest
import android.app.AlarmManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.scratchnotes.ScratchApp
import app.scratchnotes.ai.AiProvider
import app.scratchnotes.ui.theme.ChipBg
import app.scratchnotes.ui.theme.Faint
import app.scratchnotes.ui.theme.Paper
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope

@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onOpenTrash: () -> Unit,
) {
    val context = LocalContext.current
    val vm: SettingsViewModel = viewModel(factory = remember {
        viewModelFactory { initializer { SettingsViewModel(ScratchApp.from(context)) } }
    })
    val snackbar = remember { SnackbarHostState() }
    val textModel by vm.textModel.collectAsStateWithLifecycle("")
    val audioModel by vm.audioModel.collectAsStateWithLifecycle("")
    val compatBaseUrl by vm.compatBaseUrl.collectAsStateWithLifecycle("")
    val driveFolder by vm.driveFolderName.collectAsStateWithLifecycle("")
    val driveLastSync by vm.driveLastSyncAt.collectAsStateWithLifecycle(null)
    val driveAutoSync by vm.driveAutoSync.collectAsStateWithLifecycle(false)
    val trashRetention by vm.trashRetentionDays.collectAsStateWithLifecycle(30)
    val archiveRetention by vm.archiveRetentionDays.collectAsStateWithLifecycle(0)

    // Google Drive authorization: silent when already granted, otherwise a
    // one-time consent sheet resolved through this launcher.
    var pendingDriveAction by remember { mutableStateOf<((String) -> Unit)?>(null) }
    val driveAuthLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val action = pendingDriveAction
        pendingDriveAction = null
        if (action == null) return@rememberLauncherForActivityResult
        // Parse the returned intent even when resultCode isn't OK: Play services
        // reports real failures (like an unregistered OAuth client) with
        // RESULT_CANCELED too, and labeling those "cancelled" hides the error.
        if (result.data == null) {
            vm.onDriveAuthCancelled()
            return@rememberLauncherForActivityResult
        }
        try {
            val auth = Identity.getAuthorizationClient(context)
                .getAuthorizationResultFromIntent(result.data)
            auth.accessToken?.let(action) ?: vm.onDriveAuthFailed("no access token")
        } catch (e: ApiException) {
            when (e.statusCode) {
                CommonStatusCodes.CANCELED -> vm.onDriveAuthCancelled()
                CommonStatusCodes.DEVELOPER_ERROR -> vm.onDriveAuthFailed(
                    "this app isn't registered for Drive access — see Drive setup below"
                )
                else -> vm.onDriveAuthFailed("code ${e.statusCode}${e.message?.let { ": $it" } ?: ""}")
            }
        } catch (e: Exception) {
            if (result.resultCode == android.app.Activity.RESULT_OK) {
                vm.onDriveAuthFailed(e.message)
            } else {
                vm.onDriveAuthCancelled()
            }
        }
    }
    fun withDriveToken(action: (String) -> Unit) {
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope("https://www.googleapis.com/auth/drive.file")))
            .build()
        Identity.getAuthorizationClient(context).authorize(request)
            .addOnSuccessListener { result ->
                val pending = result.pendingIntent
                if (result.hasResolution() && pending != null) {
                    pendingDriveAction = action
                    driveAuthLauncher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
                } else {
                    result.accessToken?.let(action) ?: vm.onDriveAuthFailed("no access token")
                }
            }
            .addOnFailureListener { vm.onDriveAuthFailed(it.message) }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? -> uri?.let { vm.exportTo(context, it) } }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? -> uri?.let { vm.importFrom(context, it) } }

    LaunchedEffect(vm.message) {
        vm.message?.let {
            snackbar.showSnackbar(it)
            vm.consumeMessage()
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back", tint = Faint)
                }
                Text("Settings", style = MaterialTheme.typography.titleLarge, color = Paper)
            }

            Column(
                Modifier.padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("AI", style = MaterialTheme.typography.labelMedium, color = Faint)
                Text(
                    "Titles, tags and voice transcription use your own API key from the provider you pick. " +
                        "The key is encrypted and stays on this device.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Faint,
                )
                ChoiceRow(
                    label = "Provider",
                    value = vm.provider.name,
                    options = AiProvider.entries.map { it.name to it.label },
                    onSelect = { name -> AiProvider.parse(name)?.let(vm::selectProvider) },
                )
                val provider = vm.provider
                if (provider == AiProvider.OPENAI_COMPATIBLE) {
                    OutlinedTextField(
                        value = compatBaseUrl,
                        onValueChange = { vm.setCompatBaseUrl(it) },
                        label = { Text("Base URL, for example https://openrouter.ai/api/v1") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Text(
                    when {
                        vm.hasKey -> "${provider.label} key is set."
                        provider == AiProvider.OPENAI_COMPATIBLE ->
                            "Add the server's API key, or leave it empty for a local server that needs none."
                        else -> "Add a ${provider.label} API key to turn on titles and tags."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = Faint,
                )
                provider.keyUrl?.let { url ->
                    Text(
                        "Get a ${provider.label} API key \u2197",
                        Modifier.clickable {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = Paper,
                        textDecoration = TextDecoration.Underline,
                    )
                }
                OutlinedTextField(
                    value = vm.keyInput,
                    onValueChange = vm::onKeyInput,
                    label = { Text(if (vm.hasKey) "Replace ${provider.label} key" else "${provider.label} API key") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { vm.saveKey() },
                        enabled = vm.keyInput.isNotBlank(),
                    ) { Text("Save key") }
                    OutlinedButton(
                        onClick = { vm.testKey() },
                        enabled = (vm.hasKey || provider == AiProvider.OPENAI_COMPATIBLE) && !vm.testing,
                    ) { Text(if (vm.testing) "Testing…" else "Test") }
                    if (vm.hasKey) {
                        TextButton(onClick = { vm.clearKey() }) {
                            Text("Remove", color = Faint)
                        }
                    }
                }

                OutlinedTextField(
                    value = textModel,
                    onValueChange = { vm.setTextModel(it) },
                    label = { Text("Text model (titles & tags)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (provider.supportsAudio) {
                    OutlinedTextField(
                        value = audioModel,
                        onValueChange = { vm.setAudioModel(it) },
                        label = { Text("Audio model (transcription)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                ChoiceRow(
                    label = "Voice notes",
                    value = vm.voiceChoice,
                    options = listOf(SettingsViewModel.VOICE_AUTO to "Automatic") +
                        AiProvider.entries.filter { it.supportsAudio }.map { it.name to it.label } +
                        (SettingsViewModel.VOICE_OFF to "Off"),
                    onSelect = vm::selectVoice,
                )
                Text(
                    when (val v = vm.voiceResolved) {
                        null -> if (vm.voiceChoice == SettingsViewModel.VOICE_OFF) "Voice notes are saved without transcription." else
                            "Claude can't transcribe audio. Add an OpenAI or Gemini key (pick it above, save the key, " +
                                "then switch back) to transcribe voice notes."
                        else -> "Voice notes are transcribed by ${v.label}, with that provider's key and audio model."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = Faint,
                )

                Spacer(Modifier.padding(4.dp))
                Text("REMINDERS", style = MaterialTheme.typography.labelMedium, color = Faint)
                RemindersStatus()

                Spacer(Modifier.padding(4.dp))
                Text("GOOGLE DRIVE", style = MaterialTheme.typography.labelMedium, color = Faint)
                Text(
                    "Sync uploads every note to a Drive folder — a JSON backup for " +
                        "restoring on another phone, plus plain-text copies you can read anywhere.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Faint,
                )
                OutlinedTextField(
                    value = driveFolder,
                    onValueChange = { vm.setDriveFolderName(it) },
                    label = { Text("Drive folder name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { withDriveToken { token -> vm.syncToDrive(token) } },
                        enabled = !vm.driveBusy,
                    ) { Text(if (vm.driveBusy) "Working…" else "Sync now") }
                    OutlinedButton(
                        onClick = { withDriveToken { token -> vm.restoreFromDrive(token) } },
                        enabled = !vm.driveBusy,
                    ) { Text("Restore") }
                }
                driveLastSync?.let {
                    Text(
                        "Last synced ${android.text.format.DateUtils.getRelativeTimeSpanString(it)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = Faint,
                    )
                }
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Sync daily", style = MaterialTheme.typography.bodyMedium, color = Paper)
                        Text(
                            "Backs up to Drive once a day in the background. " +
                                "Run \u201cSync now\u201d once first to grant access.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Faint,
                        )
                    }
                    Switch(
                        checked = driveAutoSync,
                        onCheckedChange = { vm.setDriveAutoSync(it) },
                    )
                }

                Spacer(Modifier.padding(4.dp))
                Text("RETENTION", style = MaterialTheme.typography.labelMedium, color = Faint)
                RetentionRow(
                    label = "Delete trashed notes after",
                    value = trashRetention,
                    options = listOf(7 to "7 days", 30 to "30 days", 90 to "90 days", 0 to "Never"),
                    onSelect = { vm.setTrashRetentionDays(it) },
                )
                RetentionRow(
                    label = "Move archived notes to trash after",
                    value = archiveRetention,
                    options = listOf(0 to "Never", 90 to "90 days", 365 to "1 year"),
                    onSelect = { vm.setArchiveRetentionDays(it) },
                )

                Spacer(Modifier.padding(4.dp))
                Text("DATA", style = MaterialTheme.typography.labelMedium, color = Faint)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        exportLauncher.launch("scratch-notes-backup.json")
                    }) { Text("Export notes") }
                    OutlinedButton(onClick = {
                        importLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                    }) { Text("Import") }
                }
                TextButton(onClick = onOpenTrash) { Text("Trash", color = Faint) }
                Spacer(Modifier.padding(12.dp))
            }
        }
    }
}

/**
 * Shows whether reminder notifications can actually fire, with shortcuts to
 * the system settings that fix them. Re-checks whenever the screen resumes
 * (e.g. after returning from system settings).
 */
@Composable
private fun RemindersStatus() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var refresh by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refresh++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val notificationsOk = remember(refresh) {
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    }
    val exactOk = remember(refresh) {
        Build.VERSION.SDK_INT < 31 ||
            context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
    }

    if (notificationsOk && exactOk) {
        Text(
            "Notifications and exact-time reminders are enabled.",
            style = MaterialTheme.typography.bodySmall,
            color = Faint,
        )
        return
    }
    if (!notificationsOk) {
        Text(
            "Notifications are off — reminders won't appear.",
            style = MaterialTheme.typography.bodySmall,
            color = Faint,
        )
        OutlinedButton(onClick = {
            context.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            )
        }) { Text("Enable notifications") }
    }
    if (!exactOk) {
        Text(
            "Exact alarms are off — reminders may arrive a few minutes late.",
            style = MaterialTheme.typography.bodySmall,
            color = Faint,
        )
        if (Build.VERSION.SDK_INT >= 31) {
            OutlinedButton(onClick = {
                context.startActivity(
                    Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                        .setData(Uri.parse("package:${context.packageName}"))
                )
            }) { Text("Allow exact alarms") }
        }
    }
}

/** A labelled row of pill options (e.g. retention periods); one is selected. */
@Composable
private fun RetentionRow(
    label: String,
    value: Int,
    options: List<Pair<Int, String>>,
    onSelect: (Int) -> Unit,
) {
    Column {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = Paper)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { (days, text) ->
                val selected = days == value
                Text(
                    text,
                    Modifier
                        .background(
                            if (selected) ChipBg else Color.Transparent,
                            RoundedCornerShape(50),
                        )
                        .clickable { onSelect(days) }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (selected) Paper else Faint,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChoiceRow(
    label: String,
    value: String,
    options: List<Pair<String, String>>,
    onSelect: (String) -> Unit,
) {
    Column {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = Paper)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            options.forEach { (key, text) ->
                val selected = key == value
                Text(
                    text,
                    Modifier
                        .background(
                            if (selected) ChipBg else Color.Transparent,
                            RoundedCornerShape(50),
                        )
                        .clickable { onSelect(key) }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (selected) Paper else Faint,
                )
            }
        }
    }
}
