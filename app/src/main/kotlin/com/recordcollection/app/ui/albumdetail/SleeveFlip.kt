package com.recordcollection.app.ui.albumdetail

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.recordcollection.app.data.db.entity.AlbumEntity
import com.recordcollection.app.data.db.entity.DownloadState
import com.recordcollection.app.data.db.entity.SongEntity
import com.recordcollection.app.ui.theme.AppColor
import com.recordcollection.app.ui.theme.Radius
import java.io.File

/** Turns the cover over like a sleeve. Tap anywhere on it to flip. */
@Composable
fun SleeveFlip(
    flipped: Boolean,
    onToggle: () -> Unit,
    size: Dp,
    front: @Composable () -> Unit,
    back: @Composable () -> Unit,
) {
    val rotation by animateFloatAsState(
        targetValue = if (flipped) 180f else 0f,
        animationSpec = tween(durationMillis = 450),
        label = "sleeveFlip",
    )
    val density = LocalDensity.current.density
    Box(
        modifier = Modifier
            .size(size)
            .graphicsLayer {
                rotationY = rotation
                cameraDistance = 14f * density
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClickLabel = if (flipped) "Show the cover" else "Show the back of the sleeve",
                onClick = onToggle,
            ),
    ) {
        if (rotation <= 90f) {
            front()
        } else {
            // Counter-rotate so the back isn't mirrored.
            Box(Modifier.fillMaxSize().graphicsLayer { rotationY = 180f }) { back() }
        }
    }
}

/**
 * The back of the sleeve: what the files actually are. Only facts the library knows, and only
 * ones the album page doesn't already show (the page has title, artist, year, track count and runtime).
 */
@Composable
fun BackOfSleeve(
    album: AlbumEntity?,
    songs: List<SongEntity>,
    downloadState: DownloadState,
    modifier: Modifier = Modifier,
) {
    val mono = FontFamily.Monospace
    val formats = songs.mapNotNull { it.suffix?.takeIf(String::isNotBlank)?.uppercase() }.distinct()
    val rates = songs.mapNotNull { it.bitRate?.takeIf { r -> r > 0 } }
    val discs = songs.map { it.discNumber.coerceAtLeast(1) }.distinct().size
    val lossless = formats.isNotEmpty() && formats.all { it in setOf("FLAC", "ALAC", "WAV", "AIFF", "AIF", "APE", "WV") }

    // Exact size when every track is on the phone; otherwise an estimate from bitrate x time.
    val local = songs.mapNotNull { s -> s.localFilePath?.let(::File)?.takeIf { it.exists() }?.length() }
    val serverSizes = songs.mapNotNull { it.sizeBytes }
    val sizeText = if (songs.isNotEmpty() && local.size == songs.size) {
        formatBytes(local.sum())
    } else if (songs.isNotEmpty() && serverSizes.size == songs.size) {
        formatBytes(serverSizes.sum())
    } else {
        val est = songs.sumOf { (it.bitRate ?: 0).toLong() * 1000L * it.duration / 8L }
        if (est > 0) "≈ ${formatBytes(est)}" else "—"
    }
    val onPhone = when (downloadState) {
        DownloadState.COMPLETE -> "Downloaded"
        DownloadState.QUEUED, DownloadState.DOWNLOADING -> "Downloading…"
        DownloadState.PARTIAL -> "Partly downloaded"
        else -> "Streamed from server"
    }

    // Bit depth and sample rate, from the server where it reports them, else the first file on the phone.
    val depths = songs.mapNotNull { it.bitDepth }.distinct().sorted()
    var rates0 = songs.mapNotNull { it.samplingRate }.distinct().sorted()
    val firstLocal = songs.firstNotNullOfOrNull { s -> s.localFilePath?.takeIf { File(it).exists() } }
    val probedRate by androidx.compose.runtime.produceState<Int?>(null, firstLocal, rates0.isEmpty()) {
        value = if (rates0.isEmpty() && firstLocal != null) withContext(Dispatchers.IO) { probeSampleRate(firstLocal) } else null
    }
    if (rates0.isEmpty() && probedRate != null) rates0 = listOf(probedRate!!)
    val resolution = resolutionText(depths, rates0)

    val facts = buildList {
        add("Format" to (formats.joinToString(" / ").ifEmpty { "—" }))
        if (resolution != null) add("Resolution" to resolution)
        if (formats.isNotEmpty()) add("Quality" to if (lossless) "Lossless" else "Lossy")
        if (rates.isNotEmpty()) {
            add("Avg bitrate" to "${rates.average().toInt()} kbps")
            if (rates.min() != rates.max()) add("Bitrate range" to "${rates.min()}–${rates.max()} kbps")
        }
        add("Size" to sizeText)
        add("On this phone" to onPhone)
        album?.genre?.takeIf { it.isNotBlank() }?.let { add("Genre" to it) }
        if (discs > 1) add("Discs" to discs.toString())
    }

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(Radius.card))
            .background(Color(0xFF131313))
            .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.1f)), RoundedCornerShape(Radius.card))
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        Text(
            "BACK OF SLEEVE",
            fontSize = 10.sp,
            letterSpacing = 1.6.sp,
            fontWeight = FontWeight.SemiBold,
            color = AppColor.TextTertiary,
        )
        Spacer(Modifier.height(12.dp))
        facts.forEach { (k, v) ->
            Row(Modifier.padding(vertical = 3.dp)) {
                Text(k, fontFamily = mono, fontSize = 12.sp, color = AppColor.TextSecondary, modifier = Modifier.width(112.dp))
                Text(v, fontFamily = mono, fontSize = 12.sp, color = Color.White, modifier = Modifier.weight(1f))
            }
        }
    }
}

private fun khz(hz: Int): String = "%.1f".format(hz / 1000.0).removeSuffix(".0")

private fun resolutionText(depths: List<Int>, rates: List<Int>): String? {
    val d = when {
        depths.isEmpty() -> null
        depths.size == 1 -> "${depths[0]}-bit"
        else -> "${depths.first()}–${depths.last()}-bit"
    }
    val r = when {
        rates.isEmpty() -> null
        rates.size == 1 -> "${khz(rates[0])} kHz"
        else -> "${khz(rates.first())}–${khz(rates.last())} kHz"
    }
    return listOfNotNull(d, r).joinToString(" / ").ifEmpty { null }
}

private fun probeSampleRate(path: String): Int? = runCatching {
    val ex = android.media.MediaExtractor()
    try {
        ex.setDataSource(path)
        (0 until ex.trackCount).firstNotNullOfOrNull { i ->
            val f = ex.getTrackFormat(i)
            if (f.getString(android.media.MediaFormat.KEY_MIME)?.startsWith("audio/") == true &&
                f.containsKey(android.media.MediaFormat.KEY_SAMPLE_RATE)
            ) f.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE) else null
        }
    } finally { ex.release() }
}.getOrNull()

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1_000_000_000L -> "%.2f GB".format(bytes / 1e9)
    bytes >= 1_000_000L -> "%.0f MB".format(bytes / 1e6)
    else -> "%.0f kB".format(bytes / 1e3)
}
