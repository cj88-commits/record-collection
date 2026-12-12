package com.recordcollection.app.ui.albums

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.recordcollection.app.RecordCollectionApp
import com.recordcollection.app.data.api.SubsonicApiClient
import com.recordcollection.app.data.db.AppDatabase
import com.recordcollection.app.data.db.entity.AlbumEntity
import com.recordcollection.app.data.db.entity.DownloadState
import com.recordcollection.app.data.db.entity.RecentlyPlayedEntity
import com.recordcollection.app.data.datastore.ServerConfigStore
import com.recordcollection.app.data.network.ConnectivityMonitor
import com.recordcollection.app.data.repository.SyncErrorType
import com.recordcollection.app.data.repository.SyncRepository
import com.recordcollection.app.data.repository.SyncState
import com.recordcollection.app.ui.common.sectionOf
import com.recordcollection.app.ui.common.sectionRank
import com.recordcollection.app.ui.common.sortKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import timber.log.Timber

// ─── Grid item model ──────────────────────────────────────────────────────────

sealed class AlbumGridItem {
    /** Full-width section divider label (letter for A–Z, decade for By Year). */
    data class SectionHeader(val label: String) : AlbumGridItem()
    data class Album(val album: AlbumEntity) : AlbumGridItem()
}

// ─── UI state ────────────────────────────────────────────────────────────────

/** Narrowing of the crate. Applies on top of whichever sort order is selected. */
data class BrowseFilters(
    val genre: String? = null,
    val decade: Int? = null,
    val query: String = "",
    val kind: ReleaseKind = ReleaseKind.ALL,
) {
    val isActive: Boolean get() = genre != null || decade != null || query.isNotBlank() || kind != ReleaseKind.ALL
}

/**
 * A single or EP rather than a full record: three tracks or fewer, under 15 minutes,
 * or a title tagged like "[Single]", "(EP)" or "[Digital 45]".
 */
fun AlbumEntity.isShortRelease(): Boolean =
    songCount in 1..3 || (duration in 1..899) || SHORT_TAG.containsMatchIn(title)

private val SHORT_TAG = Regex("""[\[(]\s*(single|ep|digital 45|maxi[- ]single|7"|12")\s*[\])]""", RegexOption.IGNORE_CASE)

data class AlbumGridUiState(
    val gridItems: List<AlbumGridItem> = emptyList(),
    /** Showing only records stored on the phone (automatic when offline, or chosen with the chip). */
    val onPhoneOnly: Boolean = false,
    /** How many records in the whole library are stored on the phone. */
    val onPhoneCount: Int = 0,
    /** Distinct genres and decades in the whole library, for the filter menus. */
    val genres: List<String> = emptyList(),
    val decades: List<Int> = emptyList(),
    val syncState: SyncState = SyncState.IDLE,
    val isOnline: Boolean = true,
) {
    val hasAlbums: Boolean get() = gridItems.any { it is AlbumGridItem.Album }
}

// ─── ViewModel ───────────────────────────────────────────────────────────────

class AlbumGridViewModel(
    private val db: AppDatabase,
    private val syncRepository: SyncRepository,
    private val connectivityMonitor: ConnectivityMonitor,
    private val configStore: ServerConfigStore,
    private val prefs: android.content.SharedPreferences,
) : ViewModel() {

    private val _sortOrder = MutableStateFlow(
        runCatching { AlbumSortOrder.valueOf(prefs.getString(KEY_SORT, null) ?: "") }.getOrDefault(AlbumSortOrder.TITLE),
    )
    val sortOrder: StateFlow<AlbumSortOrder> = _sortOrder

    /** null = automatic (on when offline); true/false = the user's choice until connectivity changes. */
    private val _onPhoneOverride = MutableStateFlow<Boolean?>(null)
    private val onPhoneOnly: Flow<Boolean> =
        combine(_onPhoneOverride, connectivityMonitor.isOnline) { override, online -> override ?: !online }

    fun setOnPhoneOnly(value: Boolean?) { _onPhoneOverride.value = value }

    // Kept for the life of the process, so the crate stays narrowed when you visit Settings or a record and come back.
    private val _filters = MutableStateFlow(
        BrowseSession.filters.copy(kind = runCatching { ReleaseKind.valueOf(prefs.getString(KEY_KIND, null) ?: "") }.getOrDefault(ReleaseKind.ALL)),
    )
    val filters: StateFlow<BrowseFilters> = _filters

    /** Covers across: 2 (large), 3 (default) or 4 (dense). Remembered between visits. */
    private val _columns = MutableStateFlow(prefs.getInt(KEY_COLUMNS, 3).coerceIn(2, 4))
    val columns: StateFlow<Int> = _columns

    private val _viewMode = MutableStateFlow(
        if (prefs.getString(KEY_MODE, "flip") == "grid") BrowseMode.GRID else BrowseMode.FLIP,
    )
    val viewMode: StateFlow<BrowseMode> = _viewMode

    fun setViewMode(mode: BrowseMode) {
        if (mode == _viewMode.value) return
        _viewMode.value = mode
        prefs.edit().putString(KEY_MODE, if (mode == BrowseMode.FLIP) "flip" else "grid").apply()
    }

    fun setColumns(n: Int) {
        val v = n.coerceIn(2, 4)
        if (v == _columns.value) return
        _columns.value = v
        prefs.edit().putInt(KEY_COLUMNS, v).apply()
    }

    fun setGenre(genre: String?) { _filters.value = _filters.value.copy(genre = genre) }
    fun setDecade(decade: Int?) { _filters.value = _filters.value.copy(decade = decade) }
    fun setQuery(query: String) { _filters.value = _filters.value.copy(query = query) }
    fun setKind(kind: ReleaseKind) {
        _filters.value = _filters.value.copy(kind = kind)
        prefs.edit().putString(KEY_KIND, kind.name).apply()
    }
    fun clearFilters() {
        _filters.value = BrowseFilters()
        prefs.edit().putString(KEY_KIND, ReleaseKind.ALL.name).apply()
    }

    val uiState: StateFlow<AlbumGridUiState> = combine(
        // Strip downloadProgress before diffing: progress ticks on every chunk written, which
        // would otherwise rebuild the entire grid on every download update. Only downloadState
        // transitions (NONE→QUEUED→DOWNLOADING→COMPLETE) need to trigger a grid rebuild.
        db.albumDao().observeAll()
            .map { albums -> albums.map { it.copy(downloadProgress = 0) } }
            .distinctUntilChanged(),
        db.recentlyPlayedDao().observeRecent().distinctUntilChanged(),
        combine(_sortOrder, _filters, onPhoneOnly) { sort, filters, onPhone -> Triple(sort, filters, onPhone) },
        syncRepository.syncState,
        connectivityMonitor.isOnline,
    ) { albums, recentlyPlayed, view, syncState, isOnline ->
        val (sortOrder, filters, onPhone) = view
        val onPhoneAlbums = albums.filter { it.downloadState == DownloadState.COMPLETE }
        val narrowed = applyFilters(if (onPhone) onPhoneAlbums else albums, filters)
        AlbumGridUiState(
            gridItems = try {
                buildGridItems(narrowed, recentlyPlayed, sortOrder)
            } catch (e: Exception) {
                Timber.tag("[UI]").e(e, "buildGridItems crashed for sort=%s", sortOrder)
                emptyList()
            },
            onPhoneOnly = onPhone,
            onPhoneCount = onPhoneAlbums.size,
            genres = (if (onPhone) onPhoneAlbums else albums).mapNotNull { it.genre?.trim()?.takeIf(String::isNotEmpty) }.distinct().sortedBy { it.lowercase() },
            decades = (if (onPhone) onPhoneAlbums else albums).mapNotNull { it.year?.let { y -> (y / 10) * 10 } }.distinct().sorted(),
            syncState = syncState,
            isOnline = isOnline,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AlbumGridUiState(),
    )

    private val _snackbarEvent = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val snackbarEvent: SharedFlow<String> = _snackbarEvent.asSharedFlow()

    private var apiClient: SubsonicApiClient? = null

    private val _isApiClientReady = MutableStateFlow(false)
    val isApiClientReady: StateFlow<Boolean> = _isApiClientReady.asStateFlow()

    init {
        viewModelScope.launch { _filters.collect { BrowseSession.filters = it } }
        viewModelScope.launch {
            // A change of connectivity hands control back to the automatic behaviour.
            connectivityMonitor.isOnline.drop(1).collect { _onPhoneOverride.value = null }
        }
        viewModelScope.launch(Dispatchers.IO) {
            val config = configStore.serverConfig.first()
            if (config.isConfigured) {
                apiClient = SubsonicApiClient(config)
            }
            _isApiClientReady.value = true
        }
        syncRepository.triggerSync(force = false)

        viewModelScope.launch {
            syncRepository.syncError.collect { errorType ->
                val message = when (errorType) {
                    SyncErrorType.TIMEOUT -> "Connection timed out — check your server"
                    SyncErrorType.AUTH_FAILED -> "Authentication failed — check Settings"
                    SyncErrorType.SERVER_ERROR -> "Server error — try again later"
                    SyncErrorType.NETWORK_ERROR -> null
                }
                if (message != null) _snackbarEvent.tryEmit(message)
            }
        }
    }

    fun refresh() = syncRepository.triggerSync(force = true)

    fun setSortOrder(order: AlbumSortOrder) {
        _sortOrder.value = order
        prefs.edit().putString(KEY_SORT, order.name).apply()
    }

    // ─── Scroll position (firstVisibleItemIndex, firstVisibleItemScrollOffset) ─

    private val scrollPositions = mutableMapOf<AlbumSortOrder, Pair<Int, Int>>()

    fun saveScrollPosition(order: AlbumSortOrder, index: Int, offset: Int) {
        scrollPositions[order] = index to offset
    }

    fun getScrollPosition(order: AlbumSortOrder): Pair<Int, Int> =
        scrollPositions[order] ?: (0 to 0)

    fun getCoverArtUrl(coverArtId: String, size: Int = 300): String? =
        apiClient?.getCoverArtUrl(coverArtId, size)

    private fun applyFilters(albums: List<AlbumEntity>, f: BrowseFilters): List<AlbumEntity> {
        if (!f.isActive) return albums
        val q = f.query.trim().lowercase()
        return albums.filter { a ->
            (f.kind == ReleaseKind.ALL || (a.isShortRelease() == (f.kind == ReleaseKind.SHORT))) &&
                (f.genre == null || a.genre?.trim().equals(f.genre, ignoreCase = true)) &&
                (f.decade == null || (a.year != null && (a.year / 10) * 10 == f.decade)) &&
                (q.isEmpty() || a.title.lowercase().contains(q) || a.artistName.lowercase().contains(q))
        }
    }

    private fun withSections(sorted: List<AlbumEntity>, section: (AlbumEntity) -> String): List<AlbumGridItem> =
        buildList {
            var last = ""
            for (album in sorted) {
                val label = section(album)
                if (label != last) { add(AlbumGridItem.SectionHeader(label)); last = label }
                add(AlbumGridItem.Album(album))
            }
        }

    private fun buildGridItems(
        albums: List<AlbumEntity>,
        recentlyPlayed: List<RecentlyPlayedEntity>,
        order: AlbumSortOrder,
    ): List<AlbumGridItem> = when (order) {

        AlbumSortOrder.ARTIST -> {
            // Filed like a shelf: by artist, then oldest to newest. Sections are decided by the sort
            // key, so "The Beatles" is under B and a bare "…" or "(" never makes a section of its own.
            val sorted = albums.sortedWith(
                compareBy<AlbumEntity> { sectionRank(sectionOf(it.artistName)) }
                    .thenBy { sortKey(it.artistName) }
                    .thenBy { it.year?.takeIf { y -> y > 0 } ?: Int.MAX_VALUE }
                    .thenBy { sortKey(it.title) },
            )
            withSections(sorted) { sectionOf(it.artistName) }
        }

        AlbumSortOrder.TITLE -> {
            val sorted = albums.sortedWith(
                compareBy<AlbumEntity> { sectionRank(sectionOf(it.title)) }.thenBy { sortKey(it.title) },
            )
            withSections(sorted) { sectionOf(it.title) }
        }

        AlbumSortOrder.BY_YEAR -> {
            val sorted = albums.sortedWith(
                compareBy<AlbumEntity> { it.year ?: Int.MAX_VALUE }.thenBy { it.title.lowercase() },
            )
            buildList {
                var lastDecade = ""
                for (album in sorted) {
                    val decade = album.year?.let { "${(it / 10) * 10}s" } ?: "Unknown"
                    if (decade != lastDecade) {
                        add(AlbumGridItem.SectionHeader(decade))
                        lastDecade = decade
                    }
                    add(AlbumGridItem.Album(album))
                }
            }
        }

        AlbumSortOrder.RECENTLY_PLAYED -> {
            val recentIds = recentlyPlayed.map { it.albumId }
            val recentSet = recentIds.toHashSet()
            albums.filter { it.id in recentSet }
                .sortedBy { recentIds.indexOf(it.id) }
                .map { AlbumGridItem.Album(it) }
        }

        AlbumSortOrder.STARRED ->
            albums.filter { it.starred }
                .sortedBy { sortKey(it.title) }
                .map { AlbumGridItem.Album(it) }
    }
}

/** Process-wide memory of how the crate is narrowed. */
object BrowseSession {
    @Volatile var filters: BrowseFilters = BrowseFilters()
}

class AlbumGridViewModelFactory(private val context: Context) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        val app = context.applicationContext as RecordCollectionApp
        return AlbumGridViewModel(
            db = app.database,
            syncRepository = app.syncRepository,
            connectivityMonitor = app.connectivityMonitor,
            configStore = ServerConfigStore(context.applicationContext),
            prefs = context.applicationContext.getSharedPreferences("browse_prefs", Context.MODE_PRIVATE),
        ) as T
    }
}

private const val KEY_COLUMNS = "album_grid_columns"
private const val KEY_MODE = "album_browse_mode"
private const val KEY_SORT = "album_sort_order"
private const val KEY_KIND = "album_release_kind"

/** How the Albums tab shows the crate: a grid for scanning, or one big sleeve at a time. */
enum class BrowseMode { GRID, FLIP }
