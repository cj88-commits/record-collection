package com.recordcollection.app.ui.random

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.recordcollection.app.RecordCollectionApp
import com.recordcollection.app.data.api.SubsonicApiClient
import com.recordcollection.app.data.datastore.ServerConfigStore
import com.recordcollection.app.data.db.AppDatabase
import com.recordcollection.app.data.db.entity.AlbumEntity
import com.recordcollection.app.data.db.entity.DownloadState
import com.recordcollection.app.data.network.ConnectivityMonitor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** One pulled record, the reason it is worth a look, and the last few pulls before it. */
data class RandomUiState(
    val current: AlbumEntity? = null,
    val reason: String? = null,
    val earlier: List<AlbumEntity> = emptyList(),
    val loaded: Boolean = false,
    /** Offline: the draw is limited to records stored on the phone. */
    val offline: Boolean = false,
    val poolSize: Int = 0,
)

class RandomViewModel(
    private val db: AppDatabase,
    private val configStore: ServerConfigStore,
    private val connectivityMonitor: ConnectivityMonitor,
) : ViewModel() {

    private var apiClient: SubsonicApiClient? = null

    private val _state = MutableStateFlow(RandomUiState())
    val state: StateFlow<RandomUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val config = configStore.serverConfig.first()
            if (config.isConfigured) apiClient = SubsonicApiClient(config)
        }
        pull()
    }

    /**
     * Pulls another record, uniformly at random from the whole collection (only downloaded records
     * while offline). Never repeats the current record or the last few pulls unless the crate is
     * too small to avoid it. The previous record joins the "earlier" strip.
     */
    fun pull() {
        viewModelScope.launch(Dispatchers.IO) {
            val isOnline = connectivityMonitor.isOnline.value
            val all = db.albumDao().getAll()
            val pool = if (isOnline) all else all.filter { it.downloadState == DownloadState.COMPLETE }
            val before = _state.value
            if (pool.isEmpty()) {
                _state.value = before.copy(current = null, reason = null, loaded = true, offline = !isOnline, poolSize = 0)
                return@launch
            }
            val seen = (listOfNotNull(before.current) + before.earlier).map { it.id }.toSet()
            val fresh = pool.filter { it.id !in seen }.ifEmpty { pool.filter { it.id != before.current?.id } }
            val next = (fresh.ifEmpty { pool }).random()
            _state.value = RandomUiState(
                current = next,
                reason = reasonFor(next),
                earlier = (listOfNotNull(before.current) + before.earlier).filter { it.id != next.id }.take(MAX_EARLIER),
                loaded = true,
                offline = !isOnline,
                poolSize = pool.size,
            )
        }
    }

    /** Takes a record from the earlier strip back as the current one. */
    fun bringBack(album: AlbumEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            val before = _state.value
            _state.value = RandomUiState(
                current = album,
                reason = reasonFor(album),
                earlier = (listOfNotNull(before.current) + before.earlier).filter { it.id != album.id }.take(MAX_EARLIER),
                loaded = true,
                offline = before.offline,
                poolSize = before.poolSize,
            )
        }
    }

    /**
     * One honest line. The app keeps timestamps for your last 50 plays, so a record outside that
     * window is "not played lately" rather than a claim about how long it has been.
     */
    private suspend fun reasonFor(album: AlbumEntity): String {
        val lastPlayed = db.recentlyPlayedDao().observeRecent().first()
            .filter { it.albumId == album.id }
            .maxOfOrNull { it.playedAt }
        return when {
            lastPlayed != null -> "Last played ${ago(lastPlayed)}"
            album.starred -> "One of your starred records, not played lately"
            else -> "Not played lately"
        }
    }

    private fun ago(thenMs: Long): String {
        val days = ((System.currentTimeMillis() - thenMs) / 86_400_000L).toInt()
        return when {
            days < 1 -> "today"
            days == 1 -> "yesterday"
            days < 14 -> "$days days ago"
            days < 60 -> "${days / 7} weeks ago"
            days < 365 -> "${days / 30} months ago"
            else -> "over a year ago"
        }
    }

    fun getCoverArtUrl(coverArtId: String, size: Int = 300): String? =
        apiClient?.getCoverArtUrl(coverArtId, size)

    private companion object { const val MAX_EARLIER = 4 }
}

class RandomViewModelFactory(private val context: Context) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        val app = context.applicationContext as RecordCollectionApp
        return RandomViewModel(
            db = app.database,
            configStore = ServerConfigStore(app),
            connectivityMonitor = app.connectivityMonitor,
        ) as T
    }
}
