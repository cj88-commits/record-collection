package com.recordcollection.app.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The one mark for "this record is on the phone": a small white disc with a black tick. */
@Composable
fun DownloadedMark(modifier: Modifier = Modifier, size: Dp = 18.dp) {
    Box(
        modifier = modifier.size(size).background(Color.White, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.Check,
            contentDescription = "On this phone",
            tint = Color.Black,
            modifier = Modifier.size(size * 0.62f),
        )
    }
}
