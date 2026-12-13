package com.recordcollection.app.ui.common

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.recordcollection.app.ui.theme.AppColor
import coil3.compose.AsyncImage
import com.recordcollection.app.ui.playback.PlaybackUiState

@Composable
fun MiniPlayer(
    state: PlaybackUiState,
    isOnline: Boolean,
    onPlayPause: () -> Unit,
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = state.isActive,
        enter = slideInVertically(initialOffsetY = { it }),
        exit = slideOutVertically(targetOffsetY = { it }),
    ) {
        val progress = if (state.durationMs > 0) {
            state.positionMs.toFloat() / state.durationMs.toFloat()
        } else {
            0f
        }

        Column(
            modifier = modifier
                .fillMaxWidth()
                .clickable(onClick = onTap),
        ) {
            // Progress runs along the top edge of the dock, the usual place for it.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(Color.White.copy(alpha = 0.10f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress.coerceIn(0f, 1f))
                        .fillMaxHeight()
                        .background(AppColor.Purple),
                )
            }
            Row(
                modifier = Modifier
                    .background(AppColor.Surface)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Artwork thumbnail
                val context = LocalContext.current
                AsyncImage(
                    model = coverArtImageRequest(context, state.coverArtUrl, state.coverArtId, isOnline),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(6.dp)),
                )

                Spacer(modifier = Modifier.width(10.dp))
                RecordSpinner(size = 14.dp, spinning = state.isPlaying)
                Spacer(modifier = Modifier.width(8.dp))

                // Song info with right-edge fade for long titles
                Box(modifier = Modifier.weight(1f)) {
                    Column {
                        Text(
                            text = state.currentSongTitle,
                            color = Color.White,
                            maxLines = 1,
                            style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 17.sp),
                            modifier = Modifier.basicMarquee(),
                        )
                        Text(
                            text = state.artistName,
                            color = AppColor.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall.copy(lineHeight = 14.sp),
                        )
                    }
                    // Right-edge gradient fade so titles don't hard-clip before the play button
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .background(
                                Brush.horizontalGradient(
                                    0.7f to Color.Transparent,
                                    1.0f to AppColor.Surface,
                                ),
                            ),
                    )
                }

                // Play/pause button
                IconButton(onClick = onPlayPause) {
                    Icon(
                        imageVector = if (state.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = if (state.isPlaying) "Pause" else "Play",
                        tint = Color.White,
                        modifier = Modifier.size(26.dp),
                    )
                }
            }
        }
    }
}
