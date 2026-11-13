package com.example.calltrackerpoc

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * One-time notice telling the agent that call activity is collected.
 * Acknowledgement is stored per user in its own prefs file, so a disconnect
 * doesn't clear it, but a different agent on the same phone still sees it.
 */
object Consent {
    private const val PREFS = "consent"

    // Bump when the notice text changes materially: every agent then sees it once more.
    // v2 (1.3.0): WhatsApp call tracking added. v1 used the plain "acknowledged_" prefix.
    private const val VERSION = 2

    private fun key(context: Context): String =
        "acknowledged_v${VERSION}_" + (ApiClient.getUserId(context) ?: "device")

    fun isAcknowledged(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(key(context), false)

    fun acknowledge(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(key(context), true).apply()
    }
}

private const val CONSENT_TITLE = "Call activity is recorded"
private const val CONSENT_BODY =
    "This app is provided by Osaka Group for work use. It collects your call logs — phone number, " +
        "date, time, duration, and whether a call was incoming, outgoing, or missed — and, where " +
        "available on this phone, your call recordings, and sends them to the company’s systems. " +
        "If WhatsApp call tracking is on, it also collects your WhatsApp call details — contact name " +
        "(and number when it can be found), date, time, duration, and whether the call was incoming, " +
        "outgoing, or missed — by reading WhatsApp’s call notifications. It does not read, store, or " +
        "send your WhatsApp messages. " +
        "This information is used for work purposes such as quality, training, support, and " +
        "record-keeping, and is accessible only to authorised administrators. Please follow the law " +
        "and company policy when recording calls with others. By tapping ‘I understand’, you confirm " +
        "you’ve been informed that work calls made on this device may be recorded and monitored."

@Composable
fun ConsentScreen(onAcknowledged: () -> Unit) {
    Scaffold { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .padding(24.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                CONSENT_TITLE,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            Text(CONSENT_BODY, style = MaterialTheme.typography.bodyLarge)
            Button(onClick = onAcknowledged, modifier = Modifier.fillMaxWidth()) {
                Text("I understand")
            }
        }
    }
}
