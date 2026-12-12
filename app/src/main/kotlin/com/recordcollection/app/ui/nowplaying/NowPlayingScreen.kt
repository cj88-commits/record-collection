package com.recordcollection.app.ui.nowplaying

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import kotlinx.coroutines.delay
import androidx.compose.runtime.produceState
import android.os.SystemClock
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.recordcollection.app.ui.theme.AppColor
import com.recordcollection.app.ui.theme.Spacing
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.recordcollection.app.ui.common.DarkBackground
import com.recordcollection.app.ui.common.coverArtImageRequest
import com.recordcollection.app.ui.playback.PlaybackUiState
import com.recordcollection.app.ui.playback.PlaybackViewModel

private fun formatTime(ms: Long): String {
    val s = ms / 1000
    return "%d:%02d".format(s / 60, s % 60)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NowPlayingScreen(
    playbackViewModel: PlaybackViewModel,
    isOnline: Boolean,
    onNavigateUp: () -> Unit,
    onNavigateToArtist: (artistId: String) -> Unit,
    onNavigateToAlbum: (albumId: String) -> Unit,
    onNavigateToSettings: () -> Unit = {},
) {
    val state by playbackViewModel.state.collectAsStateWithLifecycle()
    val currentSongStarred by playbackViewModel.currentSongStarred.collectAsStateWithLifecycle()
    val qualityBadge by playbackViewModel.qualityBadge.collectAsStateWithLifecycle()
    val audioPath by com.recordcollection.app.service.AudioPathMonitor.info.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    // The badge decides what the player may claim; the clock tick lets a recent glitch expire.
    val nowMs by produceState(initialValue = SystemClock.elapsedRealtime()) {
        while (true) { delay(1000); value = SystemClock.elapsedRealtime() }
    }
    val badge = remember(audioPath, nowMs) { audioBadgeModel(audioPath, nowMs) }
    var showSignalSheet by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        playbackViewModel.snackbarEvent.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(DarkBackground),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars),
        ) {
            TopAppBar(
                title = {},
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = DarkBackground,
                    navigationIconContentColor = Color.White,
                ),
                navigationIcon = {
                    IconButton(onClick = onNavigateUp) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = Color.White,
                        )
                    }
                },
                actions = {
                    if (badge.show) {
                        AudioBadgePill(badge, onClick = { showSignalSheet = true })
                    } else if (qualityBadge.isNotEmpty()) {
                        Text(
                            text = qualityBadge,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.55f),
                            modifier = Modifier
                                .padding(end = 12.dp)
                                .border(
                                    width = 1.dp,
                                    color = Color.White.copy(alpha = 0.2f),
                                    shape = RoundedCornerShape(4.dp),
                                )
                                .padding(horizontal = 6.dp, vertical = 3.dp),
                        )
                    }
                },
            )

            // Artwork: weight(1f) fills space between TopAppBar and controls.
            // BoxWithConstraints lets us compute the square side from available space.
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                val sideLength = minOf(maxWidth, maxHeight)
                val context = LocalContext.current
                AsyncImage(
                    model = coverArtImageRequest(context, state.coverArtUrl, state.coverArtId, isOnline),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(sideLength)
                        .clip(RoundedCornerShape(12.dp)),
                )
            }

            if (badge.show) {
                SignalLine(badge.signalLine, onClick = { showSignalSheet = true })
                badge.hint?.let { AudioHint(it) }
            }

            // Controls: fixed height, never scrollable
            NowPlayingControls(
                state = state,
                currentSongStarred = currentSongStarred,
                onPlayPause = playbackViewModel::playPause,
                onNext = playbackViewModel::next,
                onPrevious = playbackViewModel::previous,
                onSeek = { playbackViewModel.seekTo(it) },
                onStarClick = playbackViewModel::toggleCurrentSongStar,
                onAlbumClick = { if (state.albumId.isNotEmpty()) onNavigateToAlbum(state.albumId) },
                onArtistClick = { if (state.artistId.isNotEmpty()) onNavigateToArtist(state.artistId) },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (showSignalSheet) {
            SignalPathSheet(
                model = badge,
                onDismiss = { showSignalSheet = false },
                onOpenSettings = onNavigateToSettings,
            )
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NowPlayingControls(
    state: PlaybackUiState,
    currentSongStarred: Boolean,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onSeek: (Long) -> Unit,
    onStarClick: () -> Unit,
    onAlbumClick: () -> Unit,
    onArtistClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .background(DarkBackground)
            .padding(horizontal = 16.dp),
    ) {
        Spacer(modifier = Modifier.height(Spacing.sectionGap))
        // Album title — tappable
        Text(
            text = state.albumTitle,
            fontSize = 12.sp,
            color = AppColor.TextTertiary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clickable(
                enabled = state.albumId.isNotEmpty(),
                onClick = onAlbumClick,
            ),
        )
        Spacer(modifier = Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The title scrolls only when it does not fit, starts at the left, and rests there first.
            var titleOverflows by remember(state.currentSongTitle) { mutableStateOf(false) }
            Text(
                text = state.currentSongTitle,
                fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
                onTextLayout = { if (it.hasVisualOverflow) titleOverflows = true },
                modifier = Modifier
                    .weight(1f)
                    .then(
                        if (titleOverflows) Modifier.basicMarquee(
                            iterations = Int.MAX_VALUE,
                            initialDelayMillis = 2500,
                            repeatDelayMillis = 2500,
                            velocity = 40.dp,
                        ) else Modifier,
                    ),
            )
            IconButton(onClick = onStarClick) {
                Icon(
                    imageVector = if (currentSongStarred) Icons.Filled.Star else Icons.Outlined.StarOutline,
                    contentDescription = if (currentSongStarred) "Remove from favourites" else "Add to favourites",
                    tint = if (currentSongStarred) Color(0xFFFFC107) else Color.White.copy(alpha = 0.6f),
                )
            }
        }
        Spacer(modifier = Modifier.height(2.dp))
        // Artist name — tappable
        Text(
            text = state.artistName,
            fontSize = 15.sp,
            color = AppColor.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clickable(
                enabled = state.artistId.isNotEmpty(),
                onClick = onArtistClick,
            ),
        )
        Spacer(modifier = Modifier.height(12.dp))
        SeekBar(
            state = state,
            onSeek = onSeek,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            IconButton(onClick = onPrevious) {
                Icon(
                    imageVector = Icons.Filled.SkipPrevious,
                    contentDescription = "Previous",
                    tint = Color.White,
                    modifier = Modifier.size(36.dp),
                )
            }
            Spacer(modifier = Modifier.width(24.dp))
            FilledIconButton(
                onClick = onPlayPause,
                modifier = Modifier.size(64.dp),
                shape = RoundedCornerShape(16.dp),
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = Color.White,
                    contentColor = Color.Black,
                ),
            ) {
                Icon(
                    imageVector = if (state.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = if (state.isPlaying) "Pause" else "Play",
                    modifier = Modifier.size(36.dp),
                )
            }
            Spacer(modifier = Modifier.width(24.dp))
            IconButton(onClick = onNext) {
                Icon(
                    imageVector = Icons.Filled.SkipNext,
                    contentDescription = "Next",
                    tint = Color.White,
                    modifier = Modifier.size(36.dp),
                )
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SeekBar(
    state: PlaybackUiState,
    onSeek: (Long) -> Unit,
) {
    var localValue by remember { mutableFloatStateOf(0f) }
    var isDragging by remember { mutableStateOf(false) }

    val progress = if (state.durationMs > 0) {
        state.positionMs.toFloat() / state.durationMs
    } else 0f

    val bufferedFraction = if (state.durationMs > 0) {
        (state.bufferedPositionMs.toFloat() / state.durationMs).coerceIn(0f, 1f)
    } else 0f

    val displayValue = if (isDragging) localValue else progress

    LaunchedEffect(progress) {
        if (!isDragging) localValue = progress
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Slider(
            value = displayValue,
            onValueChange = { value ->
                isDragging = true
                localValue = value
            },
            onValueChangeFinished = {
                isDragging = false
                if (state.durationMs > 0) onSeek((localValue * state.durationMs).toLong())
            },
            thumb = {
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .background(Color.White, CircleShape),
                )
            },
            track = {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp),
                ) {
                    // inactive (full)
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(AppColor.ElevatedSurface, RoundedCornerShape(2.dp)),
                    )
                    // buffered
                    if (bufferedFraction > 0f) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(bufferedFraction)
                                .height(3.dp)
                                .background(Color.White.copy(alpha = 0.35f), RoundedCornerShape(2.dp)),
                        )
                    }
                    // played
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(displayValue.coerceIn(0f, 1f))
                            .height(3.dp)
                            .background(Color.White, RoundedCornerShape(2.dp)),
                    )
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = formatTime(state.positionMs),
                style = MaterialTheme.typography.bodySmall,
                color = AppColor.TextSecondary,
            )
            Text(
                text = formatTime(state.durationMs),
                style = MaterialTheme.typography.bodySmall,
                color = AppColor.TextSecondary,
            )
        }
    }
}
