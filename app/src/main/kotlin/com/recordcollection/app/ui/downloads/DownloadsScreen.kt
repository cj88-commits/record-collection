package com.recordcollection.app.ui.downloads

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.recordcollection.app.data.db.entity.DownloadState
import com.recordcollection.app.ui.common.AlbumCoverArt
import com.recordcollection.app.ui.common.DarkBackground
import com.recordcollection.app.ui.theme.AppColor

/** What is stored on the phone, how much room it takes, and a way to remove records. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(
    viewModel: DownloadsViewModel,
    onNavigateUp: () -> Unit,
    onAlbumClick: (albumId: String, albumTitle: String) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val isOnline by viewModel.isOnline.collectAsStateWithLifecycle()
    var pendingRemove by remember { mutableStateOf<DownloadItem?>(null) }

    Scaffold(
        containerColor = DarkBackground,
        topBar = {
            TopAppBar(
                title = { Text("Downloads", color = Color.White) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF0A0A0A)),
                navigationIcon = {
                    IconButton(onClick = onNavigateUp) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Text(
                text = if (state.items.isEmpty()) "Nothing on this phone yet"
                else "${state.items.size} ${if (state.items.size == 1) "record" else "records"} · " +
                    "${formatBytes(state.totalBytes)} on this phone · ${formatBytes(state.freeBytes)} free",
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                color = AppColor.TextSecondary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
            HorizontalDivider(color = Color.White.copy(alpha = 0.08f))

            if (state.items.isEmpty() && state.loaded) {
                Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text(
                        "Open a record and tap the download button to keep it on this phone.",
                        color = AppColor.TextSecondary,
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            } else {
                LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
                    items(state.items, key = { it.album.id }) { item ->
                        DownloadRow(
                            item = item,
                            isOnline = isOnline,
                            coverUrl = item.album.coverArtId?.let { viewModel.getCoverArtUrl(it) },
                            onOpen = { onAlbumClick(item.album.id, item.album.title) },
                            onRemove = { pendingRemove = item },
                        )
                        HorizontalDivider(color = Color.White.copy(alpha = 0.06f), modifier = Modifier.padding(start = 84.dp))
                    }
                }
            }
        }
    }

    pendingRemove?.let { item ->
        AlertDialog(
            onDismissRequest = { pendingRemove = null },
            containerColor = AppColor.ElevatedSurface,
            title = { Text("Remove from this phone?", color = Color.White) },
            text = {
                Text(
                    "“${item.album.title}” will be deleted from this phone (${formatBytes(item.bytes)}). " +
                        "You can download it again later.",
                    color = AppColor.TextSecondary,
                )
            },
            confirmButton = {
                TextButton(onClick = { viewModel.remove(item.album.id); pendingRemove = null }) {
                    Text("Remove", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { pendingRemove = null }) { Text("Cancel", color = Color.White) } },
        )
    }
}

@Composable
private fun DownloadRow(
    item: DownloadItem,
    isOnline: Boolean,
    coverUrl: String?,
    onOpen: () -> Unit,
    onRemove: () -> Unit,
) {
    val shape = RoundedCornerShape(2.dp)
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AlbumCoverArt(
            coverArtUrl = coverUrl,
            coverArtId = item.album.coverArtId,
            contentDescription = item.album.title,
            modifier = Modifier.size(56.dp).clip(shape).border(BorderStroke(1.dp, Color.White.copy(alpha = 0.07f)), shape),
            isOnline = isOnline,
        )
        Column(Modifier.weight(1f)) {
            Text(item.album.title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(item.album.artistName, color = AppColor.TextSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            Text(
                text = formatBytes(item.bytes) + if (item.album.downloadState == DownloadState.PARTIAL) " · incomplete" else "",
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = if (item.album.downloadState == DownloadState.PARTIAL) AppColor.Warning else AppColor.TextTertiary,
            )
        }
        IconButton(onClick = onRemove) {
            Icon(Icons.Filled.DeleteOutline, contentDescription = "Remove from this phone", tint = AppColor.TextSecondary)
        }
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1_000_000_000L -> "%.1f GB".format(bytes / 1e9)
    bytes >= 1_000_000L -> "%.0f MB".format(bytes / 1e6)
    else -> "%.0f kB".format(bytes / 1e3)
}
