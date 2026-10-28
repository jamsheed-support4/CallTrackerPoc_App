package com.example.calltrackerpoc.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.example.calltrackerpoc.ui.theme.DialyncTheme
import com.example.calltrackerpoc.ui.theme.PillShape

/**
 * A small pill reporting one piece of state. Replaces the bare "✓" / "✗" /
 * "⚠️" glyphs the screens used, which rendered in the system emoji font and so
 * ignored the app's type and colour entirely.
 *
 * Text sits on [StatusColor.onContainer] rather than the pastel itself, which
 * would not clear 4.5:1 on a light fill.
 */
@Composable
fun StatusChip(
    text: String,
    tone: StatusTone,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
) {
    val colors = tone.colors()
    Row(
        modifier = modifier
            .background(colors.container, PillShape)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (icon != null) {
            Icon(
                icon,
                contentDescription = null,
                tint = colors.onContainer,
                modifier = Modifier.size(14.dp),
            )
        }
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            color = colors.onContainer,
        )
    }
}

/**
 * Just the coloured dot, for places where a chip's label would repeat the row's
 * own text (the setup checklist, where the label already says what's checked).
 */
@Composable
fun StatusDot(
    tone: StatusTone,
    modifier: Modifier = Modifier,
    size: androidx.compose.ui.unit.Dp = 10.dp,
) {
    val colors = tone.colors()
    androidx.compose.foundation.layout.Box(
        modifier = modifier
            .size(size)
            .background(colors.color, PillShape),
    )
}

@Preview(showBackground = true, backgroundColor = 0xFFF7F8FC)
@Composable
private fun StatusChipPreview() {
    DialyncTheme {
        androidx.compose.foundation.layout.Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StatusChip("Synced", StatusTone.Success)
            StatusChip("No recording", StatusTone.Warning)
            StatusChip("Setup incomplete", StatusTone.Danger)
            StatusChip("Not answered", StatusTone.Neutral)
            StatusChip("Uploading", StatusTone.Info)
        }
    }
}
