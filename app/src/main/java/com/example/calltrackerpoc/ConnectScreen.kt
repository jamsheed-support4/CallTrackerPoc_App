package com.example.calltrackerpoc

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * Pairs this phone with an agent account using the connect code the admin handed
 * out. Replaces the old email + password login: the code is the only credential.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectScreen(onConnected: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var code by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var error by remember {
        // Set when the server rejected the token (401/403), from the UI or the
        // background worker: the admin disabled the agent, regenerated the code,
        // or connected the account on another phone.
        mutableStateOf(
            if (ApiClient.isDisconnectedByAdmin(context))
                "This phone was disconnected by your admin. Enter a new connect code to continue."
            else null
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineMedium)
        Text(
            "Enter the connect code from your admin to link this phone.",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 4.dp, bottom = 24.dp),
        )

        OutlinedTextField(
            value = code,
            // Codes are uppercase; typing lowercase shouldn't look like a mistake.
            // (The backend is forgiving about case and separators either way.)
            onValueChange = { code = it.uppercase() },
            label = { Text("Connect code") },
            placeholder = { Text("DIAL-XXXX-XXXX-XXXX") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Characters,
                imeAction = ImeAction.Done,
            ),
            modifier = Modifier.fillMaxWidth(),
        )

        if (error != null) {
            Spacer(Modifier.height(12.dp))
            Text(error!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }

        Spacer(Modifier.height(24.dp))

        Button(
            onClick = {
                error = null
                loading = true
                scope.launch {
                    val result = ApiClient.connect(context, code.trim())
                    loading = false
                    // connect() only succeeds for role "agent"; anything else saved nothing.
                    result.fold(
                        onSuccess = { onConnected() },
                        onFailure = {
                            error = when (it) {
                                is ApiClient.InvalidCodeException ->
                                    "Invalid or inactive connect code"
                                is ApiClient.TooManyAttemptsException ->
                                    "Too many attempts, try again in a few minutes"
                                is ApiClient.NotAgentException ->
                                    "This app is for agents. Admins use the dashboard."
                                else ->
                                    "Couldn't reach the server. Check your connection and tap Connect again."
                            }
                        },
                    )
                }
            },
            enabled = !loading && code.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (loading) "Connecting…" else "Connect")
        }

        // The backend sleeps when idle and can take up to ~60s to wake.
        if (loading) {
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
                Text(
                    "Connecting… the server may take a moment to wake up.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}
