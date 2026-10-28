package com.example.calltrackerpoc.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.example.calltrackerpoc.ui.theme.Dialync
import com.example.calltrackerpoc.ui.theme.DialyncTheme

enum class ButtonVariant {
    /** The one obvious action on a screen. Brand blue fill. */
    Primary,
    /** Secondary actions that still need an edge. Outlined. */
    Secondary,
    /** Low-emphasis actions. No container. */
    Tertiary,
    /** Logging out, disconnecting, anything the agent can't undo. */
    Destructive,
}

/**
 * The app's button. Takes a [loading] flag because every button in the app that
 * does network work had hand-rolled it: Connect swapped its label to
 * "Connecting…" while a separate spinner row appeared underneath, and Sync
 * swapped to "Syncing…". Here the label stays put and the spinner replaces the
 * icon slot, so the button doesn't resize mid-tap.
 */
@Composable
fun DialyncButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    variant: ButtonVariant = ButtonVariant.Primary,
    enabled: Boolean = true,
    loading: Boolean = false,
    icon: ImageVector? = null,
) {
    // A loading button must not fire again, whatever the caller passed.
    val clickable = enabled && !loading
    val content: @Composable () -> Unit = {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dialync.spacing.sm),
        ) {
            when {
                loading -> CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = LocalContentColor.current,
                )
                icon != null -> Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
            }
            Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }

    when (variant) {
        ButtonVariant.Primary -> Button(
            onClick = onClick,
            modifier = modifier,
            enabled = clickable,
            shape = MaterialTheme.shapes.medium,
            contentPadding = ButtonDefaults.ContentPadding,
        ) { content() }

        ButtonVariant.Secondary -> OutlinedButton(
            onClick = onClick,
            modifier = modifier,
            enabled = clickable,
            shape = MaterialTheme.shapes.medium,
        ) { content() }

        ButtonVariant.Tertiary -> TextButton(
            onClick = onClick,
            modifier = modifier,
            enabled = clickable,
            shape = MaterialTheme.shapes.medium,
        ) { content() }

        ButtonVariant.Destructive -> Button(
            onClick = onClick,
            modifier = modifier,
            enabled = clickable,
            shape = MaterialTheme.shapes.medium,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            ),
        ) { content() }
    }
}

@Preview(showBackground = true, backgroundColor = 0xFFF7F8FC)
@Composable
private fun DialyncButtonPreview() {
    DialyncTheme {
        androidx.compose.foundation.layout.Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DialyncButton("Connect", {})
            DialyncButton("Connecting", {}, loading = true)
            DialyncButton("Choose folder", {}, variant = ButtonVariant.Secondary)
            DialyncButton("Re-check", {}, variant = ButtonVariant.Tertiary)
            DialyncButton("Log out", {}, variant = ButtonVariant.Destructive)
            DialyncButton("Sync", {}, enabled = false)
        }
    }
}
