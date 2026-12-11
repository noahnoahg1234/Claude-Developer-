package com.claudedev.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp

object C {
    val Bg = Color(0xFF1F1E1D)
    val Surface = Color(0xFF2B2A27)
    val Surface2 = Color(0xFF353430)
    val Orange = Color(0xFFD97757)
    val Text = Color(0xFFF5F4EF)
    val Muted = Color(0xFF9C9A92)
    val Green = Color(0xFF7FB77E)
    val Red = Color(0xFFE5675C)
    val Blue = Color(0xFF7AA2F7)
}

val Mono = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = C.Text, lineHeight = 18.sp)

@Composable
fun ClaudeDevTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = C.Orange,
            onPrimary = Color.White,
            secondary = C.Orange,
            background = C.Bg,
            onBackground = C.Text,
            surface = C.Surface,
            onSurface = C.Text,
            surfaceVariant = C.Surface2,
            onSurfaceVariant = C.Muted,
            surfaceContainer = C.Surface,
        ),
        content = content,
    )
}
