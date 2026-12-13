package com.recordcollection.app.ui.common

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.recordcollection.app.ui.theme.AppColor

/**
 * The record from the app icon, used as the loading indicator and as the "playing" mark.
 * The purple label is the same colour and proportion as the launcher icon, so the splash screen
 * hands over to it without a visible change.
 */
@Composable
fun RecordSpinner(
    size: Dp,
    modifier: Modifier = Modifier,
    spinning: Boolean = true,
) {
    val angle = if (spinning) {
        val transition = rememberInfiniteTransition(label = "record")
        val a by transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(2400, easing = LinearEasing), RepeatMode.Restart),
            label = "angle",
        )
        a
    } else {
        0f
    }

    Canvas(modifier.size(size)) {
        val r = this.size.minDimension / 2f
        val c = center
        drawCircle(Color(0xFF0D0D1A), r, c)
        // Grooves
        for (i in 0 until 6) {
            drawCircle(
                color = if (i % 2 == 0) Color(0xFF222233) else Color(0xFF161622),
                radius = r * (0.92f - i * 0.1f),
                center = c,
                style = Stroke(width = (r * 0.02f).coerceAtLeast(0.5f)),
            )
        }
        // Rotating layer: a pale arc on the grooves and a dot on the label, so the turn is visible.
        rotate(angle, c) {
            drawArc(
                color = Color.White.copy(alpha = 0.22f),
                startAngle = -50f,
                sweepAngle = 45f,
                useCenter = false,
                topLeft = Offset(c.x - r * 0.8f, c.y - r * 0.8f),
                size = Size(r * 1.6f, r * 1.6f),
                style = Stroke(width = r * 0.06f),
            )
            val labelR = r * 0.37f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF9080CC), Color(0xFF7060B0), Color(0xFF4A3880)),
                    center = Offset(c.x - labelR * 0.3f, c.y - labelR * 0.4f),
                    radius = labelR * 1.3f,
                ),
                radius = labelR,
                center = c,
            )
            drawCircle(Color.White.copy(alpha = 0.55f), labelR * 0.14f, Offset(c.x, c.y - labelR * 0.62f))
        }
        drawCircle(Color(0xFF0D0D1A), r * 0.05f, c)
    }
}
