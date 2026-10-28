package com.example.calltrackerpoc.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.example.calltrackerpoc.ui.theme.Dialync
import com.example.calltrackerpoc.ui.theme.DialyncTheme
import com.example.calltrackerpoc.ui.theme.PillShape

/**
 * An inline message about the state of the app, optionally tappable.
 *
 * This is what the home screen's "Setup incomplete" prompt should have been:
 * that was a full-width button filled with `colorScheme.error`, which reads as
 * a destructive action rather than as a warning to act on.
 */
@Composable
fun BannerAlert(
    title: String,
    tone: StatusTone,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    icon: ImageVector? = null,
    onClick: (() -> Unit)? = null,
) {
    val colors = tone.colors()
    val resolvedIcon = icon ?: when (tone) {
        StatusTone.Success -> Icons.Filled.CheckCircle
        StatusTone.Warning -> Icons.Filled.WarningAmber
        StatusTone.Danger -> Icons.Filled.ErrorOutline
        StatusTone.Info, StatusTone.Neutral -> Icons.Filled.Info
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.container, MaterialTheme.shapes.large)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(Dialync.spacing.lg),
        horizontalArrangement = Arrangement.spacedBy(Dialync.spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            resolvedIcon,
            contentDescription = null,
            tint = colors.onContainer,
            modifier = Modifier.size(20.dp),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                color = colors.onContainer,
            )
            if (supporting != null) {
                Text(
                    supporting,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onContainer,
                )
            }
        }
    }
}

/** A section title above a group of rows. */
@Composable
fun SectionHeader(
    text: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = Dialync.spacing.sm, bottom = Dialync.spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        trailing?.invoke()
    }
}

/** Shown in place of a list that has nothing in it yet. */
@Composable
fun EmptyState(
    title: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    icon: ImageVector? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Dialync.spacing.xl, vertical = Dialync.spacing.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Dialync.spacing.sm),
    ) {
        if (icon != null) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .background(MaterialTheme.colorScheme.surfaceVariant, PillShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(26.dp),
                )
            }
        }
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        if (supporting != null) {
            Text(
                supporting,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Preview(showBackground = true, backgroundColor = 0xFFF7F8FC)
@Composable
private fun FeedbackPreview() {
    DialyncTheme {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BannerAlert(
                "Setup incomplete",
                StatusTone.Warning,
                supporting = "Two items still need your attention before calls sync.",
                onClick = {},
            )
            BannerAlert("All set", StatusTone.Success, supporting = "Calls sync every 15 minutes.")
            SectionHeader("Today")
            EmptyState(
                "No calls yet",
                supporting = "Calls made on this phone will appear here once they sync.",
                icon = Icons.Filled.Info,
            )
        }
    }
}
