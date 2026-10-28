package com.example.calltrackerpoc.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/**
 * Corner language from the dashboard: soft on containers, tighter on controls.
 * `extraLarge` is the bottom-sheet / hero-card radius; chips use [PillShape]
 * rather than a Shapes slot, since M3 resolves chip corners from `small`.
 */
val DialyncShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(12.dp),   // buttons, text fields
    large = RoundedCornerShape(16.dp),    // cards
    extraLarge = RoundedCornerShape(24.dp),
)

val PillShape = RoundedCornerShape(percent = 50)
