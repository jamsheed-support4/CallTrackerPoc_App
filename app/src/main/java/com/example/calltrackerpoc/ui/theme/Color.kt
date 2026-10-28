package com.example.calltrackerpoc.ui.theme

import androidx.compose.ui.graphics.Color

/*
 * Brand palette, shared with the Dialync web dashboard.
 *
 * Raw values stay private to this file: screens and components never name a
 * colour directly, they go through MaterialTheme.colorScheme (for the usual
 * surface/primary slots) or Dialync.status (for the four status hues, which M3
 * has no slots for). That way a brand tweak is a one-file change.
 */

// ---------- brand ----------

private val BrandBlue = Color(0xFF5E81F4)        // primary, as on the dashboard
private val BrandBlueDark = Color(0xFF2E4FBF)    // primary that has to pass as text on light
private val BrandBlueTint = Color(0xFFE8EDFE)    // primary container / selected rows

// The four dashboard status hues. These are deliberately pastel: they read well
// as fills and indicators, but not as text on white, which is why each status
// below carries a separate readable `onContainer`.
private val StatusGreen = Color(0xFF7CE7AC)
private val StatusYellow = Color(0xFFF4BE5E)
private val StatusRed = Color(0xFFFF808B)
private val StatusPurple = Color(0xFF9698D6)

// ---------- light neutrals ----------

private val Surface = Color(0xFFFFFFFF)
private val SurfaceDim = Color(0xFFF7F8FC)       // app background, matches windowBackground
private val SurfaceVariant = Color(0xFFF0F2F8)
private val Outline = Color(0xFFDFE3EE)
private val OutlineSoft = Color(0xFFEDEFF5)
private val InkStrong = Color(0xFF1A1D29)
private val InkMuted = Color(0xFF646B82)

// ---------- dark neutrals ----------
// Defined so the token layer is complete, but dark mode is not wired up yet:
// DialyncTheme forces light until the screens have been through a dark audit.

private val DarkSurface = Color(0xFF151823)
private val DarkSurfaceDim = Color(0xFF0E111A)
private val DarkSurfaceVariant = Color(0xFF212636)
private val DarkOutline = Color(0xFF333A4F)
private val DarkOutlineSoft = Color(0xFF262C3C)
private val DarkInkStrong = Color(0xFFECEEF5)
private val DarkInkMuted = Color(0xFF9AA2BA)

/**
 * One status hue, in the three forms a UI actually needs:
 * [color] for indicators and icon fills, [container] for chip and banner
 * backgrounds, [onContainer] for text sitting on that container.
 */
data class StatusColor(
    val color: Color,
    val container: Color,
    val onContainer: Color,
)

/**
 * The status palette, carried beside [androidx.compose.material3.ColorScheme],
 * which only has one `error` slot and so can't express four states.
 */
data class StatusColors(
    val success: StatusColor,
    val warning: StatusColor,
    val danger: StatusColor,
    val info: StatusColor,
)

internal val LightStatusColors = StatusColors(
    success = StatusColor(StatusGreen, Color(0xFFE8FBF0), Color(0xFF136B41)),
    warning = StatusColor(StatusYellow, Color(0xFFFEF5E6), Color(0xFF855307)),
    danger = StatusColor(StatusRed, Color(0xFFFFECEE), Color(0xFF9E2130)),
    info = StatusColor(StatusPurple, Color(0xFFEFEFFA), Color(0xFF454796)),
)

internal val DarkStatusColors = StatusColors(
    success = StatusColor(StatusGreen, Color(0xFF14301F), StatusGreen),
    warning = StatusColor(StatusYellow, Color(0xFF342611), StatusYellow),
    danger = StatusColor(StatusRed, Color(0xFF3A1A1F), StatusRed),
    info = StatusColor(StatusPurple, Color(0xFF232444), StatusPurple),
)

// ---------- Material colour schemes ----------

internal val LightColors = androidx.compose.material3.lightColorScheme(
    primary = BrandBlue,
    onPrimary = Color.White,
    primaryContainer = BrandBlueTint,
    onPrimaryContainer = BrandBlueDark,

    // Secondary is the brand purple: used for informational accents, not actions.
    secondary = StatusPurple,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFEFEFFA),
    onSecondaryContainer = Color(0xFF454796),

    tertiary = StatusGreen,
    onTertiary = Color(0xFF0C3D24),
    tertiaryContainer = Color(0xFFE8FBF0),
    onTertiaryContainer = Color(0xFF136B41),

    background = SurfaceDim,
    onBackground = InkStrong,
    surface = Surface,
    onSurface = InkStrong,
    surfaceVariant = SurfaceVariant,
    onSurfaceVariant = InkMuted,
    surfaceContainerLowest = Surface,
    surfaceContainerLow = Color(0xFFFBFCFE),
    surfaceContainer = SurfaceDim,
    surfaceContainerHigh = SurfaceVariant,
    surfaceContainerHighest = Color(0xFFE9ECF4),

    outline = Outline,
    outlineVariant = OutlineSoft,

    // Brand red is too light to carry error text on white, so `error` is a
    // darkened derivative that clears 4.5:1; the pastel itself lives on in
    // Dialync.status.danger for indicators and chip fills.
    error = Color(0xFFD4374A),
    onError = Color.White,
    errorContainer = Color(0xFFFFECEE),
    onErrorContainer = Color(0xFF9E2130),

    scrim = Color(0xFF0D0F17),
)

internal val DarkColors = androidx.compose.material3.darkColorScheme(
    primary = Color(0xFF9DB1F8),
    onPrimary = Color(0xFF0E1B47),
    primaryContainer = Color(0xFF2B3C7E),
    onPrimaryContainer = BrandBlueTint,

    secondary = StatusPurple,
    onSecondary = Color(0xFF1B1C3A),
    secondaryContainer = Color(0xFF232444),
    onSecondaryContainer = Color(0xFFD9DAF4),

    tertiary = StatusGreen,
    onTertiary = Color(0xFF0C3D24),
    tertiaryContainer = Color(0xFF14301F),
    onTertiaryContainer = StatusGreen,

    background = DarkSurfaceDim,
    onBackground = DarkInkStrong,
    surface = DarkSurface,
    onSurface = DarkInkStrong,
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = DarkInkMuted,
    surfaceContainerLowest = DarkSurfaceDim,
    surfaceContainerLow = Color(0xFF12151F),
    surfaceContainer = DarkSurface,
    surfaceContainerHigh = DarkSurfaceVariant,
    surfaceContainerHighest = Color(0xFF2A3043),

    outline = DarkOutline,
    outlineVariant = DarkOutlineSoft,

    error = StatusRed,
    onError = Color(0xFF3A1A1F),
    errorContainer = Color(0xFF3A1A1F),
    onErrorContainer = StatusRed,

    scrim = Color(0xFF000000),
)
