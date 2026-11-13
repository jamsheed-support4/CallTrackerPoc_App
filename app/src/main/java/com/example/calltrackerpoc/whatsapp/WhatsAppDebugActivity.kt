package com.example.calltrackerpoc.whatsapp

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.calltrackerpoc.ui.theme.DialyncTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Hidden screen (tap the version on Setup 7 times): the last 200 raw WhatsApp
 * call notifications, exportable as text, for tuning [WhatsAppCallRules].
 */
class WhatsAppDebugActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { DialyncTheme { WhatsAppDebugScreen(onBack = { finish() }) } }
    }
}

private data class DebugSnapshot(
    val entries: List<WhatsAppDebugLog.Entry>,
    val active: Int,
    val queued: Int,
)

@Composable
private fun WhatsAppDebugScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    var snap by remember { mutableStateOf<DebugSnapshot?>(null) }

    LaunchedEffect(refresh) {
        snap = withContext(Dispatchers.IO) {
            DebugSnapshot(
                entries = WhatsAppDebugLog.entries(context).reversed(),  // newest first
                active = WhatsAppTracking.tracker(context).activeCount(),
                queued = WhatsAppStore.queue(context).size,
            )
        }
    }

    Scaffold { padding ->
        Column(
            Modifier.padding(padding).padding(16.dp).fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("WhatsApp call log (debug)", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            val s = snap
            Text(
                "Tracking: ${if (WhatsAppTracking.isEnabled(context)) "on" else "off"} · " +
                    "active: ${if (WhatsAppTracking.isActive(context)) "yes" else "no (not connected / no consent)"} · " +
                    "notification access: ${if (WhatsAppTracking.hasNotificationAccess(context)) "yes" else "no"} · " +
                    "listener connected: ${if (WhatsAppCallListener.connected) "yes" else "no"}" +
                    (s?.let { " · calls in progress: ${it.active} · waiting to send: ${it.queued}" } ?: ""),
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    val text = WhatsAppDebugLog.export(context)
                    val send = Intent(Intent.ACTION_SEND)
                        .setType("text/plain")
                        .putExtra(Intent.EXTRA_SUBJECT, "Dialync WhatsApp call log")
                        .putExtra(Intent.EXTRA_TEXT, text)
                    context.startActivity(Intent.createChooser(send, "Export log"))
                }) { Text("Export") }
                OutlinedButton(onClick = { refresh++ }) { Text("Refresh") }
                OutlinedButton(onClick = {
                    WhatsAppDebugLog.clear(context)
                    refresh++
                }) { Text("Clear") }
                OutlinedButton(onClick = onBack) { Text("Back") }
            }
            HorizontalDivider()
            if (s != null && s.entries.isEmpty()) {
                Text("No WhatsApp call notifications seen yet.", style = MaterialTheme.typography.bodySmall)
            }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(s?.entries.orEmpty()) { e -> DebugEntry(e) }
            }
        }
    }
}

@Composable
private fun DebugEntry(e: WhatsAppDebugLog.Entry) {
    Text(
        WhatsAppDebugLog.format(e),
        style = MaterialTheme.typography.bodySmall,
        fontFamily = FontFamily.Monospace,
    )
}
