package com.recordcollection.app.ui.artists

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.recordcollection.app.RecordCollectionApp
import com.recordcollection.app.data.api.SubsonicApiClient
import com.recordcollection.app.data.datastore.ServerConfigStore
import com.recordcollection.app.data.db.AppDatabase
import com.recordcollection.app.data.db.entity.DownloadState
import com.recordcollection.app.data.network.ConnectivityMonitor
import com.recordcollection.app.ui.common.sectionOf
import com.recordcollection.app.ui.common.sectionRank
import com.recordcollection.app.ui.common.sortKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** One artist in the flip: the photo, and what the library holds by them. */
data class ArtistCard(
    val id: String,
    val name: String,
    /** The artist photo. null = not fetched yet, "" = the server has none. */
    val imageUrl: String?,
    val records: Int,
    val firstYear: Int?,
    val lastYear: Int?,
)

data class ArtistFlipState(
    val artists: List<ArtistCard> = emptyList(),
    /** Section label (letter) to the index of its first artist, for the jump bar. */
    val sections: List<Pair<String, Int>> = emptyList(),
    val isOnline: Boolean = true,
    val loaded: Boolean = false,
)

/** The Artists tab: artists in a row of photos, to flip through. Opening one shows their records. */
class ArtistFlipViewModel(
    private val db: AppDatabase,
    configStore: ServerConfigStore,
    private val connectivityMonitor: ConnectivityMonitor,
) : ViewModel() {

    private var apiClient: SubsonicApiClient? = null
    private val fetching = MutableStateFlow<Set<String>>(emptySet())

    /** Where the flip was left, so coming back from an artist's page lands on the same artist. */
    var position: Int = 0

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val config = configStore.serverConfig.first()
            if (config.isConfigured) apiClient = SubsonicApiClient(config)
        }
    }

    val state: StateFlow<ArtistFlipState> = combine(
        db.artistDao().observeAll(),
        db.albumDao().observeAll().map { l -> l.map { it.copy(downloadProgress = 0) } }.distinctUntilChanged(),
        connectivityMonitor.isOnline,
    ) { artists, albums, online ->
        val byArtist = albums.groupBy { it.artistId }
        val cards = artists.mapNotNull { a ->
            val all = byArtist[a.id].orEmpty()
            val shown = if (online) all else all.filter { it.downloadState == DownloadState.COMPLETE }
            if (shown.isEmpty()) return@mapNotNull null   // no records (or none on the phone while offline)
            val years = shown.mapNotNull { it.year?.takeIf { y -> y > 0 } }
            ArtistCard(a.id, a.name, a.artistImageUrl, shown.size, years.minOrNull(), years.maxOrNull())
        }.sortedWith(compareBy<ArtistCard> { sectionRank(sectionOf(it.name)) }.thenBy { sortKey(it.name) })
        fetchMissingImages(cards.filter { it.imageUrl == null }.map { it.id })
        val sections = buildList {
            var last = ""
            cards.forEachIndexed { i, c ->
                val label = sectionOf(c.name)
                if (label != last) { add(label to i); last = label }
            }
        }
        ArtistFlipState(cards, sections, online, loaded = true)
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ArtistFlipState())

    /** Asks the server for photos not fetched yet. "" is stored for "none", so it is not asked again. */
    private fun fetchMissingImages(ids: List<String>) {
        val todo = ids.filter { it !in fetching.value }
        if (todo.isEmpty()) return
        fetching.value = fetching.value + todo
        viewModelScope.launch(Dispatchers.IO) {
            val client = apiClient ?: run { fetching.value = fetching.value - todo.toSet(); return@launch }
            todo.forEach { id ->
                val url = runCatching { client.getArtistInfo(id) }.getOrNull()
                db.artistDao().updateArtistImageUrl(id, url ?: "")
            }
        }
    }
}

class ArtistFlipViewModelFactory(private val context: Context) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        val app = context.applicationContext as RecordCollectionApp
        return ArtistFlipViewModel(
            db = app.database,
            configStore = ServerConfigStore(app),
            connectivityMonitor = app.connectivityMonitor,
        ) as T
    }
}
