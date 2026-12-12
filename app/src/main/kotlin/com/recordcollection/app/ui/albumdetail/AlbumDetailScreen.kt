package com.recordcollection.app.ui.albumdetail

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.background
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.foundation.border
import com.recordcollection.app.ui.common.SectionHeader
import com.recordcollection.app.ui.theme.AppColor
import com.recordcollection.app.ui.theme.Radius
import androidx.compose.material3.Button
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.recordcollection.app.data.db.entity.AlbumEntity
import com.recordcollection.app.data.db.entity.DownloadState
import com.recordcollection.app.data.db.entity.SongEntity
import com.recordcollection.app.ui.common.AlbumCoverArt
import com.recordcollection.app.ui.common.DarkBackground
import com.recordcollection.app.ui.playback.PlaybackViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private fun formatDuration(seconds: Int): String = when {
    seconds >= 3600 -> "%d:%02d:%02d".format(seconds / 3600, (seconds % 3600) / 60, seconds % 60)
    else -> "%d:%02d".format(seconds / 60, seconds % 60)
}

private fun formatTimeMs(ms: Long): String =
    "%d:%02d".format(ms / 60_000L, (ms % 60_000L) / 1000L)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlbumDetailScreen(
    viewModel: AlbumDetailViewModel,
    playbackViewModel: PlaybackViewModel,
    onNavigateUp: () -> Unit,
    onNavigateToArtist: (artistId: String) -> Unit,
) {
    val album by viewModel.album.collectAsStateWithLifecycle()
    val songs by viewModel.songs.collectAsStateWithLifecycle()
    val savedPosition by viewModel.savedPosition.collectAsStateWithLifecycle()
    val isLoadingSongs by viewModel.isLoadingSongs.collectAsStateWithLifecycle()
    val downloadState by viewModel.downloadState.collectAsStateWithLifecycle()
    val isOnline by viewModel.isOnline.collectAsStateWithLifecycle()

    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var showResumeDialog by remember { mutableStateOf(false) }
    var pendingResumeIndex by remember { mutableIntStateOf(0) }
    var showDeleteDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.snackbarEvent.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    fun playAlbum(songList: List<SongEntity>, albumEntity: AlbumEntity?, startIndex: Int) {
        if (albumEntity == null || songList.isEmpty()) return
        coroutineScope.launch {
            val config = viewModel.getServerConfig().first()
            val coverArtUrl = albumEntity.coverArtId?.let { viewModel.getCoverArtUrl(it, 300) }
            playbackViewModel.playAlbum(
                songs = songList,
                album = albumEntity,
                startIndex = startIndex,
                config = config,
                coverArtUrl = coverArtUrl,
            )
        }
    }

    fun tryPlay(songList: List<SongEntity>, albumEntity: AlbumEntity?) {
        if (albumEntity == null || songList.isEmpty()) return
        if (!isOnline && downloadState != DownloadState.COMPLETE) {
            coroutineScope.launch {
                snackbarHostState.showSnackbar("Not available offline — connect to download")
            }
            return
        }
        val posMs = savedPosition?.positionMs ?: 0L
        val totalDurationMs = songList.sumOf { it.duration } * 1_000L
        if (totalDurationMs >= 90_000L && posMs >= 30_000L && posMs <= totalDurationMs - 60_000L) {
            pendingResumeIndex = songList.indexOfFirst { it.id == savedPosition?.songId }.coerceAtLeast(0)
            showResumeDialog = true
        } else {
            playAlbum(songList, albumEntity, 0)
        }
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text("Delete downloaded album?") },
            text = { Text("All downloaded tracks will be removed from this device.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteDialog = false
                        viewModel.deleteDownload()
                    },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    if (showResumeDialog) {
        val posMs = savedPosition?.positionMs ?: 0L
        AlertDialog(
            onDismissRequest = { showResumeDialog = false },
            title = { Text("Resume playback?") },
            text = { Text("Continue from where you left off?") },
            confirmButton = {
                TextButton(onClick = {
                    showResumeDialog = false
                    playAlbum(songs, album, pendingResumeIndex)
                }) {
                    Text("Resume from ${formatTimeMs(posMs)}")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showResumeDialog = false
                    viewModel.clearSavedPosition()
                    playAlbum(songs, album, 0)
                }) {
                    Text("Play from beginning")
                }
            },
        )
    }

    val playbackState by playbackViewModel.state.collectAsStateWithLifecycle()
    val isThisAlbumActive = playbackState.isActive && playbackState.albumId == album?.id
    val finishedAlbumId by com.recordcollection.app.service.RecordEnd.finishedAlbumId.collectAsStateWithLifecycle()
    val recordEnded = finishedAlbumId != null && finishedAlbumId == album?.id && !playbackState.isPlaying

    Scaffold(
        containerColor = DarkBackground,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {},
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF0A0A0A)),
                navigationIcon = {
                    IconButton(onClick = onNavigateUp) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = Color.White,
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            // 1. The sleeve: full width, square corners, hairline edge
            item {
                val coverArtUrl = remember(album?.coverArtId) {
                    album?.coverArtId?.let { viewModel.getCoverArtUrl(it, 800) }
                }
                val sleeveShape = RoundedCornerShape(2.dp)
                AlbumCoverArt(
                    coverArtUrl = coverArtUrl,
                    coverArtId = album?.coverArtId,
                    contentDescription = album?.title ?: "",
                    modifier = Modifier
                        .padding(horizontal = 12.dp)
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(sleeveShape)
                        .border(1.dp, Color.White.copy(alpha = 0.07f), sleeveShape),
                    isOnline = isOnline,
                )
            }

            // 2. Spine line, title and the pressing note
            item {
                val currentAlbum = album
                val hasArtist = currentAlbum?.artistId?.isNotEmpty() == true
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 20.dp, top = 18.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = (currentAlbum?.artistName ?: "").uppercase(),
                            fontSize = 11.sp,
                            letterSpacing = 1.4.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (hasArtist) Color.White.copy(alpha = 0.75f) else AppColor.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .clickable(
                                    enabled = hasArtist,
                                    onClick = { currentAlbum?.artistId?.let { onNavigateToArtist(it) } },
                                ),
                        )
                        currentAlbum?.year?.let {
                            Text(
                                text = it.toString(),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                color = AppColor.TextSecondary,
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Row(verticalAlignment = Alignment.Top) {
                        Text(
                            text = currentAlbum?.title ?: "",
                            fontSize = 24.sp,
                            lineHeight = 29.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (currentAlbum != null) {
                            IconButton(
                                onClick = { viewModel.toggleAlbumStar(currentAlbum) },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    imageVector = if (currentAlbum.starred) Icons.Filled.Star else Icons.Outlined.StarOutline,
                                    contentDescription = if (currentAlbum.starred) "Remove from favourites" else "Add to favourites",
                                    tint = if (currentAlbum.starred) Color(0xFFFFC107) else Color.White.copy(alpha = 0.4f),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }

                    // The "pressing" note, in a label-print face
                    val note = remember(songs) { pressingNote(songs) }
                    if (note.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        note.forEach { line ->
                            Text(
                                text = line,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                lineHeight = 17.sp,
                                color = AppColor.TextSecondary,
                            )
                        }
                    }
                }
            }

            // 3. Play and download
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Button(
                        onClick = { tryPlay(songs, album) },
                        modifier = Modifier.height(40.dp).widthIn(min = 80.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color.White,
                            contentColor = Color.Black,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PlayArrow,
                            contentDescription = null,
                            tint = Color.Black,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Play", color = Color.Black)
                    }

                    DownloadButton(
                        downloadState = downloadState,
                        downloadProgressFlow = viewModel.downloadProgress,
                        onDownload = viewModel::downloadAlbum,
                        onCancel = viewModel::cancelDownload,
                        onDelete = { showDeleteDialog = true },
                    )
                }
            }

            // 4. End of the record: the needle has lifted
            if (recordEnded && songs.isNotEmpty()) {
                item {
                    Row(
                        modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(Modifier.width(18.dp).height(1.dp).background(AppColor.TextTertiary))
                        Text(
                            text = "End of record · ${formatDuration(songs.sumOf { it.duration })}",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = AppColor.TextTertiary,
                        )
                    }
                }
            }

            // 5. Loading spinner
            if (isLoadingSongs && songs.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(color = Color.White)
                    }
                }
            }

            // 6. Tracks, grouped by real disc when there is more than one
            val multiDisc = songs.map { it.discNumber.coerceAtLeast(1) }.distinct().size > 1
            songs.forEachIndexed { index, song ->
                val disc = song.discNumber.coerceAtLeast(1)
                val startsDisc = multiDisc && (index == 0 || songs[index - 1].discNumber.coerceAtLeast(1) != disc)
                if (startsDisc) {
                    item(key = "disc-$disc-$index") {
                        val runtime = songs.filter { it.discNumber.coerceAtLeast(1) == disc }.sumOf { it.duration }
                        DiscHeader(disc = disc, runtimeSeconds = runtime)
                    }
                }
                item(key = song.id) {
                    val playing = isThisAlbumActive && playbackState.currentIndex == index
                    TrackRow(
                        song = song,
                        isCurrentlyPlaying = playing,
                        progress = if (playing && playbackState.durationMs > 0)
                            (playbackState.positionMs.toFloat() / playbackState.durationMs).coerceIn(0f, 1f) else null,
                        onClick = { playAlbum(songs, album, index) },
                        onStarClick = { viewModel.toggleSongStar(song) },
                    )
                }
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DownloadButton(
    downloadState: DownloadState,
    downloadProgressFlow: StateFlow<Int>,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
) {
    val downloadProgress by downloadProgressFlow.collectAsStateWithLifecycle()
    val isActive = downloadState == DownloadState.QUEUED || downloadState == DownloadState.DOWNLOADING
    val isComplete = downloadState == DownloadState.COMPLETE
    val isFailed = downloadState == DownloadState.FAILED || downloadState == DownloadState.PARTIAL

    // OutlinedButton doesn't expose onLongClick, so we build a look-alike using
    // Surface + combinedClickable — the only reliable way to have separate tap / long-press handlers.
    val borderColor = when {
        isActive -> Color.White.copy(alpha = 0.15f)
        else -> Color.White.copy(alpha = 0.3f)
    }
    val bgColor = Color.Transparent
    val contentColor = when {
        isActive -> AppColor.TextTertiary
        isFailed -> AppColor.Error
        else -> Color.White
    }

    Surface(
        shape = RoundedCornerShape(50),
        border = BorderStroke(1.dp, borderColor),
        color = bgColor,
        contentColor = contentColor,
        modifier = Modifier
            .size(40.dp)
            .combinedClickable(
                onClick = {
                    when (downloadState) {
                        DownloadState.NONE, DownloadState.FAILED, DownloadState.PARTIAL -> onDownload()
                        else -> {} // QUEUED / DOWNLOADING / COMPLETE: tap does nothing
                    }
                },
                onLongClick = when {
                    isActive -> onCancel
                    isComplete -> onDelete
                    else -> null
                },
            ),
    ) {
        Box(contentAlignment = Alignment.Center) {
            when (downloadState) {
                DownloadState.NONE -> {
                    Icon(Icons.Filled.Download, contentDescription = "Download", modifier = Modifier.size(18.dp))
                }
                DownloadState.QUEUED -> {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = AppColor.TextTertiary,
                    )
                }
                DownloadState.DOWNLOADING -> {
                    CircularProgressIndicator(
                        progress = { downloadProgress / 100f },
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                    )
                }
                DownloadState.COMPLETE -> {
                    Icon(Icons.Filled.CheckCircle, contentDescription = "Saved", modifier = Modifier.size(18.dp))
                }
                DownloadState.PARTIAL, DownloadState.FAILED -> {
                    Icon(Icons.Filled.Download, contentDescription = "Retry", modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TrackRow(
    song: SongEntity,
    isCurrentlyPlaying: Boolean,
    progress: Float?,
    onClick: () -> Unit,
    onStarClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (isCurrentlyPlaying) AppColor.ElevatedSurface else Color.Transparent),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(start = 20.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.width(32.dp), contentAlignment = Alignment.CenterStart) {
                if (isCurrentlyPlaying) {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = "Now playing",
                        tint = Color.White,
                        modifier = Modifier.size(18.dp),
                    )
                } else {
                    Text(
                        text = "%02d".format(song.trackNumber),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        color = Color.White.copy(alpha = 0.35f),
                    )
                }
            }

            Text(
                text = song.title,
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )

            Spacer(modifier = Modifier.width(8.dp))

            Text(
                text = formatDuration(song.duration),
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                color = Color.White.copy(alpha = 0.5f),
            )

            IconButton(
                onClick = onStarClick,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = if (song.starred) Icons.Filled.Star else Icons.Outlined.StarOutline,
                    contentDescription = if (song.starred) "Remove from favourites" else "Add to favourites",
                    tint = if (song.starred) Color(0xFFFFC107) else Color.White.copy(alpha = 0.4f),
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        // The playing track carries its own thin progress line.
        if (progress != null) {
            Box(
                modifier = Modifier
                    .padding(start = 52.dp, end = 20.dp, bottom = 8.dp)
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(Color.White.copy(alpha = 0.12f), RoundedCornerShape(1.dp)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress)
                        .height(2.dp)
                        .background(Color.White, RoundedCornerShape(1.dp)),
                )
            }
        }
    }
}

@Composable
private fun DiscHeader(disc: Int, runtimeSeconds: Int) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "DISC $disc",
            fontSize = 10.sp,
            letterSpacing = 1.4.sp,
            fontWeight = FontWeight.SemiBold,
            color = AppColor.TextTertiary,
        )
        Text(
            text = formatDuration(runtimeSeconds),
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            color = AppColor.TextTertiary,
        )
    }
}

/** Two short lines in the style of label print: formats and bitrate, then counts and runtime. */
private fun pressingNote(songs: List<SongEntity>): List<String> {
    if (songs.isEmpty()) return emptyList()
    val formats = songs.mapNotNull { it.suffix?.takeIf(String::isNotBlank)?.uppercase() }.distinct()
    val rates = songs.mapNotNull { it.bitRate?.takeIf { r -> r > 0 } }
    val first = buildList {
        if (formats.isNotEmpty()) add(formats.joinToString(" / "))
        if (rates.isNotEmpty()) add("avg ${rates.average().toInt()} kbps")
    }
    val discs = songs.map { it.discNumber.coerceAtLeast(1) }.distinct().size
    val second = buildList {
        add("${songs.size} ${if (songs.size == 1) "track" else "tracks"}")
        if (discs > 1) add("$discs discs")
        val total = songs.sumOf { it.duration }
        if (total > 0) add(formatDuration(total))
    }
    return listOfNotNull(first.takeIf { it.isNotEmpty() }?.joinToString(" · "), second.joinToString(" · "))
}
