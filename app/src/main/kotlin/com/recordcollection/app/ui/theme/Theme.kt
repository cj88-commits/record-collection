package com.recordcollection.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Fixed neutral dark scheme (no wallpaper-derived dynamic colour) so the app looks the same
// on every device.
private val AppColorScheme = darkColorScheme(
    background = Color(0xFF0A0A0A),
    surface = Color(0xFF111111),
    surfaceVariant = Color(0xFF1A1A1A),
    primary = Color(0xFFFFFFFF),
    onPrimary = Color(0xFF000000),
    onBackground = Color(0xFFFFFFFF),
    onSurface = Color(0xFFFFFFFF),
    onSurfaceVariant = Color(0xFF8C8C8C),
)

@Composable
fun RecordCollectionTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = AppColorScheme,
        content = content,
    )
}
