package com.recordcollection.app.ui.albums

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import coil3.SingletonImageLoader
import androidx.compose.ui.platform.LocalContext
import com.recordcollection.app.ui.common.coverArtImageRequest
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.recordcollection.app.data.db.entity.AlbumEntity
import com.recordcollection.app.data.db.entity.DownloadState
import com.recordcollection.app.ui.common.DownloadedMark
import androidx.compose.ui.draw.alpha
import com.recordcollection.app.ui.common.AlbumCoverArt
import com.recordcollection.app.ui.theme.AppColor
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * "Flip through the crate": one big sleeve at a time with its neighbours peeking in. Follows the
 * same order and filters as the grid. Browsing only: nothing plays until a record is opened.
 *
 * @param sections section label to the index (into [albums]) of its first album, for the jump bar.
 */
@Composable
fun AlbumFlipView(
    albums: List<AlbumEntity>,
    sections: List<Pair<String, Int>>,
    startIndex: Int,
    isOnline: Boolean,
    coverUrl: (coverArtId: String) -> String?,
    onAlbumClick: (albumId: String, albumTitle: String) -> Unit,
    onPositionChanged: (Int) -> Unit,
    modifier: Modifier = Modifier,
    /** Ask the view to move: [jumpTo] is honoured each time [jumpId] changes. */
    jumpTo: Int = 0,
    jumpId: Int = 0,
) {
    if (albums.isEmpty()) return
    // The pager keeps the lambda it was first given, so hand it the *current* list; otherwise a list that
    // shrinks and grows again (going offline and back) leaves it counting pages that no longer exist.
    val currentAlbums by androidx.compose.runtime.rememberUpdatedState(albums)
    val pagerState = rememberPagerState(
        initialPage = startIndex.coerceIn(0, albums.lastIndex),
        pageCount = { currentAlbums.size },
    )
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current.density

    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }.collect { onPositionChanged(it) }
    }
    // Warm the covers around wherever the flip comes to rest: a few ahead in the direction of travel,
    // a couple behind. Same request (and cache key) the sleeves use, so they draw at once on arrival.
    val appContext = LocalContext.current
    val latestCoverUrl by androidx.compose.runtime.rememberUpdatedState(coverUrl)
    LaunchedEffect(pagerState, isOnline) {
        if (!isOnline) return@LaunchedEffect
        var last = pagerState.settledPage
        snapshotFlow { pagerState.settledPage }.collect { page ->
            val forward = page >= last
            last = page
            val loader = SingletonImageLoader.get(appContext)
            val list = currentAlbums
            val ahead = if (forward) 1..5 else -5..-1
            val behind = if (forward) -2..-1 else 1..2
            for (d in ahead.toList().let { if (forward) it else it.reversed() } + behind.toList()) {
                val a = list.getOrNull(page + d) ?: continue
                val id = a.coverArtId ?: continue
                coverArtImageRequest(appContext, latestCoverUrl(id), id, true)?.let { loader.enqueue(it) }
            }
        }
    }
    LaunchedEffect(jumpId) {
        if (jumpId > 0) pagerState.scrollToPage(jumpTo.coerceIn(0, currentAlbums.lastIndex))
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val sleeve = minOf(maxWidth * 0.68f, maxHeight * 0.5f)
        val sidePad = (maxWidth - sleeve) / 2

        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(20.dp))

            HorizontalPager(
                state = pagerState,
                contentPadding = PaddingValues(horizontal = sidePad),
                pageSpacing = 14.dp,
                pageSize = PageSize.Fixed(sleeve),
                beyondViewportPageCount = 2,
                key = { albums.getOrNull(it)?.id ?: it },
                modifier = Modifier.fillMaxWidth().height(sleeve + 8.dp),
            ) { page ->
                val album = albums.getOrNull(page) ?: return@HorizontalPager
                // -1 (left of centre) .. 0 (centre) .. +1 (right of centre)
                val offset = (page - pagerState.currentPage) - pagerState.currentPageOffsetFraction
                val near = 1f - abs(offset).coerceIn(0f, 1f)
                val shape = RoundedCornerShape(3.dp)
                Box(
                    modifier = Modifier
                        .size(sleeve)
                        .graphicsLayer {
                            val s = 0.84f + 0.16f * near
                            scaleX = s; scaleY = s
                            alpha = 0.5f + 0.5f * near
                            rotationY = offset.coerceIn(-1f, 1f) * -16f
                            cameraDistance = 12f * density
                        }
                        .clip(shape)
                        .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.08f)), shape)
                        .clickable { onAlbumClick(album.id, album.title) },
                ) {
                    val onPhone = album.downloadState == DownloadState.COMPLETE
                    AlbumCoverArt(
                        coverArtUrl = album.coverArtId?.let(coverUrl),
                        coverArtId = album.coverArtId,
                        contentDescription = album.title,
                        modifier = Modifier.fillMaxSize().alpha(if (!isOnline && !onPhone) 0.4f else 1f),
                        isOnline = isOnline,
                        loadDelayMs = 100,
                    )
                    if (onPhone) {
                        DownloadedMark(Modifier.align(Alignment.BottomEnd).padding(10.dp), size = 22.dp)
                    }
                }
            }

            Spacer(Modifier.height(18.dp))

            val current = albums[pagerState.currentPage.coerceIn(0, albums.lastIndex)]
            Column(
                modifier = Modifier.padding(horizontal = 24.dp).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                com.recordcollection.app.ui.common.FitTitle(
                    text = current.title,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = current.artistName,
                    fontSize = 14.sp,
                    color = AppColor.TextSecondary,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
                Text(
                    text = listOfNotNull(
                        current.year?.takeIf { it > 0 }?.toString(),
                        "${current.songCount} ${if (current.songCount == 1) "track" else "tracks"}",
                        runtimeLabel(current.duration).takeIf { current.duration > 0 },
                    ).joinToString(" · "),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = AppColor.TextSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp),
                )
                Text(
                    text = "%,d / %,d".format(pagerState.currentPage + 1, albums.size),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = AppColor.TextTertiary,
                    modifier = Modifier.padding(top = 14.dp),
                )
            }

            Spacer(Modifier.weight(1f))

            JumpBar(
                count = albums.size,
                position = pagerState.currentPage,
                sections = sections,
                onSeek = { index -> scope.launch { pagerState.scrollToPage(index) } },
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
            )
        }
    }
}

/**
 * A thin bar along the bottom: drag or tap to move through the whole crate. The bar is cut into equal
 * segments, one per section (letter or decade), so the labels are evenly spaced whatever the number of
 * records in each. Within a segment the thumb moves in proportion to the records of that section.
 */
@Composable
internal fun JumpBar(
    count: Int,
    position: Int,
    sections: List<Pair<String, Int>>,
    onSeek: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (count < 2) return
    // No sections (or just one): the whole bar is one segment.
    val segs = if (sections.size >= 2) sections else listOf("" to 0)
    val n = segs.size
    fun startOf(k: Int) = segs[k].second
    fun endOf(k: Int) = if (k + 1 < n) segs[k + 1].second else count

    BoxWithConstraints(modifier = modifier.fillMaxWidth().height(60.dp)) {
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val segPx = widthPx / n
        val snapPx = with(density) { 12.dp.toPx() }

        fun seek(x: Float) {
            // Near a label: land on that section's first record.
            if (sections.size >= 2) {
                val k = ((x + segPx / 2) / segPx).toInt().coerceIn(0, n - 1)
                if (kotlin.math.abs(x - k * segPx) <= snapPx) { onSeek(startOf(k)); return }
            }
            val f = (x / segPx).coerceIn(0f, n.toFloat())
            val k = f.toInt().coerceIn(0, n - 1)
            val len = (endOf(k) - startOf(k)).coerceAtLeast(1)
            onSeek((startOf(k) + ((f - k) * len).toInt()).coerceIn(startOf(k), (startOf(k) + len - 1).coerceAtMost(count - 1)))
        }

        // Where the thumb is: its segment plus how far through that section's records it is.
        val k = (0 until n).lastOrNull { startOf(it) <= position } ?: 0
        val within = (position - startOf(k)).toFloat() / (endOf(k) - startOf(k)).coerceAtLeast(1)
        val fraction = ((k + within) / n).coerceIn(0f, 1f)
        val barWidth = maxWidth

        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(count, n) { detectTapGestures { seek(it.x) } }
                .pointerInput(count, n) { detectHorizontalDragGestures { change, _ -> change.consume(); seek(change.position.x) } },
        ) {
            Box(Modifier.align(Alignment.TopStart).padding(top = 10.dp).fillMaxWidth().height(3.dp)
                .clip(RoundedCornerShape(2.dp)).background(Color.White.copy(alpha = 0.12f)))
            Box(Modifier.align(Alignment.TopStart).padding(top = 10.dp).fillMaxWidth(fraction).height(3.dp)
                .clip(RoundedCornerShape(2.dp)).background(Color.White))
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .offset(x = barWidth * fraction - 7.dp, y = 5.dp)
                    .size(14.dp)
                    .clip(CircleShape)
                    .background(Color.White),
            )
            if (sections.size >= 2) {
                segs.forEachIndexed { i, (label, _) ->
                    Text(
                        text = railLabel(label),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 9.sp,
                        color = if (i == k) Color.White else AppColor.TextTertiary,
                        modifier = Modifier.align(Alignment.TopStart).offset(x = barWidth * (i.toFloat() / n) - 5.dp, y = 26.dp),
                    )
                }
            }
        }
    }
}

private fun runtimeLabel(seconds: Int): String =
    if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, (seconds % 3600) / 60, seconds % 60)
    else "%d:%02d".format(seconds / 60, seconds % 60)
