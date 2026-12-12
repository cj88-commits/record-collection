package com.recordcollection.app.ui.artists

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.recordcollection.app.data.db.entity.AlbumEntity
import com.recordcollection.app.data.db.entity.DownloadState
import com.recordcollection.app.ui.common.DownloadedMark
import com.recordcollection.app.ui.common.OfflineStrip
import androidx.compose.ui.draw.alpha
import com.recordcollection.app.ui.albums.SectionRail
import com.recordcollection.app.ui.common.AlbumCoverArt
import com.recordcollection.app.ui.common.DarkBackground
import com.recordcollection.app.ui.theme.AppColor
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArtistListScreen(
    viewModel: ArtistListViewModel,
    onArtistClick: (artistId: String) -> Unit,
    onAlbumClick: (albumId: String, albumTitle: String) -> Unit,
) {
    val shelves by viewModel.shelves.collectAsStateWithLifecycle()
    val isOnline by viewModel.isOnline.collectAsStateWithLifecycle()
    val onPhoneOnly by viewModel.onPhoneOnly.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    // Letter index for the edge scrubber: each distinct letter and its first shelf.
    val indexEntries = remember(shelves) {
        val result = mutableListOf<Pair<String, Int>>()
        var last = ""
        shelves.forEachIndexed { i, shelf ->
            val letter = artistIndexLetter(shelf.artist.name)
            if (letter != last) { result.add(letter to i); last = letter }
        }
        result
    }
    val currentLetter by remember {
        derivedStateOf {
            shelves.getOrNull(listState.firstVisibleItemIndex)?.let { artistIndexLetter(it.artist.name) } ?: ""
        }
    }

    Scaffold(
        containerColor = DarkBackground,
        topBar = {
            TopAppBar(
                title = { Text("Artists", color = Color.White) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF0A0A0A)),
            )
        },
    ) { innerPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
          if (!isOnline) {
              OfflineStrip(
                  message = if (onPhoneOnly) "Offline. ${shelves.size} ${if (shelves.size == 1) "artist" else "artists"} with records on this phone."
                  else "Offline. Records without a tick need a connection.",
                  actionLabel = if (onPhoneOnly) "Show all" else "On this phone",
                  onAction = { viewModel.setOnPhoneOnly(!onPhoneOnly) },
              )
          }
          Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (shelves.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(horizontal = 32.dp), contentAlignment = Alignment.Center) {
                    Text(
                        text = if (onPhoneOnly) "No records on this phone yet.\nDownload a record while you are online and it will be here without a signal."
                        else "No artists found",
                        style = MaterialTheme.typography.bodyLarge,
                        color = Color.White.copy(alpha = 0.6f),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    // The letter rail has its own gutter, so it never sits on top of covers.
                    modifier = Modifier.fillMaxSize().padding(end = 28.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    items(shelves, key = { it.artist.id }) { shelf ->
                        ArtistShelfRow(
                            shelf = shelf,
                            isOnline = isOnline,
                            onPhoneOnly = onPhoneOnly,
                            coverUrl = { id -> viewModel.getCoverArtUrl(id, 300) },
                            onArtistClick = { onArtistClick(shelf.artist.id) },
                            onAlbumClick = onAlbumClick,
                        )
                    }
                }

                SectionRail(
                    labels = indexEntries.map { it.first },
                    current = currentLetter,
                    onSelect = { letter ->
                        val target = indexEntries.firstOrNull { it.first == letter }?.second
                        if (target != null) scope.launch { listState.scrollToItem(target) }
                    },
                    modifier = Modifier.align(Alignment.CenterEnd).padding(vertical = 8.dp),
                )
            }
          }
        }
    }
}

/** One artist: name and years on top, their records oldest to newest in a row you can slide. */
@Composable
private fun ArtistShelfRow(
    shelf: ArtistShelf,
    isOnline: Boolean,
    onPhoneOnly: Boolean,
    coverUrl: (coverArtId: String) -> String?,
    onArtistClick: () -> Unit,
    onAlbumClick: (albumId: String, albumTitle: String) -> Unit,
) {
    val artist = shelf.artist
    Column(modifier = Modifier.fillMaxWidth().padding(top = 16.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onArtistClick)
                .padding(start = 16.dp, end = 12.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = artist.name,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(end = 12.dp),
            )
            Text(
                text = shelfMeta(shelf, onPhoneOnly),
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = AppColor.TextSecondary,
                maxLines = 1,
            )
        }

        if (shelf.albums.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            LazyRow(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(shelf.albums, key = { it.id }) { album ->
                    ShelfSleeve(album, isOnline, coverUrl, onAlbumClick)
                }
            }
        }
    }
}

@Composable
private fun ShelfSleeve(
    album: AlbumEntity,
    isOnline: Boolean,
    coverUrl: (String) -> String?,
    onAlbumClick: (albumId: String, albumTitle: String) -> Unit,
) {
    val shape = RoundedCornerShape(2.dp)
    Column(
        modifier = Modifier
            .width(84.dp)
            .clickable { onAlbumClick(album.id, album.title) },
    ) {
        val onPhone = album.downloadState == DownloadState.COMPLETE
        Box {
            AlbumCoverArt(
                coverArtUrl = album.coverArtId?.let(coverUrl),
                coverArtId = album.coverArtId,
                contentDescription = album.title,
                modifier = Modifier
                    .size(84.dp)
                    .clip(shape)
                    .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.07f)), shape)
                    .alpha(if (!isOnline && !onPhone) 0.4f else 1f),
                isOnline = isOnline,
            )
            if (onPhone) DownloadedMark(Modifier.align(Alignment.BottomEnd).padding(4.dp), size = 16.dp)
        }
        Text(
            text = album.year?.takeIf { it > 0 }?.toString() ?: "—",
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
            color = AppColor.TextSecondary,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

/** "1974–1992 · 9 records", or just the count when the years are unknown. */
private fun shelfMeta(shelf: ArtistShelf, onPhoneOnly: Boolean): String {
    val n = if (shelf.albums.isNotEmpty()) shelf.albums.size else shelf.artist.albumCount
    val count = if (onPhoneOnly) "${shelf.albums.size} of ${shelf.totalCount} on phone"
    else "$n ${if (n == 1) "record" else "records"}"
    val years = shelf.albums.mapNotNull { it.year?.takeIf { y -> y > 0 } }
    val span = when {
        years.isEmpty() -> null
        years.min() == years.max() -> "${years.min()}"
        else -> "${years.min()}–${years.max()}"
    }
    return listOfNotNull(span, count).joinToString(" · ")
}
