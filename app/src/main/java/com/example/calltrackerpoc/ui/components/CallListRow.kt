package com.example.calltrackerpoc.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallMissed
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Call
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.example.calltrackerpoc.ui.theme.Dialync
import com.example.calltrackerpoc.ui.theme.DialyncTheme
import com.example.calltrackerpoc.ui.theme.PillShape

/**
 * How a call went, for the leading icon. Kept separate from CallLogReader's
 * `type` string so this component stays presentational: the screen maps the
 * domain value onto one of these.
 */
enum class CallDirection { Incoming, Outgoing, Missed, Rejected, Unknown }

private val CallDirection.icon: ImageVector
    get() = when (this) {
        CallDirection.Incoming -> Icons.AutoMirrored.Filled.CallReceived
        CallDirection.Outgoing -> Icons.AutoMirrored.Filled.CallMade
        CallDirection.Missed -> Icons.AutoMirrored.Filled.CallMissed
        CallDirection.Rejected -> Icons.Filled.Block
        CallDirection.Unknown -> Icons.Filled.Call
    }

private val CallDirection.tone: StatusTone
    get() = when (this) {
        CallDirection.Incoming -> StatusTone.Success
        CallDirection.Outgoing -> StatusTone.Info
        CallDirection.Missed, CallDirection.Rejected -> StatusTone.Danger
        CallDirection.Unknown -> StatusTone.Neutral
    }

/**
 * One call in the list. The old CallCard stacked four undifferentiated lines of
 * text, including a raw "SIM id: 1"; here the direction becomes a tinted icon,
 * the recording state becomes a chip, and the SIM moves into the meta line
 * where it stops competing with the contact name.
 */
@Composable
fun CallListRow(
    title: String,
    meta: String,
    direction: CallDirection,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    recordingLabel: String? = null,
    recordingTone: StatusTone = StatusTone.Neutral,
) {
    val dirColors = direction.tone.colors()

    DialyncCard(modifier = modifier, contentPadding = androidx.compose.foundation.layout.PaddingValues(14.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Dialync.spacing.md),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .background(dirColors.container, PillShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    direction.icon,
                    contentDescription = direction.name,
                    tint = dirColors.onContainer,
                    modifier = Modifier.size(18.dp),
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle != null) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    meta,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (recordingLabel != null) {
                    Box(modifier = Modifier.padding(top = 4.dp)) {
                        StatusChip(recordingLabel, recordingTone)
                    }
                }
            }
        }
    }
}

@Preview(showBackground = true, backgroundColor = 0xFFF7F8FC)
@Composable
private fun CallListRowPreview() {
    DialyncTheme {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CallListRow(
                title = "Priya Menon",
                subtitle = "+91 98470 11223",
                meta = "27 Oct, 03:14 PM  ·  1:22  ·  SIM 1",
                direction = CallDirection.Outgoing,
                recordingLabel = "Recording found",
                recordingTone = StatusTone.Success,
            )
            CallListRow(
                title = "+91 90000 55555",
                meta = "27 Oct, 02:02 PM  ·  0:48  ·  SIM 2",
                direction = CallDirection.Incoming,
                recordingLabel = "No recording found",
                recordingTone = StatusTone.Warning,
            )
            CallListRow(
                title = "Unknown",
                meta = "27 Oct, 01:10 PM  ·  0:00",
                direction = CallDirection.Missed,
                recordingLabel = "Not needed",
                recordingTone = StatusTone.Neutral,
            )
        }
    }
}
