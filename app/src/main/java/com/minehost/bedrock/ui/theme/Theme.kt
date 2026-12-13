package com.minehost.bedrock.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val ObsidianBg = Color(0xFF0F1419)
val ObsidianSurface = Color(0xFF171E26)
val ObsidianCard = Color(0xFF1E2733)
val EmeraldPrimary = Color(0xFF10B981)
val EmeraldSoft = Color(0xFF34D399)
val AmberWarn = Color(0xFFF59E0B)
val CrimsonError = Color(0xFFEF4444)
val SkyAccent = Color(0xFF38BDF8)

private val MineHostDarkColors = darkColorScheme(
    primary = EmeraldPrimary,
    onPrimary = Color(0xFF052E16),
    primaryContainer = Color(0xFF064E3B),
    onPrimaryContainer = Color(0xFFA7F3D0),
    secondary = SkyAccent,
    onSecondary = Color(0xFF082F49),
    secondaryContainer = Color(0xFF0C4A6E),
    onSecondaryContainer = Color(0xFFE0F2FE),
    tertiary = AmberWarn,
    background = ObsidianBg,
    onBackground = Color(0xFFE5E7EB),
    surface = ObsidianSurface,
    onSurface = Color(0xFFF3F4F6),
    surfaceVariant = ObsidianCard,
    onSurfaceVariant = Color(0xFF9CA3AF),
    error = CrimsonError,
    outline = Color(0xFF334155)
)

@Composable
fun MineHostTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MineHostDarkColors,
        typography = Typography(),
        content = content
    )
}
