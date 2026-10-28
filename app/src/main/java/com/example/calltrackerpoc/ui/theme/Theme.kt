package com.example.calltrackerpoc.ui.theme

import android.app.Activity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

private val LocalStatusColors = staticCompositionLocalOf { LightStatusColors }
private val LocalSpacing = staticCompositionLocalOf { Spacing() }

/**
 * The tokens Material's own theme has no room for. Used as `Dialync.status.success`
 * / `Dialync.spacing.lg`, alongside the usual `MaterialTheme.colorScheme`.
 */
object Dialync {
    val status: StatusColors
        @Composable @ReadOnlyComposable get() = LocalStatusColors.current

    val spacing: Spacing
        @Composable @ReadOnlyComposable get() = LocalSpacing.current
}

/**
 * The app's theme. Replaces the generated CallTrackerPocTheme, which was never
 * actually applied — both activities wrapped their content in a bare
 * `MaterialTheme { }` and so rendered in stock M3 purple and Roboto.
 *
 * Material You / dynamic colour is deliberately absent: it would repaint the
 * brand blue with whatever the agent's wallpaper suggests, and the point of
 * this pass is that the phone looks like the dashboard.
 *
 * [darkTheme] is plumbed through but defaults to false everywhere for now. The
 * dark palette exists in Color.kt; it isn't offered until the screens have been
 * audited against it.
 */
@Composable
fun DialyncTheme(
    darkTheme: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colorScheme = if (darkTheme) DarkColors else LightColors
    val statusColors = if (darkTheme) DarkStatusColors else LightStatusColors

    // targetSdk 37 means edge-to-edge is enforced and the bars are transparent,
    // so Window.statusBarColor is a deprecated no-op: the content's own surface
    // shows through. All that's left to set is the icon tint.
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !darkTheme
                isAppearanceLightNavigationBars = !darkTheme
            }
        }
    }

    CompositionLocalProvider(
        LocalStatusColors provides statusColors,
        LocalSpacing provides Spacing(),
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = DialyncTypography,
            shapes = DialyncShapes,
            content = content,
        )
    }
}
