package com.recordcollection.app.ui.playback

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors
import com.recordcollection.app.RecordCollectionApp
import com.recordcollection.app.data.api.SubsonicApiClient
import com.recordcollection.app.data.datastore.ServerConfig
import com.recordcollection.app.data.datastore.ServerConfigStore
import com.recordcollection.app.data.datastore.StreamingConfig
import com.recordcollection.app.data.datastore.StreamingConfigStore
import com.recordcollection.app.data.db.AppDatabase
import com.recordcollection.app.data.db.entity.AlbumEntity
import com.recordcollection.app.data.db.entity.PendingStarEntity
import com.recordcollection.app.data.db.entity.RecentlyPlayedEntity
import com.recordcollection.app.data.db.entity.SongEntity
import com.recordcollection.app.data.network.ConnectivityMonitor
import com.recordcollection.app.service.PlaybackService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

data class PlaybackUiState(
    val isActive: Boolean = false,
    val isPlaying: Boolean = false,
    val currentIndex: Int = 0,
    val currentSongTitle: String = "",
    val artistName: String = "",
    val artistId: String = "",
    val albumTitle: String = "",
    val albumId: String = "",
    val artworkUri: Uri? = null,
    val coverArtUrl: String? = null,
    val coverArtId: String? = null,
    val positionMs: Long = 0L,
    val bufferedPositionMs: Long = 0L,
    val durationMs: Long = 0L,
    val songTitles: List<String> = emptyList(),
    val trackNumbers: List<Int> = emptyList(),
)

class PlaybackViewModel(private val context: Context) : ViewModel() {

    private val db: AppDatabase by lazy {
        (context.applicationContext as RecordCollectionApp).database
    }

    private val connectivityMonitor: ConnectivityMonitor by lazy {
        (context.applicationContext as RecordCollectionApp).connectivityMonitor
    }

    private var apiClient: SubsonicApiClient? = null

    private val _state = MutableStateFlow(PlaybackUiState())
    val state: StateFlow<PlaybackUiState> = _state.asStateFlow()

    val isOnline: StateFlow<Boolean> get() = connectivityMonitor.isOnline

    private val _snackbarEvent = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val snackbarEvent: SharedFlow<String> = _snackbarEvent.asSharedFlow()

    private val _currentSongId = MutableStateFlow("")

    @Suppress("OPT_IN_USAGE")
    val currentSongStarred: StateFlow<Boolean> = _currentSongId
        .flatMapLatest { id ->
            if (id.isEmpty()) flowOf(false)
            else db.songDao().observeStarredById(id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Reactive quality badge text for the Now Playing screen. */
    @Suppress("OPT_IN_USAGE")
    val qualityBadge: StateFlow<String> = combine(
        _currentSongId.flatMapLatest { id ->
            if (id.isEmpty()) flowOf(null) else db.songDao().observeById(id)
        },
        connectivityMonitor.isOnWifi,
        connectivityMonitor.isOnline,
        StreamingConfigStore(context).streamingConfig,
    ) { song, isOnWifi, isOnline, streamingConfig ->
        computeQualityBadge(song, isOnWifi, isOnline, streamingConfig)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    private var mediaController: MediaController? = null
    private var controllerFuture: com.google.common.util.concurrent.ListenableFuture<MediaController>? = null
    private var pollJob: Job? = null

    /** The album currently loaded, kept so its upcoming tracks can be re-pointed if the network changes. */
    private data class LoadedQueue(
        val songs: List<SongEntity>,
        val album: AlbumEntity,
        val config: ServerConfig,
        val coverArtUrl: String?,
    )
    private var lastQueue: LoadedQueue? = null

    init {
        connectToService()
        // Wi-Fi <-> mobile data while an album is playing: the track that is playing carries on, but the
        // tracks after it switch to the quality set for the new network, so mobile data isn't drained.
        viewModelScope.launch {
            connectivityMonitor.isOnWifi.drop(1).collect { rebuildUpcomingTracks() }
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val config = ServerConfigStore(context).serverConfig.first()
                if (config.isConfigured) {
                    apiClient = SubsonicApiClient(config)
                }
            } catch (e: Exception) {
                Timber.tag("[Player]").e(e, "Failed to initialise SubsonicApiClient in PlaybackViewModel")
            }
        }
    }

    // ─── Service connection ───────────────────────────────────────────────────

    private fun connectToService() {
        val sessionToken = SessionToken(
            context,
            ComponentName(context, PlaybackService::class.java),
        )

        val future = MediaController.Builder(context, sessionToken).buildAsync()
        controllerFuture = future

        future.addListener(
            {
                try {
                    val controller = future.get()
                    mediaController = controller
                    controller.addListener(controllerListener)
                    updateStateFromController(controller)
                    Timber.tag("[Player]").d("MediaController connected")
                } catch (e: Exception) {
                    Timber.tag("[Player]").e(e, "Failed to connect MediaController")
                }
            },
            MoreExecutors.directExecutor(),
        )
    }

    // ─── Player listener ──────────────────────────────────────────────────────

    private val controllerListener = object : Player.Listener {

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val controller = mediaController ?: return
            if (isPlaying) {
                startPolling()
            } else {
                stopPolling()
                _state.update { it.copy(positionMs = controller.currentPosition) }
            }
            updateStateFromController(controller)
        }

        override fun onPlaybackStateChanged(state: Int) {
            val controller = mediaController ?: return
            updateStateFromController(controller)
        }

        override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
            val controller = mediaController ?: return
            updateStateFromController(controller)
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            val controller = mediaController ?: return
            updateStateFromController(controller)
        }

        override fun onMediaMetadataChanged(mediaMetadata: androidx.media3.common.MediaMetadata) {
            val controller = mediaController ?: return
            updateStateFromController(controller)
        }

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            val isOffline = !connectivityMonitor.isOnline.value
            if (isOffline) {
                _snackbarEvent.tryEmit("Track not downloaded — connect to continue")
                Timber.tag("[Player]").w("Offline playback error (track unavailable): %s", error.message)
            } else {
                Timber.tag("[Player]").e(error, "Player error")
            }
        }
    }

    // ─── State update ─────────────────────────────────────────────────────────

    private fun updateStateFromController(controller: MediaController) {
        val itemCount = controller.mediaItemCount
        val isActive = itemCount > 0
        val currentIndex = controller.currentMediaItemIndex.coerceAtLeast(0)
        val currentItem = controller.currentMediaItem
        val metadata = currentItem?.mediaMetadata

        // Update song ID for star state observation
        _currentSongId.value = currentItem?.mediaId ?: ""

        // Build song title and track number lists from the timeline
        // Use extras for title/artist: in-band audio metadata (ID3/Vorbis) is merged into
        // mediaMetadata by ExoPlayer and can overwrite fields we set (e.g. a stream with no
        // title tag causes title to become null). Extras are never touched by the merge.
        val extras = currentItem?.mediaMetadata?.extras
        val currentSongTitle = extras?.getString("songTitle")
            ?: metadata?.title?.toString()
            ?: ""
        val artistName = extras?.getString("artistName")
            ?: metadata?.artist?.toString()
            ?: ""
        val artistId = extras?.getString("artistId") ?: ""
        val albumId = extras?.getString("albumId") ?: ""
        val coverArtUrl = extras?.getString("coverArtUrl")
        val coverArtId = extras?.getString("coverArtId")

        val titles = mutableListOf<String>()
        val numbers = mutableListOf<Int>()
        val timeline = controller.currentTimeline
        for (i in 0 until timeline.windowCount) {
            val window = Timeline.Window()
            timeline.getWindow(i, window)
            val windowExtras = window.mediaItem.mediaMetadata.extras
            titles.add(
                windowExtras?.getString("songTitle")
                    ?: window.mediaItem.mediaMetadata.title?.toString()
                    ?: ""
            )
            numbers.add(window.mediaItem.mediaMetadata.trackNumber ?: (i + 1))
        }

        _state.update { current ->
            current.copy(
                isActive = isActive,
                isPlaying = controller.isPlaying,
                currentIndex = currentIndex,
                currentSongTitle = currentSongTitle,
                artistName = artistName,
                artistId = artistId,
                albumTitle = metadata?.albumTitle?.toString() ?: "",
                albumId = albumId,
                artworkUri = metadata?.artworkUri,
                coverArtUrl = coverArtUrl,
                coverArtId = coverArtId,
                positionMs = controller.currentPosition,
                bufferedPositionMs = controller.bufferedPosition,
                durationMs = controller.duration.coerceAtLeast(0L),
                songTitles = titles,
                trackNumbers = numbers,
            )
        }
    }

    // ─── Position polling ─────────────────────────────────────────────────────

    private fun startPolling() {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            while (true) {
                delay(500L)
                val controller = mediaController ?: break
                val pos = controller.currentPosition
                val buffered = controller.bufferedPosition
                _state.update { it.copy(positionMs = pos, bufferedPositionMs = buffered) }
            }
        }
    }

    private fun stopPolling() {
        pollJob?.cancel()
        pollJob = null
    }

    // ─── Playback controls ────────────────────────────────────────────────────

    fun play() {
        mediaController?.play()
    }

    fun pause() {
        mediaController?.pause()
    }

    fun playPause() {
        val controller = mediaController ?: return
        if (controller.isPlaying) controller.pause() else controller.play()
    }

    fun next() {
        mediaController?.seekToNextMediaItem()
    }

    fun previous() {
        val controller = mediaController ?: return
        // If more than 3 seconds into the track, seek to start; otherwise go to previous
        if (controller.currentPosition > 3_000L) {
            controller.seekTo(0L)
        } else {
            controller.seekToPreviousMediaItem()
        }
    }

    fun seekTo(positionMs: Long) {
        mediaController?.seekTo(positionMs)
    }

    fun seekToTrack(index: Int) {
        mediaController?.seekTo(index, 0L)
    }

    /**
     * Loads the given album into the player and starts playback from [startIndex].
     *
     * When offline, the cover art bitmap is read from Coil's disk cache before building
     * the [MediaItem]s so the notification and lock screen show artwork without any
     * network request. The disk-cache read is the only async step; media item setup and
     * [MediaController] calls all happen on the Main dispatcher as required.
     */
    fun playAlbum(
        songs: List<SongEntity>,
        album: AlbumEntity,
        startIndex: Int,
        config: ServerConfig,
        coverArtUrl: String?,
    ) {
        val controller = mediaController ?: run {
            Timber.tag("[Player]").w("playAlbum called before MediaController connected")
            return
        }

        viewModelScope.launch {
            val isOnline = connectivityMonitor.isOnline.value
            val artworkBitmap = if (!isOnline) {
                PlaybackService.MediaItemBuilder.loadArtworkBitmapIfCached(context, coverArtUrl, album.coverArtId)
            } else null

            val mediaItems = PlaybackService.MediaItemBuilder.buildMediaItems(
                songs, album, config, coverArtUrl,
                isOnWifi = connectivityMonitor.isOnWifi.value,
                isOnline = isOnline,
                artworkBitmap = artworkBitmap,
                streaming = StreamingConfigStore(context).streamingConfig.first(),
            )
            lastQueue = LoadedQueue(songs, album, config, coverArtUrl)
            controller.setMediaItems(mediaItems, startIndex, 0L)
            controller.prepare()
            controller.play()
            Timber.tag("[Player]").d("playAlbum: %s, startIndex=%d", album.title, startIndex)

            // Record recently played — fire-and-forget on IO
            withContext(Dispatchers.IO) {
                try {
                    db.recentlyPlayedDao().insertAndTrim(
                        RecentlyPlayedEntity(albumId = album.id, playedAt = System.currentTimeMillis()),
                    )
                    Timber.tag("[RecentlyPlayed]").d("Recorded album %s", album.id)
                } catch (e: Exception) {
                    Timber.tag("[RecentlyPlayed]").e(e, "Failed to record recently played for album %s", album.id)
                }
            }
        }
    }

    private suspend fun rebuildUpcomingTracks() {
        val controller = mediaController ?: return
        val queue = lastQueue ?: return
        val count = controller.mediaItemCount
        val next = controller.currentMediaItemIndex + 1
        if (count == 0 || next >= count) return

        val items = PlaybackService.MediaItemBuilder.buildMediaItems(
            queue.songs, queue.album, queue.config, queue.coverArtUrl,
            isOnWifi = connectivityMonitor.isOnWifi.value,
            isOnline = connectivityMonitor.isOnline.value,
            streaming = StreamingConfigStore(context).streamingConfig.first(),
        )
        // Only touch the queue if it is still this album, unchanged.
        if (items.size != count || controller.getMediaItemAt(0).mediaId != items[0].mediaId) return
        controller.replaceMediaItems(next, count, items.subList(next, count))
        Timber.tag("[Player]").d("Network changed: re-pointed %d upcoming tracks", count - next)
    }

    // ─── Stars ────────────────────────────────────────────────────────────────

    fun toggleCurrentSongStar() {
        val songId = _currentSongId.value.takeIf { it.isNotEmpty() } ?: return
        val currentStarred = currentSongStarred.value
        val newStarred = !currentStarred

        viewModelScope.launch {
            withContext(Dispatchers.IO) { db.songDao().updateStarred(songId, newStarred) }
            Timber.tag("[Stars]").d("Song %s starred=%b (optimistic, NowPlaying)", songId, newStarred)

            val client = apiClient
            val isOnline = connectivityMonitor.isOnline.value

            if (client == null || !isOnline) {
                withContext(Dispatchers.IO) {
                    db.pendingStarDao().upsert(
                        PendingStarEntity(
                            targetId = songId,
                            targetType = "song",
                            starred = newStarred,
                            createdAt = System.currentTimeMillis(),
                        ),
                    )
                }
                _snackbarEvent.tryEmit("Will sync when back online")
                Timber.tag("[Stars]").d("Queued pending star for song %s", songId)
                return@launch
            }

            try {
                if (newStarred) client.star(id = songId) else client.unstar(id = songId)
                Timber.tag("[Stars]").d("Song star %b synced: %s", newStarred, songId)
            } catch (e: Exception) {
                Timber.tag("[Stars]").e(e, "Failed to sync star for song %s", songId)
                withContext(Dispatchers.IO) { db.songDao().updateStarred(songId, currentStarred) }
                _snackbarEvent.tryEmit("Couldn't save — try again")
            }
        }
    }

    // ─── Lifecycle ────────────────────────────────────────────────────────────

    override fun onCleared() {
        stopPolling()
        mediaController?.removeListener(controllerListener)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        mediaController = null
        super.onCleared()
    }
}

class PlaybackViewModelFactory(private val context: Context) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T =
        PlaybackViewModel(context.applicationContext) as T
}

// ─── Quality badge helpers ────────────────────────────────────────────────────

private fun computeQualityBadge(
    song: SongEntity?,
    isOnWifi: Boolean,
    isOnline: Boolean,
    streamingConfig: StreamingConfig,
): String {
    if (song == null) return ""
    return when {
        // Mobile online: we transcode — show configured mobile format/bitrate.
        // If mobileFormat is "raw" (no transcode), fall through to original quality.
        isOnline && !isOnWifi && streamingConfig.mobileFormat != "raw" ->
            formatTranscodeQuality(streamingConfig.mobileFormat, streamingConfig.mobileMaxBitRate)
        // WiFi (always stream raw) or offline (local file): show the source file's quality.
        else -> formatOriginalQuality(song.suffix, song.bitRate)
    }
}

private fun formatTranscodeQuality(format: String, maxBitRate: Int): String {
    val label = when (format.lowercase()) {
        "opus" -> "Opus"
        "mp3" -> "MP3"
        "aac" -> "AAC"
        else -> format.replaceFirstChar { it.uppercase() }
    }
    return if (maxBitRate > 0) "$label ${maxBitRate}kbps" else label
}

private val losslessFormats = setOf("flac", "wav", "aiff", "aif", "alac")

private fun formatOriginalQuality(suffix: String?, bitRate: Int?): String {
    val lower = suffix?.lowercase() ?: return ""
    if (lower in losslessFormats) {
        return when (lower) {
            "flac" -> "FLAC"
            "wav" -> "WAV"
            "aiff", "aif" -> "AIFF"
            "alac" -> "ALAC"
            else -> suffix.uppercase()
        }
    }
    val label = when (lower) {
        "opus" -> "Opus"
        "mp3" -> "MP3"
        "aac", "m4a" -> "AAC"
        "ogg", "oga" -> "OGG"
        else -> suffix.uppercase()
    }
    return if (bitRate != null && bitRate > 0) "$label ${bitRate}kbps" else label
}
