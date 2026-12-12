package com.recordcollection.app.ui.artistdetail

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.recordcollection.app.data.db.entity.AlbumEntity
import com.recordcollection.app.data.db.entity.DownloadState
import com.recordcollection.app.ui.albums.BrowseChip
import com.recordcollection.app.ui.common.AlbumCardItem
import com.recordcollection.app.ui.common.DarkBackground
import com.recordcollection.app.ui.theme.AppColor
import kotlinx.coroutines.launch

private val TopBarColor = Color(0xFF0A0A0A)
private val CardHeightEstimate = 170.dp

/** One decade of an artist's records, in the order they were made. */
private data class Era(val decade: Int?, val albums: List<AlbumEntity>) {
    val label: String get() = decade?.let { "${it}s" } ?: "Undated"
}

private fun erasOf(albums: List<AlbumEntity>): List<Era> =
    albums.groupBy { a -> a.year?.takeIf { it > 0 }?.let { (it / 10) * 10 } }
        .entries
        .sortedBy { it.key ?: Int.MAX_VALUE }
        .map { Era(it.key, it.value) }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArtistDetailScreen(
    viewModel: ArtistDetailViewModel,
    onAlbumClick: (albumId: String, albumTitle: String) -> Unit,
    onNavigateUp: () -> Unit,
) {
    val artist by viewModel.artist.collectAsStateWithLifecycle()
    val allAlbums by viewModel.albums.collectAsStateWithLifecycle()
    val biography by viewModel.biography.collectAsStateWithLifecycle()
    val isOnline by viewModel.isOnline.collectAsStateWithLifecycle()
    // Offline, only the records stored on the phone are shown; the rest are summed up at the end.
    val albums = if (isOnline) allAlbums else allAlbums.filter { it.downloadState == DownloadState.COMPLETE }
    val hiddenOffline = allAlbums.size - albums.size

    val gridState = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    val cardHeightPx = with(LocalDensity.current) { CardHeightEstimate.toPx() }

    // 0f = divider card fully visible, 1f = scrolled off
    val collapseFraction by remember(gridState) {
        derivedStateOf {
            if (gridState.firstVisibleItemIndex > 0) 1f
            else (gridState.firstVisibleItemScrollOffset / cardHeightPx).coerceIn(0f, 1f)
        }
    }

    val eras = remember(albums) { erasOf(albums) }

    // Flat grid index of each era header (item 0 is the divider card).
    val headerIndex = remember(eras) {
        var i = 1
        eras.associate { era -> (era.decade ?: -1) to i.also { i += 1 + era.albums.size } }
    }
    val currentDecadeKey by remember(eras) {
        derivedStateOf {
            val first = gridState.firstVisibleItemIndex
            headerIndex.entries.filter { it.value <= first }.maxByOrNull { it.value }?.key
        }
    }

    Scaffold(
        title = artist?.name ?: "",
        titleAlpha = collapseFraction,
        starred = artist?.starred ?: false,
        topBarAlpha = collapseFraction,
        onNavigateUp = onNavigateUp,
    ) { innerPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {

            // Decade chips stay pinned above the records.
            if (eras.size > 1) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(eras, key = { it.decade ?: -1 }) { era ->
                        val key = era.decade ?: -1
                        BrowseChip(
                            label = era.label,
                            active = currentDecadeKey == key,
                            onClick = {
                                val target = headerIndex[key]
                                if (target != null) scope.launch { gridState.animateScrollToItem(target) }
                            },
                        )
                    }
                }
            }

            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Fixed(2),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                // ── Divider card ──────────────────────────────────────────────
                item(key = "divider", span = { GridItemSpan(maxLineSpan) }) {
                    ArtistDividerCard(
                        name = artist?.name ?: "",
                        meta = metaLine(albums),
                        biography = biography,
                    )
                }

                if (albums.isEmpty() && artist != null) {
                    item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                        Box(Modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) {
                            Text(
                                text = "No records found for this artist.",
                                style = MaterialTheme.typography.bodyLarge,
                                color = Color.White.copy(alpha = 0.6f),
                            )
                        }
                    }
                }

                // ── Records, decade by decade ─────────────────────────────────
                eras.forEach { era ->
                    item(key = "era-${era.decade}", span = { GridItemSpan(maxLineSpan) }) {
                        EraDivider(era.label)
                    }
                    gridItems(era.albums, key = { it.id }) { album ->
                        AlbumCardItem(
                            album = album,
                            coverArtUrl = album.coverArtId?.let { viewModel.getCoverArtUrl(it, 300) },
                            isOnline = isOnline,
                            onClick = onAlbumClick,
                            onOfflineBlocked = {},
                            subtitle = album.year?.takeIf { it > 0 }?.toString() ?: "",
                        )
                    }
                }

                if (hiddenOffline > 0) {
                    item(key = "offline-note", span = { GridItemSpan(maxLineSpan) }) {
                        Text(
                            text = "Offline. $hiddenOffline more ${if (hiddenOffline == 1) "record needs" else "records need"} a connection.",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = AppColor.TextSecondary,
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                    }
                }
            }
        }
    }
}

// Small wrapper so the Scaffold's top bar is described in one place.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Scaffold(
    title: String,
    titleAlpha: Float,
    starred: Boolean,
    topBarAlpha: Float,
    onNavigateUp: () -> Unit,
    content: @Composable (PaddingValues) -> Unit,
) {
    androidx.compose.material3.Scaffold(
        containerColor = DarkBackground,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = title,
                        color = Color.White.copy(alpha = titleAlpha),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateUp) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                    }
                },
                actions = {
                    Icon(
                        imageVector = if (starred) Icons.Filled.Star else Icons.Outlined.StarOutline,
                        contentDescription = if (starred) "Starred" else "Not starred",
                        tint = if (starred) Color(0xFFFFC107) else Color.White.copy(alpha = 0.5f),
                        modifier = Modifier.padding(end = 16.dp),
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = TopBarColor.copy(alpha = topBarAlpha),
                    scrolledContainerColor = TopBarColor,
                ),
            )
        },
        content = content,
    )
}

/** "1974 – 1992 · 9 records · 6h 12m" */
private fun metaLine(albums: List<AlbumEntity>): String {
    if (albums.isEmpty()) return ""
    val years = albums.mapNotNull { it.year?.takeIf { y -> y > 0 } }
    val span = when {
        years.isEmpty() -> null
        years.min() == years.max() -> "${years.min()}"
        else -> "${years.min()} – ${years.max()}"
    }
    val total = albums.sumOf { it.duration }
    val h = total / 3600
    val m = (total % 3600) / 60
    val time = if (h > 0) "${h}h ${m}m" else "${m}m"
    return listOfNotNull(span, "${albums.size} ${if (albums.size == 1) "record" else "records"}", time.takeIf { total > 0 })
        .joinToString(" · ")
}

/** The tabbed card that separates one artist from the next in a record shop bin. */
@Composable
private fun ArtistDividerCard(name: String, meta: String, biography: String?, modifier: Modifier = Modifier) {
    var expanded by remember { mutableStateOf(false) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp, bottomStart = 16.dp, bottomEnd = 16.dp))
            .background(AppColor.ElevatedSurface),
    ) {
        Box(Modifier.fillMaxWidth().height(3.dp).background(Color.White))
        Column(Modifier.padding(horizontal = 16.dp, vertical = 16.dp)) {
            Text(
                text = name.uppercase(),
                fontSize = 28.sp,
                lineHeight = 30.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.5).sp,
                color = Color.White,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            if (meta.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(meta, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = AppColor.TextSecondary)
            }
            if (!biography.isNullOrBlank()) {
                Spacer(Modifier.height(12.dp))
                Text(
                    text = biography,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    color = AppColor.TextSecondary,
                    maxLines = if (expanded) Int.MAX_VALUE else 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clickable { expanded = !expanded },
                )
                Text(
                    text = if (expanded) "Show less" else "Read more",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    modifier = Modifier.clickable { expanded = !expanded }.padding(top = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun EraDivider(label: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(label, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = AppColor.TextSecondary)
        Box(Modifier.weight(1f).height(1.dp).background(Color.White.copy(alpha = 0.1f)))
    }
}
