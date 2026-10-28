package com.example.calltrackerpoc.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import com.example.calltrackerpoc.ui.theme.Dialync
import com.example.calltrackerpoc.ui.theme.StatusColor

/**
 * The state a chip, row or banner is reporting. Keeps the four brand status
 * hues behind a name that says what it means, so call sites read
 * `StatusTone.Warning` rather than naming a colour.
 */
enum class StatusTone {
    Success,
    Warning,
    Danger,
    Info,
    /** Nothing to report: falls back to the neutral surface tokens. */
    Neutral,
}

@Composable
@ReadOnlyComposable
fun StatusTone.colors(): StatusColor = when (this) {
    StatusTone.Success -> Dialync.status.success
    StatusTone.Warning -> Dialync.status.warning
    StatusTone.Danger -> Dialync.status.danger
    StatusTone.Info -> Dialync.status.info
    StatusTone.Neutral -> StatusColor(
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        container = MaterialTheme.colorScheme.surfaceVariant,
        onContainer = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
