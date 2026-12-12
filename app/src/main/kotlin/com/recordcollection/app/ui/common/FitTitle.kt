package com.recordcollection.app.ui.common

import androidx.compose.foundation.basicMarquee
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Text

/**
 * One-line title that is centred when it fits and slowly scrolls (starting at the left, resting first)
 * when it does not, so a long title never changes the layout around it.
 */
@Composable
fun FitTitle(
    text: String,
    fontSize: TextUnit,
    modifier: Modifier = Modifier,
    color: Color = Color.White,
    fontWeight: FontWeight? = null,
) {
    var overflows by remember(text) { mutableStateOf(false) }
    Text(
        text = text,
        fontSize = fontSize,
        fontWeight = fontWeight,
        color = color,
        textAlign = TextAlign.Center,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Clip,
        onTextLayout = { if (it.hasVisualOverflow) overflows = true },
        modifier = modifier.then(
            if (overflows) Modifier.basicMarquee(
                iterations = Int.MAX_VALUE,
                initialDelayMillis = 2000,
                repeatDelayMillis = 2000,
                velocity = 40.dp,
            ) else Modifier,
        ),
    )
}
