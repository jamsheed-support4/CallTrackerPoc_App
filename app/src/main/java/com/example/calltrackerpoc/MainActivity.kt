package com.example.calltrackerpoc

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.ui.Alignment
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.calltrackerpoc.ui.theme.DialyncTheme
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.collectAsState
import com.example.calltrackerpoc.whatsapp.WhatsAppSync
import com.example.calltrackerpoc.whatsapp.WhatsAppStore
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.Color
import com.example.calltrackerpoc.whatsapp.WhatsAppTracking

class MainActivity : ComponentActivity() {

    // Bumped every time the app comes back to the screen (e.g. after granting
    // file access in Settings), so the list reloads.
    private val resumeTick = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            DialyncTheme {
                // An existing token (from a connect, or from an older email+password
                // login) counts as connected: nobody is forced to re-pair.
                var loggedIn by remember {
                    mutableStateOf(ApiClient.getToken(this@MainActivity) != null)
                }
                // A 401/403 anywhere clears the token; drop to Connect. In the background
                // worker that leaves a stored flag, picked up on the next resume.
                val sessionExpired by ApiClient.sessionExpired.collectAsState()
                LaunchedEffect(sessionExpired, resumeTick.intValue) {
                    if (ApiClient.getToken(this@MainActivity) == null) loggedIn = false
                }
                // On open / back to foreground: heartbeat right away, so an admin
                // disconnect shows up now instead of at the next background sync.
                // Runs off the main thread (heartbeat switches to IO), no spinner.
                // A 401/403 clears the token and bumps sessionExpired, which drops
                // to ConnectScreen via the effect above; network errors are ignored.
                LaunchedEffect(resumeTick.intValue) {
                    // Tick 0 is pre-onResume; onResume always follows and bumps it,
                    // so skip it to avoid two heartbeats on a cold start.
                    if (resumeTick.intValue == 0) return@LaunchedEffect
                    if (ApiClient.getToken(applicationContext) != null) {
                        ApiClient.heartbeat(applicationContext)
                    }
                    // Notification access granted but the listener got dropped: rebind.
                    WhatsAppTracking.ensureListenerBound(applicationContext)
                }
                // One-time consent notice, re-checked on each connect (stored per user).
                var consented by remember(loggedIn) {
                    mutableStateOf(Consent.isAcknowledged(this@MainActivity))
                }
                // Schedule background sync once per connect, not on every recomposition,
                // and only after the agent has seen the consent notice.
                // (WorkManager's KEEP policy leaves already-scheduled work untouched.)
                LaunchedEffect(loggedIn, consented) {
                    if (loggedIn && consented) SyncScheduler.start(applicationContext)
                }
                if (loggedIn && !consented) {
                    ConsentScreen(onAcknowledged = {
                        Consent.acknowledge(applicationContext)
                        consented = true
                    })
                } else if (loggedIn) {
                    // No way to disconnect from the app: only the admin can, and the
                    // server's 401/403 then drops this screen back to Connect.
                    PocScreen(resumeTick.intValue)
                } else {
                    ConnectScreen(onConnected = { loggedIn = true })
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumeTick.intValue++
    }
}

data class CallRow(val call: CallEntry, val recording: File?)

@Composable
fun PocScreen(resumeTick: Int) {
    val context = LocalContext.current

    var hasCallLog by remember { mutableStateOf(hasCallLogPermission(context)) }
    var hasFiles by remember { mutableStateOf(hasAllFilesAccess(context)) }
    var rows by remember { mutableStateOf(emptyList<CallRow>()) }
    var manualRefresh by remember { mutableIntStateOf(0) }
    var setupStatus by remember { mutableStateOf<SetupStatus?>(null) }
    // WhatsApp calls (last 7 days + anything still queued), shown mixed into the list.
    var waRows by remember { mutableStateOf(emptyList<WhatsAppStore.HistoryEntry>()) }
    var waRefresh by remember { mutableIntStateOf(0) }

    // Independent of call-log permission: WhatsApp calls come from our own store.
    LaunchedEffect(resumeTick, manualRefresh, waRefresh) {
        waRows = withContext(Dispatchers.IO) { WhatsAppStore.recent(context) }
    }

    // Re-check permissions + setup checklist whenever the app comes back to the
    // foreground (including returning from the Setup screen).
    LaunchedEffect(resumeTick) {
        hasCallLog = hasCallLogPermission(context)
        hasFiles = hasAllFilesAccess(context)
        setupStatus = checkSetupStatus(context)
    }

    // Load calls + match recordings (off the main thread).
    LaunchedEffect(resumeTick, hasCallLog, hasFiles, manualRefresh) {
        if (!hasCallLog) {
            rows = emptyList()   // don't keep showing calls once permission is gone
            return@LaunchedEffect
        }
        val loadedRows = try {
            withContext(Dispatchers.IO) {
                val calls = CallLogReader.read(context)
                val files = if (hasFiles) RecordingFinder.listRecordings(context) else emptyList()
                calls.map { CallRow(it, RecordingFinder.match(it, files)) }
            }
        } catch (e: SecurityException) {
            // Permission revoked after the check: fall back to the "Allow call log access" state.
            hasCallLog = false
            rows = emptyList()
            return@LaunchedEffect
        }
        rows = loadedRows
    }

    Scaffold { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .padding(16.dp)
                .fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.app_name),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
            }

            // Permissions + battery + folder checks live on the Setup screen; this button
            // is the way in, and shouts while anything is missing.
            val setup = setupStatus
            val openSetup = { context.startActivity(Intent(context, SetupActivity::class.java)) }
            if (setup != null && setup.allGood) {
                OutlinedButton(onClick = openSetup, modifier = Modifier.fillMaxWidth()) {
                    Text("✓ Setup complete")
                }
            } else {
                Button(
                    onClick = openSetup,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    Text("⚠️ Setup incomplete — tap to finish", fontWeight = FontWeight.SemiBold)
                }
                if (!hasCallLog) {
                    Text(
                        "This phone isn't ready yet. Open Setup and get every item green to start tracking calls.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            BackgroundSetupSection()

            var syncMsg by remember { mutableStateOf<String?>(null) }
            var isSyncing by remember { mutableStateOf(false) }
            val scope = rememberCoroutineScope()

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { manualRefresh++ }) { Text("Refresh") }

                // Needs call-log permission, and only one sync at a time.
                Button(enabled = hasCallLog && !isSyncing, onClick = {
                    syncMsg = "Syncing…"
                    isSyncing = true
                    // Runs on the main thread; slow local work (call log, folder scan)
                    // is pushed to IO below, network calls already switch to IO.
                    scope.launch {
                        try {
                            val userId = ApiClient.getUserId(context)
                            if (userId == null) { syncMsg = "Not logged in"; return@launch }

                            // make sure the device is registered
                            var deviceId = ApiClient.getDeviceId(context)
                            if (deviceId == null) {
                                val reg = ApiClient.registerDevice(
                                    context,
                                    brand = android.os.Build.MANUFACTURER,
                                    model = android.os.Build.MODEL,
                                    androidVersion = android.os.Build.VERSION.RELEASE,
                                )
                                reg.fold(
                                    onSuccess = { deviceId = it },
                                    onFailure = { syncMsg = "Register failed: ${it.message}"; return@launch },
                                )
                            }

                            // WhatsApp calls first: their queue doesn't depend on the
                            // call-log baseline below, which can end this sync early.
                            val waResult = WhatsAppSync.syncPending(context, deviceId!!, userId)
                            if (waResult.exceptionOrNull() is ApiClient.UnauthorizedException) {
                                syncMsg = null  // token cleared; the screen switches to Connect
                                return@launch
                            }
                            val waSent = waResult.getOrDefault(0)
                            val waNote = if (waSent > 0) " · $waSent WhatsApp calls" else ""

                            // No marker yet: resume from the server's time, or start from now.
                            // Must finish before any sync; nothing syncs until it succeeds.
                            when (CallSync.ensureBaseline(context)) {
                                CallSync.Baseline.NotReadable -> {
                                    hasCallLog = hasCallLogPermission(context)
                                    syncMsg = "Can't read the call log yet — nothing synced. Check call log permission."
                                    return@launch
                                }
                                is CallSync.Baseline.JustSet -> {
                                    syncMsg = "Sync started — only calls from now on will be sent ✓"
                                    return@launch
                                }
                                is CallSync.Baseline.Resumed -> Unit  // sync the backlog now
                                CallSync.Baseline.Exists -> Unit
                            }

                            // Syncs every new call page by page (oldest _ID first); the
                            // watermark advances after each successful page.
                            val devId: String = deviceId!!
                            var uploaded = 0
                            val result = CallSync.syncPending(context, devId, userId) { callsToSend, needIds ->
                                syncMsg = "Synced ${callsToSend.size} calls, uploading ${needIds.size} recordings…"
                                val files = withContext(Dispatchers.IO) { RecordingFinder.listRecordings(context) }
                                for (call in callsToSend) {
                                    if (call.id.toString() !in needIds) continue
                                    val recFile = withContext(Dispatchers.IO) { RecordingFinder.match(call, files) } ?: continue
                                    val up = ApiClient.uploadRecording(context, devId, call.id.toString(), recFile)
                                    if (up.isSuccess) uploaded++
                                }
                            }

                            // Safety net: retry recordings the server still lacks.
                            // Never throws; doesn't affect the watermark.
                            val retry = CallSync.retryPendingRecordings(context, devId)
                            uploaded += retry.uploaded

                            result.fold(
                                onSuccess = { total ->
                                    syncMsg = if (total == 0 && uploaded == 0 && waSent == 0) "Up to date — no new calls ✓"
                                    else "Synced $total calls, uploaded $uploaded recordings$waNote ✓"
                                },
                                onFailure = {
                                    if (it is ApiClient.UnauthorizedException) {
                                        // Token already cleared; the screen switches to Connect.
                                        syncMsg = null
                                    } else if (it is SecurityException) {
                                        // Permission revoked since the button was enabled.
                                        hasCallLog = false
                                        syncMsg = "Call log permission needed"
                                    } else {
                                        syncMsg = "Sync failed: ${it.message}"
                                    }
                                },
                            )
                        } finally {
                            isSyncing = false
                            waRefresh++  // WhatsApp rows: "waiting to upload" -> "uploaded"
                        }
                    }
                }) { Text(if (isSyncing) "Syncing…" else "Sync") }
            }

            if (syncMsg != null) {
                Text(syncMsg!!, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
            }

            Spacer(Modifier.height(4.dp))

            // Phone calls exactly as before, with WhatsApp calls slotted in by time.
            val listItems = remember(rows, waRows) {
                (rows.map { CallListItem.Phone(it) } + waRows.map { CallListItem.WhatsApp(it) })
                    .sortedByDescending { it.startedAt }
            }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(listItems, key = { it.key }) { item ->
                    when (item) {
                        is CallListItem.Phone -> CallCard(item.row)
                        is CallListItem.WhatsApp -> WhatsAppCallCard(item.entry)
                    }
                }
            }
        }
    }
}

@Composable
fun CallCard(row: CallRow) {
    val c = row.call
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(c.name ?: c.number, fontWeight = FontWeight.SemiBold)
            if (c.name != null) {
                Text(c.number, style = MaterialTheme.typography.bodySmall)
            }
            Text(
                "${c.type} · ${formatTime(c.startedAt)} · ${formatDuration(c.durationSec)}",
                style = MaterialTheme.typography.bodyMedium,
            )
            val recordingText = when {
                c.durationSec == 0L -> "Recording: not needed (not answered)"
                row.recording != null -> "Recording: ${row.recording.name}"
                else -> "Recording: not found"
            }
            Text(
                recordingText,
                style = MaterialTheme.typography.bodySmall,
                color = if (row.recording != null) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "SIM id: ${c.simId ?: "unknown"}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** One row of the calls list: a CallLog call or a WhatsApp call. */
sealed interface CallListItem {
    val startedAt: Long
    val key: String

    data class Phone(val row: CallRow) : CallListItem {
        override val startedAt get() = row.call.startedAt
        override val key get() = "phone:${row.call.id}"
    }

    data class WhatsApp(val entry: WhatsAppStore.HistoryEntry) : CallListItem {
        override val startedAt get() = entry.call.startedAt
        override val key get() = "wa:${entry.call.clientKey}"
    }
}

private val WhatsAppGreen = Color(0xFF25D366)

/** Same layout as [CallCard], with a WhatsApp badge instead of the recording / SIM lines. */
@Composable
fun WhatsAppCallCard(entry: WhatsAppStore.HistoryEntry) {
    val c = entry.call
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(c.contact, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f, fill = false))
                Spacer(Modifier.width(6.dp))
                WhatsAppBadge()
            }
            if (c.phone != null && c.phone != c.contact) {
                Text(c.phone, style = MaterialTheme.typography.bodySmall)
            }
            Text(
                "${c.direction.replaceFirstChar { it.uppercase() }} · ${formatTime(c.startedAt)} · ${formatDuration(c.durationSec)}",
                style = MaterialTheme.typography.bodyMedium,
            )
            val recording = when (entry.recording) {
                WhatsAppStore.RECORDING_UPLOADED -> " · recording uploaded"
                WhatsAppStore.RECORDING_PENDING -> " · recording pending"
                else -> ""
            }
            Text(
                (if (entry.uploaded) "WhatsApp call · synced" else "WhatsApp call · waiting to sync") + recording,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Small green call badge marking a WhatsApp call (a generic icon, not WhatsApp's logo). */
@Composable
private fun WhatsAppBadge() {
    Box(
        modifier = Modifier
            .size(18.dp)
            .background(WhatsAppGreen, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Filled.Call,
            contentDescription = "WhatsApp call",
            tint = Color.White,
            modifier = Modifier.size(11.dp),
        )
    }
}

// ---------- helpers ----------

fun hasCallLogPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG) ==
            PackageManager.PERMISSION_GRANTED

fun hasAllFilesAccess(context: Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Environment.isExternalStorageManager()
    } else {
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
    }

/** Android 11+ needs "All files access" from Settings; older versions use a normal permission popup. */
fun requestFilesAccess(context: Context, requestLegacy: () -> Unit) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        try {
            context.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:${context.packageName}"),
                )
            )
        } catch (e: Exception) {
            context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
        }
    } else {
        requestLegacy()
    }
}

fun formatTime(millis: Long): String =
    SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault()).format(Date(millis))

fun formatDuration(sec: Long): String = "%d:%02d".format(sec / 60, sec % 60)