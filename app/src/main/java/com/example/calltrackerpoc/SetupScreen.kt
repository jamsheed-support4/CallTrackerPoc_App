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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** The 4 per-phone readiness checks. Reuses the same checks the app already uses elsewhere. */
data class SetupStatus(
    val callLog: Boolean,
    val files: Boolean,
    val batteryExempt: Boolean,
    val folders: List<File>,
) {
    val folderFound: Boolean get() = folders.isNotEmpty()
    val allGood: Boolean get() = callLog && files && batteryExempt && folderFound
}

/** Folder scan needs file access and touches the disk, so it runs on IO. */
suspend fun checkSetupStatus(context: Context): SetupStatus {
    val files = hasAllFilesAccess(context)
    val folders = if (files) withContext(Dispatchers.IO) { RecordingFinder.foldersFound() } else emptyList()
    return SetupStatus(
        callLog = hasCallLogPermission(context),
        files = files,
        batteryExempt = isIgnoringBatteryOptimizations(context),
        folders = folders,
    )
}

/** Separate activity so the main screen (and any manual sync running there) stays alive underneath. */
class SetupActivity : ComponentActivity() {

    // Bumped on every resume so statuses re-check after returning from Settings / dialogs.
    private val resumeTick = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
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

    LaunchedEffect(resumeTick, recheck) {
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
                SetupRow(
                    ok = s.folderFound,
                    label = "Recording folder detected",
                    note = when {
                        s.folderFound -> s.folders.joinToString { it.path.removePrefix(rootPath) }
                        !s.files -> "Needs file access first."
                        else -> "Turn on auto call recording in your dialer and make a test call."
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
        }
    }
}

private val OkGreen = Color(0xFF2E7D32)

@Composable
private fun SetupRow(
    ok: Boolean,
    label: String,
    note: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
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
        }
    }
}
