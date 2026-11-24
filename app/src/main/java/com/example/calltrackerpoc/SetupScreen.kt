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
import androidx.compose.foundation.layout.height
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
import androidx.core.app.ActivityCompat
import com.example.calltrackerpoc.whatsapp.WhatsAppDebugActivity
import com.example.calltrackerpoc.whatsapp.WhatsAppRecordings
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
    /** Recommended: adds phone numbers to WhatsApp calls. Can be skipped; not part of [allGood]. */
    val contacts: Boolean = false,
    /** The agent tapped "Skip" on the contacts step. */
    val contactsSkipped: Boolean = false,
    /** "Record WhatsApp calls (Cube ACR)" switch. Optional, not part of [allGood]. */
    val waRecording: Boolean = false,
    /** Cube's folder used for WhatsApp recordings (picked, else automatic), if any. */
    val cubeFolder: File? = null,
    /** The hand-picked Cube folder as stored - set even when it no longer exists. */
    val cubeFolderCustomPath: String? = null,
    /** Cube WhatsApp recordings (whatsapp_ files) in [cubeFolder]. */
    val cubeWhatsAppFiles: Int = 0,
    /** 2+ WhatsApp recordings in 24 h had no notification call. */
    val notificationsSuspect: Boolean = false,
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
    val cubeFolder = if (files) withContext(Dispatchers.IO) { WhatsAppRecordings.folder(context) } else null
    val cubeCount = if (cubeFolder != null) withContext(Dispatchers.IO) {
        WhatsAppRecordings.whatsappFiles(cubeFolder).size
    } else 0
    val suspect = withContext(Dispatchers.IO) { WhatsAppRecordings.notificationsSuspect(context) }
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
        contactsSkipped = WhatsAppTracking.isContactsSkipped(context),
        waRecording = WhatsAppRecordings.isEnabled(context),
        cubeFolder = cubeFolder,
        cubeFolderCustomPath = WhatsAppRecordings.customFolderPath(context),
        cubeWhatsAppFiles = cubeCount,
        notificationsSuspect = suspect,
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

    val scope = rememberCoroutineScope()

    // Denied with "don't ask again": the system dialog no longer shows, only App info helps.
    var contactsBlocked by remember { mutableStateOf(false) }
    val contactsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val activity = context as? android.app.Activity
        contactsBlocked = !granted && activity != null &&
            !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.READ_CONTACTS)
        if (granted) WhatsAppTracking.setContactsSkipped(context, false)
        recheck++  // re-check also sends a heartbeat (contacts_permission)
    }

    // Contacts is the next step after the call log: asked right away (once), unless skipped.
    val callLogLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        recheck++
        if (granted && !WhatsAppTracking.hasContactsPermission(context) &&
            !WhatsAppTracking.isContactsSkipped(context) && WhatsAppTracking.takeContactsAutoAsk(context)
        ) {
            contactsLauncher.launch(Manifest.permission.READ_CONTACTS)
        }
    }

    val legacyStorageLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { recheck++ }

    // Hidden debug log: tap the version text 7 times.
    var versionTaps by remember { mutableIntStateOf(0) }

    // Result of the last manual folder pick: confirmation, warning, or why it was refused.
    var folderMessage by remember { mutableStateOf<String?>(null) }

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

    // Separate picker for Cube's WhatsApp recordings; the phone-call folder above is untouched.
    var cubeFolderMessage by remember { mutableStateOf<String?>(null) }
    val cubeFolderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val outcome = withContext(Dispatchers.IO) { RecordingFolderPicker.resolve(uri) }
            cubeFolderMessage = when (outcome) {
                is RecordingFolderPicker.Outcome.Ok -> {
                    WhatsAppRecordings.setCustomFolder(context, outcome.folder.path)
                    val n = withContext(Dispatchers.IO) { WhatsAppRecordings.whatsappFiles(outcome.folder).size }
                    if (n > 0) "Found $n WhatsApp recordings in this folder."
                    else "\u26a0\ufe0f Saved, but no Cube WhatsApp recordings (whatsapp_…) found in this folder yet."
                }
                is RecordingFolderPicker.Outcome.Rejected -> "\u26a0\ufe0f ${outcome.message}"
            }
            recheck++
        }
    }

    LaunchedEffect(resumeTick, recheck) {
        // Access may have just been granted, or the system dropped the listener.
        WhatsAppTracking.ensureListenerBound(context)
        val s = checkSetupStatus(context)
        status = s
        // Every resume (back from a permission dialog or Settings screen) and every
        // re-check: tell the server right away, so device_status on the dashboard is
        // current. Best effort; a failure is ignored.
        if (ApiClient.getToken(context) != null) scope.launch { ApiClient.heartbeat(context) }
        // Phones set up before contacts was a step: ask once when Setup opens.
        if (s.callLog && !s.contacts && !s.contactsSkipped && WhatsAppTracking.takeContactsAutoAsk(context)) {
            contactsLauncher.launch(Manifest.permission.READ_CONTACTS)
        }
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
                    ok = s.contacts,
                    optional = true,
                    label = "Contacts access (recommended)",
                    note = when {
                        s.contacts -> "Shows the customer's number on WhatsApp calls."
                        s.contactsSkipped -> "Skipped. WhatsApp calls with saved contacts will show \"No number\". " +
                            "You can allow it any time."
                        else -> "Shows the customer's number on WhatsApp calls. Without it, WhatsApp calls " +
                            "with saved contacts show \"No number\"."
                    },
                    actionLabel = "Allow contacts access",
                    onAction = { contactsLauncher.launch(Manifest.permission.READ_CONTACTS) },
                ) {
                    if (!s.contacts) {
                        if (contactsBlocked) {
                            Text(
                                "If no dialog appears: open App info → Permissions → Contacts → Allow.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (contactsBlocked) {
                                OutlinedButton(onClick = { WhatsAppTracking.openAppInfo(context) }) { Text("Open app info") }
                            }
                            if (!s.contactsSkipped) {
                                OutlinedButton(onClick = {
                                    WhatsAppTracking.setContactsSkipped(context, true)
                                    recheck++
                                }) { Text("Skip") }
                            }
                        }
                    }
                }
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
                    onRecordingToggle = { on ->
                        WhatsAppRecordings.setEnabled(context, on)
                        recheck++  // re-check also sends a heartbeat (whatsapp_recording)
                    },
                    cubeFolderMessage = cubeFolderMessage,
                    onChangeCubeFolder = {
                        cubeFolderMessage = null
                        cubeFolderPicker.launch(null)
                    },
                    onAutomaticCubeFolder = {
                        WhatsAppRecordings.setCustomFolder(context, null)
                        cubeFolderMessage = "Back to automatic detection."
                        recheck++
                    },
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

/** "Track WhatsApp calls" switch, notification access, and Cube ACR recording. */
@Composable
private fun WhatsAppCallsCard(
    s: SetupStatus,
    onToggle: (Boolean) -> Unit,
    onAllowAccess: () -> Unit,
    onOpenAppInfo: () -> Unit,
    onRecordingToggle: (Boolean) -> Unit,
    cubeFolderMessage: String?,
    onChangeCubeFolder: () -> Unit,
    onAutomaticCubeFolder: () -> Unit,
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
            }
            if (s.notificationsSuspect) {
                Text(
                    "\u26a0\ufe0f WhatsApp call notifications may be turned off — open WhatsApp → Settings → " +
                        "Notifications and turn on call notifications.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Record WhatsApp calls (Cube ACR)", modifier = Modifier.weight(1f))
                Switch(checked = s.waRecording, onCheckedChange = onRecordingToggle)
            }
            Text(
                "Needs the Cube ACR app with WhatsApp call recording turned on. " +
                    "Recordings are usually only your own voice.",
                style = MaterialTheme.typography.bodySmall,
            )
            if (s.waRecording) {
                CubeFolderSection(s, cubeFolderMessage, onChangeCubeFolder, onAutomaticCubeFolder)
            }
        }
    }
}

/** Where Cube's WhatsApp recordings are read from, how many there are, and how to change it. */
@Composable
private fun CubeFolderSection(
    s: SetupStatus,
    message: String?,
    onChange: () -> Unit,
    onAutomatic: () -> Unit,
) {
    if (!s.files) {
        Text("Needs file access first.", style = MaterialTheme.typography.bodySmall)
        return
    }
    val rootPath = Environment.getExternalStorageDirectory().path + "/"
    val custom = s.cubeFolderCustomPath
    val customInUse = custom != null && s.cubeFolder?.path == custom
    Text(
        when {
            s.cubeFolder == null -> "Cube ACR folder: not found"
            customInUse -> "Cube ACR folder: ${s.cubeFolder.path.removePrefix(rootPath)} (Selected)"
            else -> "Cube ACR folder: ${s.cubeFolder.path.removePrefix(rootPath)} (Automatic)"
        },
        style = MaterialTheme.typography.bodySmall,
    )
    if (custom != null && !customInUse) {
        Text(
            "\u26a0\ufe0f The folder you chose isn't there any more: " + custom.removePrefix(rootPath),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
    if (s.cubeFolder != null) {
        Text("${s.cubeWhatsAppFiles} WhatsApp recordings found", style = MaterialTheme.typography.bodySmall)
    }
    if (s.cubeFolder == null || s.cubeWhatsAppFiles == 0) {
        Text(
            "No Cube WhatsApp recordings found — check Cube ACR settings or choose the folder.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
    message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = onChange) { Text("Change folder") }
        if (custom != null) {
            OutlinedButton(onClick = onAutomatic) { Text("Use automatic") }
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
    /** Recommended, not required: "–" instead of a red ✗ while not done. */
    optional: Boolean = false,
    content: (@Composable () -> Unit)? = null,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (ok) "✓" else if (optional) "–" else "✗",
                    style = MaterialTheme.typography.titleLarge,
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
