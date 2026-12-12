package com.recordcollection.app.ui.albumdetail

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.Autorenew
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

private fun formatSize(bytes: Long): String = when {
    bytes >= 1_000_000_000L -> "%.2f GB".format(bytes / 1e9)
    else -> "%.0f MB".format(bytes / 1e6)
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
    var showMeteredDialog by remember { mutableStateOf(false) }
    val isOnWifi by viewModel.isOnWifi.collectAsStateWithLifecycle()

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
            title = { Text("Delete downloaded record?") },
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

    // Downloads run as a foreground service with a progress notification; ask Android for permission to
    // show it the first time (on Android 13+). The download starts whatever the answer.
    val appContext = androidx.compose.ui.platform.LocalContext.current
    val wifiOnlySetting by remember { com.recordcollection.app.data.datastore.DownloadConfigStore(appContext).wifiOnly }
        .collectAsStateWithLifecycle(initialValue = true)
    val notificationPermission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { viewModel.downloadAlbum() }
    val startDownload: () -> Unit = {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            androidx.core.content.ContextCompat.checkSelfPermission(appContext, android.Manifest.permission.POST_NOTIFICATIONS)
            != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        else viewModel.downloadAlbum()
    }

    if (showMeteredDialog) {
        AlertDialog(
            onDismissRequest = { showMeteredDialog = false },
            title = { Text("Large download on mobile data") },
            text = {
                Text(
                    "This record is about ${formatSize(com.recordcollection.app.data.download.StorageUtils.estimatedAlbumBytes(songs))}. " +
                        "You are not on Wi-Fi. Start anyway?",
                )
            },
            confirmButton = { TextButton(onClick = { showMeteredDialog = false; startDownload() }) { Text("Download") } },
            dismissButton = { TextButton(onClick = { showMeteredDialog = false }) { Text("Cancel") } },
        )
    }

    val playbackState by playbackViewModel.state.collectAsStateWithLifecycle()
    val isThisAlbumActive = playbackState.isActive && playbackState.albumId == album?.id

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
            // 1. Header: centered art + metadata below
            item {
                val coverArtUrl = remember(album?.coverArtId) {
                    album?.coverArtId?.let { viewModel.getCoverArtUrl(it, 600) }
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp, bottom = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // Centered square cover art, full width minus 40dp padding, max 280dp
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        val artSize = minOf(maxWidth, 280.dp)
                        var sleeveFlipped by remember { mutableStateOf(false) }
                        SleeveFlip(
                            flipped = sleeveFlipped,
                            onToggle = { sleeveFlipped = !sleeveFlipped },
                            size = artSize,
                            front = {
                                Box {
                                    AlbumCoverArt(
                                        coverArtUrl = coverArtUrl,
                                        coverArtId = album?.coverArtId,
                                        contentDescription = album?.title ?: "",
                                        modifier = Modifier
                                            .size(artSize)
                                            .clip(RoundedCornerShape(Radius.card)),
                                        isOnline = isOnline,
                                    )
                                    // Says the cover turns over.
                                    Row(
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .padding(8.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(Color.Black.copy(alpha = 0.6f))
                                            .padding(horizontal = 8.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Icon(Icons.Filled.Autorenew, contentDescription = null, tint = Color.White, modifier = Modifier.size(12.dp))
                                        Text("Back of sleeve", color = Color.White, style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            },
                            back = {
                                BackOfSleeve(
                                    album = album,
                                    songs = songs,
                                    downloadState = downloadState,
                                    modifier = Modifier.size(artSize),
                                )
                            },
                        )
                    }

                    Spacer(modifier = Modifier.height(20.dp))

                    // Metadata column
                    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                        // Title + star on the same row
                        val currentAlbum = album
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = album?.title ?: "",
                                style = MaterialTheme.typography.titleLarge,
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

                        Spacer(modifier = Modifier.height(8.dp))

                        // Artist name (tappable)
                        val hasArtist = album?.artistId?.isNotEmpty() == true
                        Text(
                            text = album?.artistName ?: "",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = if (hasArtist) 0.9f else 0.6f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickable(
                                enabled = hasArtist,
                                onClick = { album?.artistId?.let { onNavigateToArtist(it) } },
                            ),
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        // Metadata row: year · tracks · duration on one line
                        val metaParts = buildList {
                            album?.year?.let { add(it.toString()) }
                            if (songs.isNotEmpty()) add("${songs.size} ${if (songs.size == 1) "track" else "tracks"}")
                            val totalSeconds = songs.sumOf { it.duration }
                            if (totalSeconds > 0) add(formatDuration(totalSeconds))
                        }
                        if (metaParts.isNotEmpty()) {
                            Text(
                                text = metaParts.joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.55f),
                            )
                        }
                    }
                }
            }

            // 3. Action buttons
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp),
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
                        sizeLabel = songs.takeIf { it.isNotEmpty() }
                            ?.let { formatSize(com.recordcollection.app.data.download.StorageUtils.estimatedAlbumBytes(it)) },
                        downloadState = downloadState,
                        downloadProgressFlow = viewModel.downloadProgress,
                        onDownload = {
                            val bytes = com.recordcollection.app.data.download.StorageUtils.estimatedAlbumBytes(songs)
                            if (!isOnWifi && bytes > 500L * 1_000_000L) showMeteredDialog = true else startDownload()
                        },
                        onCancel = viewModel::cancelDownload,
                        onDelete = { showDeleteDialog = true },
                    )
                }
            }

            // Waiting note: shown when a download has sat in the queue for a while.
            if (downloadState == DownloadState.QUEUED) {
                item { WaitingForNetworkNote(wifiOnly = wifiOnlySetting, onAnyNetwork = viewModel::downloadOnAnyNetwork) }
            }

            // 4. Loading spinner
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

            // 5. Track list header
            item {
                SectionHeader(title = "Tracks")
            }

            // 6. Tracks
            itemsIndexed(songs) { index, song ->
                TrackRow(
                    song = song,
                    isCurrentlyPlaying = isThisAlbumActive && playbackState.currentIndex == index,
                    onClick = { playAlbum(songs, album, index) },
                    onStarClick = { viewModel.toggleSongStar(song) },
                )
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DownloadButton(
    sizeLabel: String?,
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
            .height(40.dp)
            .widthIn(min = 40.dp)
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
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(Icons.Filled.Download, contentDescription = "Download", modifier = Modifier.size(18.dp))
                        Text(if (sizeLabel != null) "Download · $sizeLabel" else "Download", style = MaterialTheme.typography.labelLarge)
                    }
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
    onClick: () -> Unit,
    onStarClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 20.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isCurrentlyPlaying) {
            Icon(
                imageVector = Icons.Filled.PlayArrow,
                contentDescription = "Now playing",
                tint = Color.White,
                modifier = Modifier
                    .width(32.dp)
                    .size(18.dp),
            )
        } else {
            Text(
                text = song.trackNumber.toString(),
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.35f),
                modifier = Modifier.width(32.dp),
            )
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
            style = MaterialTheme.typography.bodySmall,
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
}

/** Shown under the buttons once a download has been waiting for a while: says why, and offers a way out. */
@Composable
private fun WaitingForNetworkNote(wifiOnly: Boolean, onAnyNetwork: () -> Unit) {
    var show by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(8_000)
        show = true
    }
    if (!show) return
    Column(modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp)) {
        Text(
            text = if (wifiOnly)
                "Waiting for an unmetered Wi-Fi connection. Downloads over mobile data or metered Wi-Fi are switched off in Settings."
            else "Waiting for a connection.",
            style = MaterialTheme.typography.bodySmall,
            color = Color.White.copy(alpha = 0.55f),
        )
        if (wifiOnly) {
            androidx.compose.material3.TextButton(onClick = onAnyNetwork, contentPadding = PaddingValues(0.dp)) {
                Text("Download over this connection instead", color = Color.White, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
            }
        }
    }
}
