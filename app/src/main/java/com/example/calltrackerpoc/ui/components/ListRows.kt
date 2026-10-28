package com.example.calltrackerpoc.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.example.calltrackerpoc.ui.theme.Dialync
import com.example.calltrackerpoc.ui.theme.DialyncTheme
import com.example.calltrackerpoc.ui.theme.PillShape

/**
 * A readiness item: leading state icon, title, supporting line, and whatever
 * the row needs to offer to fix itself. Generalises the private SetupRow in
 * SetupScreen.kt, which painted its own green and used text glyphs for state.
 */
@Composable
fun ChecklistRow(
    title: String,
    ok: Boolean,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val tone = if (ok) StatusTone.Success else StatusTone.Danger
    val colors = tone.colors()

    DialyncCard(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Dialync.spacing.md),
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .background(colors.container, PillShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (ok) Icons.Filled.CheckCircle else Icons.Filled.ErrorOutline,
                    contentDescription = if (ok) "Ready" else "Needs attention",
                    tint = colors.onContainer,
                    modifier = Modifier.size(18.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(Dialync.spacing.xs),
            ) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                if (supporting != null) {
                    Text(
                        supporting,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                content?.invoke(this)
            }
        }
    }
}

/**
 * A tappable settings-style row: icon, title, optional value, trailing chevron.
 * Used for navigation into another screen rather than for reporting state.
 */
@Composable
fun SettingRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    icon: ImageVector? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = Dialync.spacing.lg, vertical = Dialync.spacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dialync.spacing.md),
    ) {
        if (icon != null) {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (supporting != null) {
                Text(
                    supporting,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (trailing != null) {
            trailing()
        } else {
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Preview(showBackground = true, backgroundColor = 0xFFF7F8FC)
@Composable
private fun RowsPreview() {
    DialyncTheme {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ChecklistRow("Call-log permission", ok = true, supporting = "Granted")
            ChecklistRow(
                "Recording folder detected",
                ok = false,
                supporting = "Needs file access first.",
            )
            SettingRow("Phone setup", {}, supporting = "3 of 4 ready")
        }
    }
}
