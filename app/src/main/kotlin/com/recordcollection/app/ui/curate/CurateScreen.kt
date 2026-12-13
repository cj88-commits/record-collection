package com.recordcollection.app.ui.curate

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.recordcollection.app.data.db.entity.AlbumEntity
import com.recordcollection.app.ui.common.AlbumCoverArt
import com.recordcollection.app.ui.common.DarkBackground
import com.recordcollection.app.ui.common.FitTitle

/**
 * A short talk with someone who knows records. They ask for a decade, then a mood, then put one
 * record in front of you. Browsing only: nothing plays until you open the record.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CurateScreen(
    viewModel: CurateViewModel,
    isOnline: Boolean,
    onAlbumClick: (albumId: String, albumTitle: String) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    // Back steps through the conversation before leaving the tab.
    BackHandler(enabled = state.stage != CurateStage.DECADE) { viewModel.back() }

    Scaffold(
        containerColor = DarkBackground,
        topBar = {
            TopAppBar(
                title = { Text("Curate", color = Color.White) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF0A0A0A)),
            )
        },
    ) { innerPadding ->
        Box(Modifier.fillMaxSize().padding(innerPadding)) {
            if (!state.loaded) return@Box
            AnimatedContent(
                targetState = state.stage,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "curate-stage",
                modifier = Modifier.fillMaxSize(),
            ) { stage ->
                when (stage) {
                    CurateStage.DECADE -> Question(
                        line = "What decade are you in the mood for?",
                        said = null,
                        onBack = null,
                    ) {
                        Answer("Any decade", false) { viewModel.answerDecade(null) }
                        state.decades.forEach { d -> Answer("${d}s", false) { viewModel.answerDecade(d) } }
                    }

                    CurateStage.MOOD -> Question(
                        line = "Good. And how should it feel?",
                        said = state.decade?.let { "${it}s" } ?: "Any decade",
                        onBack = viewModel::back,
                    ) {
                        Answer("Surprise me", false) { viewModel.answerMood(null) }
                        state.moods.forEach { m -> Answer(m.label, false) { viewModel.answerMood(m) } }
                    }

                    CurateStage.RESULT -> {
                        val pick = state.pick
                        if (pick != null) Suggestion(
                            album = pick,
                            reason = state.reason,
                            said = listOfNotNull(state.decade?.let { "${it}s" } ?: "Any decade", state.mood?.label ?: "Any mood").joinToString("  ·  "),
                            coverUrl = pick.coverArtId?.let { viewModel.getCoverArtUrl(it, 600) },
                            isOnline = isOnline,
                            onOpen = { onAlbumClick(pick.id, pick.title) },
                            onAnother = viewModel::another,
                            onStartOver = viewModel::startOver,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Question(
    line: String,
    said: String?,
    onBack: (() -> Unit)?,
    answers: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
    ) {
        Spacer(Modifier.height(28.dp))
        if (said != null) {
            Text(
                text = said + "   ·   change",
                style = MaterialTheme.typography.labelLarge,
                color = Color.White.copy(alpha = 0.45f),
                modifier = Modifier.clickable { onBack?.invoke() }.padding(vertical = 6.dp),
            )
            Spacer(Modifier.height(10.dp))
        }
        Text(
            text = line,
            color = Color.White,
            fontSize = 30.sp,
            lineHeight = 36.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(28.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) { answers() }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun Answer(label: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(24.dp)
    Text(
        text = label,
        color = if (selected) Color.Black else Color.White,
        fontSize = 17.sp,
        modifier = Modifier
            .clip(shape)
            .background(if (selected) Color.White else Color.White.copy(alpha = 0.08f))
            .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
    )
}

@Composable
private fun Suggestion(
    album: AlbumEntity,
    reason: String?,
    said: String,
    coverUrl: String?,
    isOnline: Boolean,
    onOpen: () -> Unit,
    onAnother: () -> Unit,
    onStartOver: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(16.dp))
        Text(
            text = "Then try this one.",
            color = Color.White,
            fontSize = 26.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = said,
            style = MaterialTheme.typography.labelLarge,
            color = Color.White.copy(alpha = 0.45f),
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        )
        BoxWithConstraints(
            modifier = Modifier.weight(1f).fillMaxWidth().padding(vertical = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            val sleeve = minOf(maxWidth * 0.8f, maxHeight)
            Box(
                Modifier.size(sleeve).clip(RoundedCornerShape(3.dp)).clickable(onClick = onOpen),
            ) {
                AlbumCoverArt(
                    coverArtUrl = coverUrl,
                    coverArtId = album.coverArtId,
                    contentDescription = album.title,
                    modifier = Modifier.fillMaxSize(),
                    isOnline = isOnline,
                )
            }
        }
        FitTitle(
            text = album.title,
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = listOfNotNull(album.artistName, album.year?.takeIf { it > 0 }?.toString()).joinToString("  ·  "),
            color = Color.White.copy(alpha = 0.6f),
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
        if (reason != null) {
            Text(
                text = reason,
                color = Color.White.copy(alpha = 0.45f),
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "Open record",
                color = Color.Black,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(22.dp)).background(Color.White).clickable(onClick = onOpen).padding(horizontal = 22.dp, vertical = 11.dp),
            )
            Text(
                text = "Something else",
                color = Color.White,
                fontSize = 16.sp,
                modifier = Modifier.clip(RoundedCornerShape(22.dp)).border(BorderStroke(1.dp, Color.White.copy(alpha = 0.3f)), RoundedCornerShape(22.dp)).clickable(onClick = onAnother).padding(horizontal = 22.dp, vertical = 11.dp),
            )
        }
        TextButton(onClick = onStartOver) { Text("Start over", color = Color.White.copy(alpha = 0.6f)) }
        Spacer(Modifier.height(4.dp))
    }
}
