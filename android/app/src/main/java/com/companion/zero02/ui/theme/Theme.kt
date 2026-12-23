package com.companion.zero02.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object Zero02Colors {
    val Obsidian = Color(0xFF0A0B10)
    val SurfaceDark = Color(0xFF12141E)
    val SurfaceElevated = Color(0xFF1A1D2B)
    val BorderSubtle = Color(0x22FFFFFF)
    val RoseAccent = Color(0xFFF43F5E)
    val RoseGlow = Color(0xFFFB7185)
    val BlueAccent = Color(0xFF3B82F6)
    val CyanGlow = Color(0xFF38BDF8)
    val EmeraldActive = Color(0xFF10B981)
    val TextPrimary = Color(0xFFF8FAFC)
    val TextMuted = Color(0xFF94A3B8)
}

private val DarkColorScheme = darkColorScheme(
    primary = Zero02Colors.RoseAccent,
    secondary = Zero02Colors.BlueAccent,
    background = Zero02Colors.Obsidian,
    surface = Zero02Colors.SurfaceDark,
    surfaceVariant = Zero02Colors.SurfaceElevated,
    onPrimary = Color.White,
    onSecondary = Color.White,
    onBackground = Zero02Colors.TextPrimary,
    onSurface = Zero02Colors.TextPrimary,
    onSurfaceVariant = Zero02Colors.TextMuted
)

@Composable
fun Zero02Theme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkColorScheme,
        content = content
    )
}
