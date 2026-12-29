package com.discom.relaycoordinator.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object RelayColors {
    val Primary = Color(0xFF0F4C81)
    val OnPrimary = Color(0xFFFFFFFF)
    val PrimaryContainer = Color(0xFFD6E4F5)
    val OnPrimaryContainer = Color(0xFF082B4A)

    val Secondary = Color(0xFFD97706)
    val OnSecondary = Color(0xFFFFFFFF)
    val SecondaryContainer = Color(0xFFFEF3C7)
    val OnSecondaryContainer = Color(0xFF78350F)

    val Background = Color(0xFFF4F6F9)
    val Surface = Color(0xFFFFFFFF)
    val SurfaceVariant = Color(0xFFEAEEF3)
    val OnSurface = Color(0xFF142130)
    val OnSurfaceVariant = Color(0xFF4B5B6E)
    val Outline = Color(0xFFCBD5E1)

    // Coordination audit status palette matching relay_app.py highlight_coordination_failures
    val PassBg = Color(0xFFE8F5E9)
    val PassText = Color(0xFF1B5E20)
    val PassAccent = Color(0xFF2E7D32)

    val FailBg = Color(0xFFFFEBEE)
    val FailText = Color(0xFFB71C1C)
    val FailAccent = Color(0xFFD32F2F)

    val SourceBg = Color(0xFFE3F2FD)
    val SourceText = Color(0xFF0D47A1)
    val SourceAccent = Color(0xFF1565C0)

    val WarnBg = Color(0xFFFFF8E1)
    val WarnText = Color(0xFF8D4E00)

    val NgrPurple = Color(0xFF7C3AED)

    // Distinct, colorblind-friendly plot trace colors
    val CurvePalette = listOf(
        Color(0xFF0F4C81), // Deep Blue
        Color(0xFFD97706), // Amber
        Color(0xFF059669), // Emerald
        Color(0xFFDC2626), // Crimson
        Color(0xFF7C3AED), // Violet
        Color(0xFF0891B2), // Cyan
        Color(0xFFBE185D), // Magenta
        Color(0xFF4F46E5), // Indigo
        Color(0xFF65A30D), // Lime
        Color(0xFF9A3412)  // Burnt Orange
    )
}

private val LightColors = lightColorScheme(
    primary = RelayColors.Primary,
    onPrimary = RelayColors.OnPrimary,
    primaryContainer = RelayColors.PrimaryContainer,
    onPrimaryContainer = RelayColors.OnPrimaryContainer,
    secondary = RelayColors.Secondary,
    onSecondary = RelayColors.OnSecondary,
    secondaryContainer = RelayColors.SecondaryContainer,
    onSecondaryContainer = RelayColors.OnSecondaryContainer,
    background = RelayColors.Background,
    onBackground = RelayColors.OnSurface,
    surface = RelayColors.Surface,
    onSurface = RelayColors.OnSurface,
    surfaceVariant = RelayColors.SurfaceVariant,
    onSurfaceVariant = RelayColors.OnSurfaceVariant,
    outline = RelayColors.Outline
)

private val AppTypography = Typography(
    headlineSmall = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.2).sp),
    titleLarge = TextStyle(fontSize = 19.sp, fontWeight = FontWeight.Bold),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium)
)

@Composable
fun RelayCoordinatorTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LightColors,
        typography = AppTypography,
        content = content
    )
}
