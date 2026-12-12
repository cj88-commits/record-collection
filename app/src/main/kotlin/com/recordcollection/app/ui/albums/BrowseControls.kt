package com.recordcollection.app.ui.albums

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.recordcollection.app.ui.theme.AppColor

// ─── Chips ────────────────────────────────────────────────────────────────────

/** Pill in the same soft style as the sort chip. [active] fills it white. */
@Composable
fun BrowseChip(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    dropdown: Boolean = false,
    leadingIcon: (@Composable () -> Unit)? = null,
) {
    val bg = if (active) Color.White else Color.White.copy(alpha = 0.08f)
    val fg = if (active) Color.Black else Color.White
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(start = 12.dp, end = if (dropdown) 8.dp else 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        leadingIcon?.invoke()
        Text(
            text = label,
            color = fg,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (active) FontWeight.SemiBold else null,
            maxLines = 1,
        )
        if (dropdown) {
            Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = fg, modifier = Modifier.size(16.dp))
        }
    }
}

/** A chip that opens a menu of options. [selected] == null means "all". */
@Composable
fun <T> MenuChip(
    title: String,
    selected: T?,
    options: List<T>,
    optionLabel: (T) -> String,
    allLabel: String,
    onSelect: (T?) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        BrowseChip(
            label = selected?.let(optionLabel) ?: title,
            active = selected != null,
            dropdown = true,
            onClick = { open = true },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text(allLabel) }, onClick = { onSelect(null); open = false })
            options.forEach { opt ->
                DropdownMenuItem(text = { Text(optionLabel(opt)) }, onClick = { onSelect(opt); open = false })
            }
        }
    }
}

// ─── Find ─────────────────────────────────────────────────────────────────────

/** Filters the current list as you type. Not a global search. */
@Composable
fun FindField(query: String, onQuery: (String) -> Unit, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, bottom = 10.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = 0.08f))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(Icons.Filled.Search, contentDescription = null, tint = AppColor.TextSecondary, modifier = Modifier.size(18.dp))
        Box(modifier = Modifier.weight(1f)) {
            if (query.isEmpty()) {
                Text("Title or artist", color = AppColor.TextTertiary, fontSize = 14.sp)
            }
            BasicTextField(
                value = query,
                onValueChange = onQuery,
                singleLine = true,
                textStyle = TextStyle(color = Color.White, fontSize = 14.sp),
                cursorBrush = SolidColor(Color.White),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        }
        Icon(
            Icons.Filled.Close,
            contentDescription = "Close find",
            tint = AppColor.TextSecondary,
            modifier = Modifier.size(18.dp).clickable { onQuery(""); onClose() },
        )
    }
}

// ─── Edge scrubber ────────────────────────────────────────────────────────────

/** "1980s" → "80", "Unknown" → "?". Letters stay as they are. */
internal fun railLabel(label: String): String = when {
    label.length == 5 && label.endsWith("s") && label.take(4).all(Char::isDigit) -> label.substring(2, 4)
    label == "Unknown" -> "?"
    else -> label.take(2)
}

/**
 * A strip down the right edge. Drag (or tap) to jump to a section; a large label shows where you are.
 * [onSelect] receives the full section label.
 */
@Composable
fun SectionRail(
    labels: List<String>,
    current: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (labels.size < 2) return
    var dragging by remember { mutableStateOf<String?>(null) }
    var heightPx by remember { mutableIntStateOf(1) }

    fun pick(y: Float) {
        val i = ((y / heightPx) * labels.size).toInt().coerceIn(0, labels.lastIndex)
        val label = labels[i]
        if (label != dragging) { dragging = label; onSelect(label) }
    }

    Box(modifier = modifier.fillMaxHeight()) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .width(28.dp)
                .align(Alignment.CenterEnd)
                .onSizeChanged { heightPx = it.height.coerceAtLeast(1) }
                .pointerInput(labels) {
                    detectDragGestures(
                        onDragStart = { pick(it.y) },
                        onDrag = { change, _ -> change.consume(); pick(change.position.y) },
                        onDragEnd = { dragging = null },
                        onDragCancel = { dragging = null },
                    )
                }
                .pointerInput(labels) { detectTapGestures { pick(it.y); dragging = null } },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Every label gets an exactly equal slice of the height, the same slice the tap maths in
            // pick() uses. (Plain Text slots are 24sp tall whatever the font size, so 27 letters
            // overflowed the screen and taps landed on the wrong letter.)
            labels.forEach { label ->
                Box(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = railLabel(label),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 9.sp,
                        lineHeight = 10.sp,
                        fontWeight = if (label == current) FontWeight.Bold else FontWeight.Normal,
                        color = if (label == current) Color.White else AppColor.TextTertiary,
                    )
                }
            }
        }
        dragging?.let { label ->
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(end = 40.dp)
                    .size(64.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.White),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = railLabel(label).let { if (it.length > 2) it.take(2) else it },
                    color = Color.Black,
                    fontSize = 28.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

// ─── Pinch ────────────────────────────────────────────────────────────────────

/**
 * Two-finger pinch changes density: spread for larger covers (fewer across), pinch for smaller.
 * Single-finger scrolling is untouched; only multi-touch events are consumed.
 */
fun Modifier.pinchToChangeDensity(onSpread: () -> Unit, onPinch: () -> Unit): Modifier =
    pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            var accumulated = 1f
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.size >= 2 && event.changes.all { it.pressed }) {
                    val zoom = event.calculateZoom()
                    if (zoom != 1f) {
                        accumulated *= zoom
                        event.changes.forEach { it.consume() }
                        if (accumulated > 1.3f) { onSpread(); accumulated = 1f }
                        else if (accumulated < 0.77f) { onPinch(); accumulated = 1f }
                    }
                }
            } while (event.changes.any { it.pressed })
        }
    }
