package com.recordcollection.app.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** Layout rhythm shared across screens. */
object Spacing {
    val screenHorizontal = 20.dp
    val sectionGap = 24.dp
    val itemGap = 12.dp
    val cardPadding = 8.dp
}

/** Corner radii. */
object Radius {
    val card = 16.dp
    val chip = 8.dp
    val small = 4.dp
}

/** Neutral, near-black palette with a pure white accent. */
object AppColor {
    val Background = Color(0xFF0A0A0A)
    val Surface = Color(0xFF111111)
    val ElevatedSurface = Color(0xFF1A1A1A)
    val Overlay = Color(0xFF222222)
    val TextPrimary = Color(0xFFFFFFFF)
    val TextSecondary = Color(0xFF8C8C8C)
    val TextTertiary = Color(0xFF555555)
    val Accent = Color(0xFFFFFFFF)

    /** The record label from the app icon. The one colour of the app chrome: marks what is live. */
    val Purple = Color(0xFF9080CC)
    val Success = Color(0xFF4CAF50)
    val Warning = Color(0xFFFF9800)
    val Error = Color(0xFFF44336)
}
