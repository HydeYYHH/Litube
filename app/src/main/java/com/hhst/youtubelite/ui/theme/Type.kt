package com.hhst.youtubelite.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.hhst.youtubelite.R

// Same bundled family the content surfaces use: one font source; pages keep their own sizes/line heights.
private val AppFont = FontFamily(
    Font(R.font.roboto_regular, FontWeight.Normal), Font(R.font.roboto_medium, FontWeight.Medium),
    Font(R.font.roboto_bold, FontWeight.Bold), Font(R.font.roboto_bold, FontWeight.Black),
)

private fun type(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) = TextStyle(
    fontFamily = AppFont, fontWeight = weight, fontSize = size.sp, lineHeight = line.sp,
    letterSpacing = 0.sp,
    platformStyle = PlatformTextStyle(includeFontPadding = false),
)

val AppTypography = Typography(
    displayLarge = type(24, 30, FontWeight.Medium), displayMedium = type(22, 28, FontWeight.Medium),
    displaySmall = type(20, 26, FontWeight.Medium), headlineLarge = type(20, 26, FontWeight.Medium),
    headlineMedium = type(SettingsTokens.TITLE_SIZE, SettingsTokens.TITLE_LINE, FontWeight.Medium),
    headlineSmall = type(SettingsTokens.TITLE_SIZE, SettingsTokens.TITLE_LINE, FontWeight.Medium),
    titleLarge = type(SettingsTokens.TITLE_SIZE, SettingsTokens.TITLE_LINE, FontWeight.Medium),
    titleMedium = type(SettingsTokens.BODY_SIZE, SettingsTokens.BODY_LINE, FontWeight.Medium),
    titleSmall = type(SettingsTokens.DETAIL_SIZE, SettingsTokens.DETAIL_LINE),
    bodyLarge = type(SettingsTokens.BODY_SIZE, SettingsTokens.BODY_LINE),
    bodyMedium = type(SettingsTokens.BODY_SIZE, SettingsTokens.BODY_LINE),
    bodySmall = type(SettingsTokens.DETAIL_SIZE, SettingsTokens.DETAIL_LINE),
    labelLarge = type(SettingsTokens.BODY_SIZE, SettingsTokens.BODY_LINE, FontWeight.Medium),
    labelMedium = type(SettingsTokens.DETAIL_SIZE, SettingsTokens.DETAIL_LINE),
    labelSmall = type(SettingsTokens.DETAIL_SIZE, SettingsTokens.DETAIL_LINE),
)
