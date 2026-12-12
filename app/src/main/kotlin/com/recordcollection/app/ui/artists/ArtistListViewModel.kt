package com.recordcollection.app.ui.artists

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
import com.recordcollection.app.data.db.entity.ArtistEntity
import com.recordcollection.app.data.network.ConnectivityMonitor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Returns the sort key for an artist name, stripping a leading "The " article. */
fun artistSortKey(name: String): String {
    val trimmed = name.trim()
    return if (trimmed.startsWith("The ", ignoreCase = true) && trimmed.length > 4) {
        trimmed.substring(4)
    } else {
        trimmed
    }
}

/** Returns the index letter (A–Z, or # for non-alpha) for fast-scroll. */
fun artistIndexLetter(name: String): String {
    val first = artistSortKey(name).firstOrNull()?.uppercaseChar() ?: '#'
    return if (first.isLetter()) first.toString() else "#"
}

/** An artist and their records, oldest first: one shelf on the Artists tab. */
/** [albums] is what is shown; [totalCount] is every record by the artist in the library. */
data class ArtistShelf(val artist: ArtistEntity, val albums: List<AlbumEntity>, val totalCount: Int = albums.size)

class ArtistListViewModel(
    private val db: AppDatabase,
    configStore: ServerConfigStore,
    private val connectivityMonitor: ConnectivityMonitor,
) : ViewModel() {

    val isOnline: StateFlow<Boolean> get() = connectivityMonitor.isOnline

    /** null = automatic (on when offline); true/false = the user's choice until connectivity changes. */
    private val onPhoneOverride = MutableStateFlow<Boolean?>(null)
    val onPhoneOnly: StateFlow<Boolean> = combine(onPhoneOverride, connectivityMonitor.isOnline) { o, online -> o ?: !online }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), !connectivityMonitor.isOnline.value)

    fun setOnPhoneOnly(value: Boolean?) { onPhoneOverride.value = value }

    private var apiClient: SubsonicApiClient? = null

    // Tracks artist IDs for which a getArtistInfo2 fetch is already in-flight this session.
    private val _fetchingIds = MutableStateFlow<Set<String>>(emptySet())

    init {
        viewModelScope.launch {
            connectivityMonitor.isOnline.drop(1).collect { onPhoneOverride.value = null }
        }
        viewModelScope.launch(Dispatchers.IO) {
            val config = configStore.serverConfig.first()
            if (config.isConfigured) apiClient = SubsonicApiClient(config)
        }
    }

    /**
     * Sorted list of artists. Each artist's [ArtistEntity.artistImageUrl] is the sole image
     * source — never album cover art. Null means "not yet fetched"; empty string means "fetched
     * but no image available". A background fetch is kicked off for any artist with a null URL.
     */
    val artists: StateFlow<List<ArtistEntity>> = db.artistDao().observeAll()
        .map { allArtists ->
            val sorted = allArtists.sortedBy { artistSortKey(it.name).lowercase() }
            val unfetched = sorted.filter { it.artistImageUrl == null }
            if (unfetched.isNotEmpty()) fetchMissingImages(unfetched)
            sorted
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList(),
        )

    /** Each artist with their records in the order they were made. */
    val shelves: StateFlow<List<ArtistShelf>> = combine(
        artists,
        db.albumDao().observeAll()
            .map { list -> list.map { it.copy(downloadProgress = 0) } }
            .distinctUntilChanged(),
        onPhoneOnly,
    ) { artistList, albumList, onPhone ->
        val byArtist = albumList.groupBy { it.artistId }
        artistList.mapNotNull { artist ->
            val all = byArtist[artist.id] ?: emptyList()
            val shown = if (onPhone) all.filter { it.downloadState == DownloadState.COMPLETE } else all
            if (onPhone && shown.isEmpty()) null   // nothing of this artist on the phone
            else ArtistShelf(
                artist = artist,
                albums = shown.sortedWith(
                    compareBy<AlbumEntity> { it.year?.takeIf { y -> y > 0 } ?: Int.MAX_VALUE }
                        .thenBy { it.title.lowercase() },
                ),
                totalCount = all.size,
            )
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList(),
    )

    fun getCoverArtUrl(coverArtId: String, size: Int = 300): String? =
        apiClient?.getCoverArtUrl(coverArtId, size)

    private fun fetchMissingImages(artists: List<ArtistEntity>) {
        viewModelScope.launch(Dispatchers.IO) {
            val client = apiClient ?: return@launch
            val alreadyFetching = _fetchingIds.value
            val toFetch = artists.filter { it.id !in alreadyFetching }
            if (toFetch.isEmpty()) return@launch

            _fetchingIds.value = alreadyFetching + toFetch.map { it.id }.toSet()
            toFetch.forEach { artist ->
                val url = runCatching { client.getArtistInfo(artist.id) }.getOrNull()
                // Store the URL, or "" to mark "fetched but no image" and avoid re-fetching.
                db.artistDao().updateArtistImageUrl(artist.id, url ?: "")
            }
        }
    }
}

class ArtistListViewModelFactory(private val context: Context) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        val app = context.applicationContext as RecordCollectionApp
        return ArtistListViewModel(
            db = app.database,
            configStore = ServerConfigStore(app),
            connectivityMonitor = app.connectivityMonitor,
        ) as T
    }
}
