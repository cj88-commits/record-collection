package com.recordcollection.app.ui.artists

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import com.recordcollection.app.ui.albums.JumpBar
import com.recordcollection.app.ui.common.DarkBackground
import com.recordcollection.app.ui.common.FitTitle
import com.recordcollection.app.ui.theme.AppColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * The artists, one photo at a time, flipped like the records. Tapping a photo opens that artist's
 * records, oldest first. Browsing only.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArtistFlipScreen(
    viewModel: ArtistFlipViewModel,
    onArtistClick: (artistId: String) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    Scaffold(
        containerColor = DarkBackground,
        topBar = {
            TopAppBar(
                title = { Text("Artists", color = Color.White) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF0A0A0A)),
            )
        },
    ) { innerPadding ->
        Box(Modifier.fillMaxSize().padding(innerPadding)) {
            if (state.artists.isNotEmpty()) {
                ArtistFlip(
                    artists = state.artists,
                    sections = state.sections,
                    startIndex = viewModel.position,
                    isOnline = state.isOnline,
                    onPositionChanged = { viewModel.position = it },
                    onArtistClick = onArtistClick,
                )
            } else if (state.loaded) {
                Text(
                    "No artists to show",
                    color = Color.White.copy(alpha = 0.55f),
                    modifier = Modifier.align(Alignment.Center),
                )
            }
        }
    }
}

@Composable
private fun ArtistFlip(
    artists: List<ArtistCard>,
    sections: List<Pair<String, Int>>,
    startIndex: Int,
    isOnline: Boolean,
    onPositionChanged: (Int) -> Unit,
    onArtistClick: (String) -> Unit,
) {
    val current by androidx.compose.runtime.rememberUpdatedState(artists)
    val pagerState = rememberPagerState(
        initialPage = startIndex.coerceIn(0, artists.lastIndex),
        pageCount = { current.size },
    )
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current.density
    val context = LocalContext.current

    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }.collect { onPositionChanged(it) }
    }
    // Warm the photos around wherever the flip comes to rest.
    LaunchedEffect(pagerState, isOnline) {
        if (!isOnline) return@LaunchedEffect
        var last = pagerState.settledPage
        snapshotFlow { pagerState.settledPage }.collect { page ->
            val forward = page >= last
            last = page
            val loader = SingletonImageLoader.get(context)
            val ahead = if (forward) 1..5 else -5..-1
            val behind = if (forward) -2..-1 else 1..2
            for (d in (if (forward) ahead.toList() else ahead.toList().reversed()) + behind.toList()) {
                val a = current.getOrNull(page + d) ?: continue
                artistImageRequest(context, a, true)?.let { loader.enqueue(it) }
            }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val sleeve = minOf(maxWidth * 0.68f, maxHeight * 0.5f)
        val sidePad = (maxWidth - sleeve) / 2
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(20.dp))
            HorizontalPager(
                state = pagerState,
                contentPadding = PaddingValues(horizontal = sidePad),
                pageSpacing = 14.dp,
                pageSize = PageSize.Fixed(sleeve),
                beyondViewportPageCount = 2,
                key = { current.getOrNull(it)?.id ?: it },
                modifier = Modifier.fillMaxWidth().height(sleeve + 8.dp),
            ) { page ->
                val artist = current.getOrNull(page) ?: return@HorizontalPager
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
                        .clickable { onArtistClick(artist.id) },
                ) {
                    ArtistPhoto(artist, isOnline, Modifier.fillMaxSize())
                }
            }

            Spacer(Modifier.height(18.dp))
            val a = current[pagerState.currentPage.coerceIn(0, current.lastIndex)]
            Column(
                modifier = Modifier.padding(horizontal = 24.dp).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                FitTitle(
                    text = a.name,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = listOfNotNull(
                        "${a.records} ${if (a.records == 1) "record" else "records"}",
                        yearSpan(a),
                    ).joinToString(" · "),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = AppColor.TextSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp),
                )
                Text(
                    text = "%,d / %,d".format(pagerState.currentPage + 1, current.size),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = AppColor.TextTertiary,
                    modifier = Modifier.padding(top = 14.dp),
                )
            }
            Spacer(Modifier.weight(1f))
            JumpBar(
                count = current.size,
                position = pagerState.currentPage,
                sections = sections,
                onSeek = { index -> scope.launch { pagerState.scrollToPage(index) } },
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
            )
        }
    }
}

private fun yearSpan(a: ArtistCard): String? = when {
    a.firstYear == null -> null
    a.lastYear == null || a.lastYear == a.firstYear -> a.firstYear.toString()
    else -> "${a.firstYear}–${a.lastYear}"
}

private fun artistKey(a: ArtistCard) = "artist_img_${a.id}"

/** Stable cache key per artist, so the photo is found again offline and across sessions. */
private fun artistImageRequest(context: android.content.Context, a: ArtistCard, online: Boolean): ImageRequest? {
    val url = a.imageUrl?.takeIf { it.isNotEmpty() } ?: return null
    return ImageRequest.Builder(context)
        .data(url)
        .memoryCacheKey(artistKey(a))
        .diskCacheKey(artistKey(a))
        .apply { if (!online) networkCachePolicy(CachePolicy.DISABLED) }
        .build()
}

/** The artist photo, or the artist's initials on a plain sleeve when the server has none. */
@Composable
private fun ArtistPhoto(a: ArtistCard, isOnline: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    val hasPhoto = !a.imageUrl.isNullOrEmpty()
    val cached = remember(a.id, a.imageUrl) {
        hasPhoto && SingletonImageLoader.get(context).memoryCache?.get(MemoryCache.Key(artistKey(a))) != null
    }
    var go by remember(a.id, a.imageUrl) { mutableStateOf(cached) }
    LaunchedEffect(a.id, a.imageUrl) {
        if (!go && hasPhoto) {
            // On disk already: no network, no reason to wait. Only photos that need the server are debounced.
            val onDisk = withContext(Dispatchers.IO) { SingletonImageLoader.get(context).diskCache?.openSnapshot(artistKey(a))?.use { true } ?: false }
            if (!onDisk) delay(100)
            go = true
        }
    }
    Box(modifier.background(Color(0xFF161616)), contentAlignment = Alignment.Center) {
        Text(
            text = initials(a.name),
            color = Color.White.copy(alpha = 0.25f),
            fontSize = 56.sp,
            fontWeight = FontWeight.SemiBold,
        )
        if (hasPhoto && go) {
            AsyncImage(
                model = artistImageRequest(context, a, isOnline),
                contentDescription = a.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

private fun initials(name: String): String =
    name.split(' ', '-', '&').filter { it.isNotBlank() && it.first().isLetterOrDigit() }.take(2)
        .joinToString("") { it.first().uppercase() }.ifEmpty { "?" }
