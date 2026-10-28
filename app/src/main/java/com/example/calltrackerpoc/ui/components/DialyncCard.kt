package com.example.calltrackerpoc.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.Composable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.unit.dp
import com.example.calltrackerpoc.ui.theme.Dialync

/**
 * The single card decision for the app: white surface, 16dp radius, a hairline
 * border instead of a shadow. M3's default elevated card drops a shadow that
 * muddies a tinted background, and the dashboard uses borders throughout.
 */
@Composable
fun DialyncCard(
    modifier: Modifier = Modifier,
    tone: StatusTone = StatusTone.Neutral,
    tinted: Boolean = false,
    contentPadding: androidx.compose.foundation.layout.PaddingValues =
        androidx.compose.foundation.layout.PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val toneColors = tone.colors()
    // A tinted card is for a card that is itself the message (a warning, a
    // success summary); an untinted one is a plain container.
    val container =
        if (tinted) toneColors.container else MaterialTheme.colorScheme.surface
    val border =
        if (tinted) Color.Transparent else MaterialTheme.colorScheme.outlineVariant

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = container),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(1.dp, border),
    ) {
        Column(
            modifier = Modifier.padding(contentPadding),
            verticalArrangement = Arrangement.spacedBy(Dialync.spacing.sm),
            content = content,
        )
    }
}
