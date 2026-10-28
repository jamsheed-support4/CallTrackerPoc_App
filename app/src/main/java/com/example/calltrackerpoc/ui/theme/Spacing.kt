package com.example.calltrackerpoc.ui.theme

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The spacing scale, so call sites stop typing raw dp literals. Carried on a
 * CompositionLocal (see [Dialync]) purely for consistency with the colour
 * tokens — the values themselves never change at runtime.
 */
data class Spacing(
    val xs: Dp = 4.dp,
    val sm: Dp = 8.dp,
    val md: Dp = 12.dp,
    val lg: Dp = 16.dp,
    val xl: Dp = 24.dp,
    val xxl: Dp = 32.dp,
    /** Gutter between a screen's content and the display edge. */
    val screen: Dp = 16.dp,
)
