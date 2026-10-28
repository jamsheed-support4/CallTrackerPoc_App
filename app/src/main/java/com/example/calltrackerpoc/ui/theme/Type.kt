package com.example.calltrackerpoc.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.example.calltrackerpoc.R

/**
 * Lato, bundled as a font resource rather than fetched from the Google Fonts
 * provider: the first screen an agent sees is a connect form on a cold start,
 * and downloadable fonts fall back to Roboto when that fetch is slow or offline.
 *
 * The files are subset to Latin + Latin-Extended (~70 KB each), which covers
 * contact names and the UI copy; anything outside it falls back per-glyph.
 */
val Lato = FontFamily(
    Font(R.font.lato_regular, FontWeight.Normal),
    Font(R.font.lato_medium, FontWeight.Medium),
    Font(R.font.lato_semibold, FontWeight.SemiBold),
    Font(R.font.lato_bold, FontWeight.Bold),
)

/*
 * Sizes sit a step above the M3 Roboto defaults: Lato has a smaller x-height,
 * so like-for-like sizes read noticeably smaller on a phone. Line heights are
 * set explicitly everywhere — inherited ones are what makes dense list rows
 * look cramped.
 */
val DialyncTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = Lato, fontWeight = FontWeight.Bold,
        fontSize = 57.sp, lineHeight = 64.sp, letterSpacing = (-0.5).sp,
    ),
    displayMedium = TextStyle(
        fontFamily = Lato, fontWeight = FontWeight.Bold,
        fontSize = 45.sp, lineHeight = 52.sp, letterSpacing = (-0.25).sp,
    ),
    displaySmall = TextStyle(
        fontFamily = Lato, fontWeight = FontWeight.Bold,
        fontSize = 36.sp, lineHeight = 44.sp,
    ),

    headlineLarge = TextStyle(
        fontFamily = Lato, fontWeight = FontWeight.Bold,
        fontSize = 32.sp, lineHeight = 40.sp, letterSpacing = (-0.25).sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = Lato, fontWeight = FontWeight.Bold,
        fontSize = 28.sp, lineHeight = 36.sp, letterSpacing = (-0.25).sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = Lato, fontWeight = FontWeight.Bold,
        fontSize = 25.sp, lineHeight = 32.sp,
    ),

    titleLarge = TextStyle(
        fontFamily = Lato, fontWeight = FontWeight.SemiBold,
        fontSize = 23.sp, lineHeight = 30.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = Lato, fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp, lineHeight = 24.sp, letterSpacing = 0.1.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = Lato, fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp, lineHeight = 20.sp, letterSpacing = 0.1.sp,
    ),

    bodyLarge = TextStyle(
        fontFamily = Lato, fontWeight = FontWeight.Normal,
        fontSize = 17.sp, lineHeight = 26.sp, letterSpacing = 0.15.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = Lato, fontWeight = FontWeight.Normal,
        fontSize = 15.sp, lineHeight = 22.sp, letterSpacing = 0.15.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = Lato, fontWeight = FontWeight.Normal,
        fontSize = 13.5.sp, lineHeight = 20.sp, letterSpacing = 0.2.sp,
    ),

    // labelLarge is the button label; SemiBold is the brand's button weight.
    labelLarge = TextStyle(
        fontFamily = Lato, fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp, lineHeight = 20.sp, letterSpacing = 0.1.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = Lato, fontWeight = FontWeight.Medium,
        fontSize = 13.sp, lineHeight = 16.sp, letterSpacing = 0.4.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = Lato, fontWeight = FontWeight.Medium,
        fontSize = 11.5.sp, lineHeight = 16.sp, letterSpacing = 0.5.sp,
    ),
)
