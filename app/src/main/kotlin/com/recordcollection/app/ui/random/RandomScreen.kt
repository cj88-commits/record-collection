package com.recordcollection.app.ui.random

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.recordcollection.app.data.db.entity.AlbumEntity
import com.recordcollection.app.data.db.entity.DownloadState
import com.recordcollection.app.ui.common.DownloadedMark
import com.recordcollection.app.ui.common.AlbumCoverArt
import com.recordcollection.app.ui.common.DarkBackground
import com.recordcollection.app.ui.theme.AppColor

/**
 * Reach into the crate and pull one out. Browsing only: nothing plays, nothing queues. Shake the
 * phone (or tap "Pull another") for the next record.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RandomScreen(
    viewModel: RandomViewModel,
    onAlbumClick: (albumId: String, albumTitle: String) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val haptic = LocalHapticFeedback.current
    val pullNow by rememberUpdatedState {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        viewModel.pull()
    }

    // Shake to pull another, only while this screen is in front.
    DisposableEffect(lifecycleOwner) {
        val detector = ShakeDetector(context) { pullNow() }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> detector.start()
                Lifecycle.Event.ON_PAUSE -> detector.stop()
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) detector.start()
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            detector.stop()
        }
    }

    Scaffold(
        containerColor = DarkBackground,
        topBar = {
            TopAppBar(
                title = { Text("Random", color = Color.White) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF0A0A0A)),
            )
        },
    ) { innerPadding ->
        val current = state.current
        if (current == null) {
            Box(Modifier.fillMaxSize().padding(innerPadding), contentAlignment = Alignment.Center) {
                if (state.loaded) {
                    Text(
                        text = "No records in library",
                        style = MaterialTheme.typography.bodyLarge,
                        color = Color.White.copy(alpha = 0.6f),
                    )
                }
            }
            return@Scaffold
        }

        // The sleeve takes whatever height is left after the fixed parts below it, so the
        // earlier-pulls strip can never be pushed off the bottom of the screen.
        Column(
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Crossfade(
                targetState = current,
                label = "pull",
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) { album ->
                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    BoxWithConstraints(
                        modifier = Modifier.weight(1f).fillMaxWidth().padding(top = 16.dp, bottom = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        val sleeve = minOf(maxWidth * 0.74f, maxHeight)
                        val shape = RoundedCornerShape(3.dp)
                        Box(
                            modifier = Modifier
                                .size(sleeve)
                                .clip(shape)
                                .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.08f)), shape)
                                .clickable { onAlbumClick(album.id, album.title) },
                        ) {
                            AlbumCoverArt(
                                coverArtUrl = album.coverArtId?.let { viewModel.getCoverArtUrl(it, 600) },
                                coverArtId = album.coverArtId,
                                contentDescription = album.title,
                                modifier = Modifier.fillMaxSize(),
                            )
                            if (album.downloadState == DownloadState.COMPLETE) {
                                DownloadedMark(Modifier.align(Alignment.BottomEnd).padding(10.dp), size = 22.dp)
                            }
                        }
                    }
                    Text(
                        text = album.title,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 24.dp),
                    )
                    Text(
                        text = album.artistName,
                        fontSize = 15.sp,
                        color = AppColor.TextSecondary,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 2.dp),
                    )
                    Text(
                        text = detailLine(album),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        color = AppColor.TextSecondary,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }

            if (state.offline) {
                Text(
                    text = "Offline: drawing from the ${state.poolSize} ${if (state.poolSize == 1) "record" else "records"} on this phone",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = AppColor.TextSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 2.dp),
                )
            }
            state.reason?.let {
                Text(
                    text = it,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = AppColor.TextTertiary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                )
            }

            Row(
                modifier = Modifier.padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = { onAlbumClick(current.id, current.title) },
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black),
                ) { Text("Open record") }
                OutlinedButton(
                    onClick = { viewModel.pull() },
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.3f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                ) { Text("Pull another") }
            }

            Text(
                text = "or shake the phone",
                fontSize = 11.sp,
                color = AppColor.TextTertiary,
                modifier = Modifier.padding(top = 8.dp, bottom = 12.dp),
            )

            // The strip always keeps its space, so the sleeve above is the same size on the first pull as on the fifth.
            Box(Modifier.fillMaxWidth().height(96.dp)) {
            if (state.earlier.isNotEmpty()) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = "EARLIER PULLS",
                        fontSize = 10.sp,
                        letterSpacing = 1.4.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = AppColor.TextTertiary,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                        state.earlier.forEach { album ->
                            AlbumCoverArt(
                                coverArtUrl = album.coverArtId?.let { viewModel.getCoverArtUrl(it, 300) },
                                coverArtId = album.coverArtId,
                                contentDescription = album.title,
                                modifier = Modifier
                                    .size(56.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.07f)), RoundedCornerShape(2.dp))
                                    .clickable { viewModel.bringBack(album) },
                            )
                        }
                    }
                }
            }
            }
        }
    }
}

/** "1983 · 13 tracks · 1:19:42" */
private fun detailLine(album: AlbumEntity): String {
    val parts = buildList {
        album.year?.takeIf { it > 0 }?.let { add(it.toString()) }
        add("${album.songCount} ${if (album.songCount == 1) "track" else "tracks"}")
        if (album.duration > 0) {
            val d = album.duration
            add(if (d >= 3600) "%d:%02d:%02d".format(d / 3600, (d % 3600) / 60, d % 60) else "%d:%02d".format(d / 60, d % 60))
        }
    }
    return parts.joinToString(" · ")
}
