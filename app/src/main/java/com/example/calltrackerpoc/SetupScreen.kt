package com.example.calltrackerpoc

import android.Manifest
import android.content.Context
import android.os.Bundle
import android.os.Environment
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.calltrackerpoc.ui.theme.DialyncTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import android.content.Intent
import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.Switch
import com.example.calltrackerpoc.whatsapp.WhatsAppDebugActivity
import com.example.calltrackerpoc.whatsapp.WhatsAppTracking

/** The 4 per-phone readiness checks. Reuses the same checks the app already uses elsewhere. */
data class SetupStatus(
    val callLog: Boolean,
    val files: Boolean,
    val batteryExempt: Boolean,
    val folders: List<File>,
    /** The hand-picked folder as stored - set even when it no longer exists. */
    val customFolderPath: String? = null,
    /** The one folder the screen shows in automatic mode. Display only. */
    val activeFolder: File? = null,
    /** "Track WhatsApp calls" switch. */
    val whatsappTracking: Boolean = false,
    val notificationAccess: Boolean = false,
    /** Optional: only adds phone numbers to WhatsApp calls. Not part of [allGood]. */
    val contacts: Boolean = false,
) {
    val folderFound: Boolean get() = folders.isNotEmpty()

    /** A folder was picked by hand but isn't there any more (moved, renamed, deleted). */
    val customFolderMissing: Boolean
        get() = customFolderPath != null && folders.none { it.path == customFolderPath }

    val allGood: Boolean
        get() = callLog && files && batteryExempt && folderFound && (!whatsappTracking || notificationAccess)
}

/** Folder scan needs file access and touches the disk, so it runs on IO. */
suspend fun checkSetupStatus(context: Context): SetupStatus {
    val files = hasAllFilesAccess(context)
    val scan = if (files) withContext(Dispatchers.IO) {
        RecordingFinder.foldersFound(context) to RecordingFinder.activeFolder(context)
    } else emptyList<File>() to null
    return SetupStatus(
        callLog = hasCallLogPermission(context),
        files = files,
        batteryExempt = isIgnoringBatteryOptimizations(context),
        folders = scan.first,
        customFolderPath = ApiClient.getCustomRecordingFolder(context),
        activeFolder = scan.second,
        whatsappTracking = WhatsAppTracking.isEnabled(context),
        notificationAccess = WhatsAppTracking.hasNotificationAccess(context),
        contacts = WhatsAppTracking.hasContactsPermission(context),
    )
}

/** Separate activity so the main screen (and any manual sync running there) stays alive underneath. */
class SetupActivity : ComponentActivity() {

    // Bumped on every resume so statuses re-check after returning from Settings / dialogs.
    private val resumeTick = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            DialyncTheme {
                SetupScreen(resumeTick.intValue, onDone = { finish() })
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumeTick.intValue++
    }
}

@Composable
fun SetupScreen(resumeTick: Int, onDone: () -> Unit) {
    val context = LocalContext.current
    var status by remember { mutableStateOf<SetupStatus?>(null) }
    var recheck by remember { mutableIntStateOf(0) }

    val callLogLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { recheck++ }

    val legacyStorageLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { recheck++ }

    val contactsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { recheck++ }

    // Hidden debug log: tap the version text 7 times.
    var versionTaps by remember { mutableIntStateOf(0) }

    // Result of the last manual folder pick: confirmation, warning, or why it was refused.
    var folderMessage by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    // System folder picker. Only the path is kept: scanning stays File-based, so a
    // folder that doesn't map onto primary storage is refused and nothing is saved.
    val folderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val outcome = withContext(Dispatchers.IO) { RecordingFolderPicker.resolve(uri) }
            folderMessage = when (outcome) {
                is RecordingFolderPicker.Outcome.Ok -> {
                    ApiClient.setCustomRecordingFolder(context, outcome.folder.path)
                    if (outcome.recordingCount > 0)
                        "Found ${outcome.recordingCount} recordings in this folder."
                    else
                        "\u26a0\ufe0f Saved, but no recordings found in this folder yet. " +
                            "Check it is where your phone saves call recordings."
                }
                is RecordingFolderPicker.Outcome.Rejected -> "\u26a0\ufe0f ${outcome.message}"
            }
            recheck++
        }
    }

    LaunchedEffect(resumeTick, recheck) {
        // Access may have just been granted, or the system dropped the listener.
        WhatsAppTracking.ensureListenerBound(context)
        status = checkSetupStatus(context)
    }

    Scaffold { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .padding(16.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Phone setup", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(
                "Get every item green so calls and recordings sync from this phone.",
                style = MaterialTheme.typography.bodyMedium,
            )

            val s = status
            if (s == null) {
                Text("Checking…", style = MaterialTheme.typography.bodySmall)
            } else {
                SetupRow(
                    ok = s.callLog,
                    label = "Call-log permission",
                    actionLabel = "Allow call log access",
                    onAction = { callLogLauncher.launch(Manifest.permission.READ_CALL_LOG) },
                )
                SetupRow(
                    ok = s.files,
                    label = "File access (for recordings)",
                    actionLabel = "Allow file access",
                    onAction = {
                        requestFilesAccess(context) {
                            legacyStorageLauncher.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
                        }
                    },
                )
                SetupRow(
                    ok = s.batteryExempt,
                    label = "Battery optimization off",
                    actionLabel = "Allow running in background",
                    onAction = { requestIgnoreBatteryOptimizations(context) },
                )
                val rootPath = Environment.getExternalStorageDirectory().path + "/"
                val customPath = s.customFolderPath
                SetupRow(
                    ok = s.folderFound,
                    label = "Recording folder detected",
                    note = when {
                        customPath != null && !s.customFolderMissing ->
                            "Selected: " + customPath.removePrefix(rootPath)
                        s.activeFolder != null ->
                            "Automatic: " + s.activeFolder.path.removePrefix(rootPath)
                        !s.files -> "Needs file access first."
                        else -> "Turn on auto call recording in your dialer and make a test call."
                    },
                ) {
                    Text(
                        "Pick the folder where your phone saves call recordings.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (s.customFolderMissing) {
                        Text(
                            "\u26a0\ufe0f The folder you chose isn't there any more: " +
                                customPath.orEmpty().removePrefix(rootPath),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    folderMessage?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                folderMessage = null
                                folderPicker.launch(null)
                            },
                            enabled = s.files,
                        ) {
                            Text(if (customPath != null) "Change" else "Choose folder")
                        }
                        if (customPath != null) {
                            OutlinedButton(onClick = {
                                ApiClient.setCustomRecordingFolder(context, null)
                                folderMessage = "Back to automatic detection."
                                recheck++
                            }) { Text("Reset to automatic") }
                        }
                    }
                }

                WhatsAppCallsCard(
                    s,
                    onToggle = { on ->
                        WhatsAppTracking.setEnabled(context, on)
                        recheck++
                    },
                    onAllowAccess = { WhatsAppTracking.openNotificationAccessSettings(context) },
                    onOpenAppInfo = { WhatsAppTracking.openAppInfo(context) },
                    onAllowContacts = { contactsLauncher.launch(Manifest.permission.READ_CONTACTS) },
                )

                Text(
                    if (s.allGood) "✓ Setup complete" else "⚠️ Setup incomplete",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (s.allGood) OkGreen else MaterialTheme.colorScheme.error,
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { recheck++ }) { Text("Re-check") }
                Button(onClick = onDone) { Text("Back to calls") }
            }

            Text(
                "Version ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {
                    versionTaps++
                    if (versionTaps >= 7) {
                        versionTaps = 0
                        context.startActivity(Intent(context, WhatsAppDebugActivity::class.java))
                    }
                },
            )

            // Debug builds only: which backend this build talks to, so testers can
            // tell staging from production at a glance.
            if (BuildConfig.DEBUG) {
                Text(
                    "Server: " + (android.net.Uri.parse(BuildConfig.BASE_URL).host ?: BuildConfig.BASE_URL),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private val OkGreen = Color(0xFF2E7D32)

/** "Track WhatsApp calls" switch, notification access, and the optional contacts permission. */
@Composable
private fun WhatsAppCallsCard(
    s: SetupStatus,
    onToggle: (Boolean) -> Unit,
    onAllowAccess: () -> Unit,
    onOpenAppInfo: () -> Unit,
    onAllowContacts: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("WhatsApp calls", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Track WhatsApp calls", modifier = Modifier.weight(1f))
                Switch(checked = s.whatsappTracking, onCheckedChange = onToggle)
            }
            Text(
                "Dialync reads WhatsApp's call notifications to log your WhatsApp calls " +
                    "(name, time, duration, incoming / outgoing / missed). " +
                    "It never reads or stores your messages.",
                style = MaterialTheme.typography.bodySmall,
            )
            if (s.whatsappTracking) {
                StatusLine(ok = s.notificationAccess, label = "Notification access")
                if (!s.notificationAccess) {
                    Text(
                        "Needed to see WhatsApp calls. In the list that opens, turn on Dialync.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Button(onClick = onAllowAccess) { Text("Allow notification access") }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        Text(
                            "If Dialync is greyed out or says \"Restricted setting\": open App info, tap ⋮ " +
                                "(top right) → Allow restricted settings, then try again.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        OutlinedButton(onClick = onOpenAppInfo) { Text("Open app info") }
                    }
                }
                StatusLine(ok = s.contacts, label = "Contacts access (optional)", optional = true)
                if (!s.contacts) {
                    Text(
                        "Adds the phone number to WhatsApp calls with saved contacts. Without it, only the name is sent.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedButton(onClick = onAllowContacts) { Text("Allow contacts access") }
                }
            }
        }
    }
}

@Composable
private fun StatusLine(ok: Boolean, label: String, optional: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (ok) "✓" else if (optional) "–" else "✗",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = when {
                ok -> OkGreen
                optional -> MaterialTheme.colorScheme.onSurfaceVariant
                else -> MaterialTheme.colorScheme.error
            },
        )
        Spacer(Modifier.width(12.dp))
        Text(label, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun SetupRow(
    ok: Boolean,
    label: String,
    note: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    content: (@Composable () -> Unit)? = null,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (ok) "✓" else "✗",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = if (ok) OkGreen else MaterialTheme.colorScheme.error,
                )
                Spacer(Modifier.width(12.dp))
                Text(label, fontWeight = FontWeight.SemiBold)
            }
            if (note != null) {
                Text(note, style = MaterialTheme.typography.bodySmall)
            }
            if (!ok && actionLabel != null && onAction != null) {
                Button(onClick = onAction) { Text(actionLabel) }
            }
            content?.invoke()
        }
    }
}
