package com.recordcollection.app.ui.downloads

import android.content.Context
import android.os.StatFs
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.recordcollection.app.RecordCollectionApp
import com.recordcollection.app.data.api.SubsonicApiClient
import com.recordcollection.app.data.datastore.ServerConfigStore
import com.recordcollection.app.data.db.entity.AlbumEntity
import com.recordcollection.app.data.db.entity.DownloadState
import com.recordcollection.app.data.download.DownloadRepository
import com.recordcollection.app.data.network.ConnectivityMonitor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

/** One downloaded (or partly downloaded) record and the space it takes on the phone. */
data class DownloadItem(val album: AlbumEntity, val bytes: Long)

data class DownloadsUiState(
    val items: List<DownloadItem> = emptyList(),
    val totalBytes: Long = 0,
    val freeBytes: Long = 0,
    val loaded: Boolean = false,
)

class DownloadsViewModel(
    private val appContext: Context,
    private val db: com.recordcollection.app.data.db.AppDatabase,
    private val repository: DownloadRepository,
    private val connectivityMonitor: ConnectivityMonitor,
    configStore: ServerConfigStore,
) : ViewModel() {

    private var apiClient: SubsonicApiClient? = null
    val isOnline: StateFlow<Boolean> get() = connectivityMonitor.isOnline

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val config = configStore.serverConfig.first()
            if (config.isConfigured) apiClient = SubsonicApiClient(config)
        }
    }

    val state: StateFlow<DownloadsUiState> = db.albumDao().observeAll()
        .map { all ->
            // Ignore the progress counter so a running download doesn't rebuild the list every chunk.
            all.filter { it.downloadState == DownloadState.COMPLETE || it.downloadState == DownloadState.PARTIAL }
                .map { it.copy(downloadProgress = 0) }
        }
        .distinctUntilChanged()
        .map { albums ->
            val items = albums.map { a -> DownloadItem(a, folderSize(File(appContext.filesDir, "downloads/${a.id}"))) }
                .sortedBy { it.album.title.lowercase() }
            DownloadsUiState(
                items = items,
                totalBytes = items.sumOf { it.bytes },
                freeBytes = runCatching { StatFs(appContext.filesDir.path).availableBytes }.getOrDefault(0L),
                loaded = true,
            )
        }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DownloadsUiState())

    fun remove(albumId: String) {
        viewModelScope.launch { repository.cancelDownload(albumId) }
    }

    fun getCoverArtUrl(coverArtId: String, size: Int = 600): String? = apiClient?.getCoverArtUrl(coverArtId, size)

    private fun folderSize(dir: File): Long =
        if (!dir.exists()) 0L else dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
}

class DownloadsViewModelFactory(private val context: Context) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        val app = context.applicationContext as RecordCollectionApp
        return DownloadsViewModel(
            appContext = app,
            db = app.database,
            repository = app.downloadRepository,
            connectivityMonitor = app.connectivityMonitor,
            configStore = ServerConfigStore(app),
        ) as T
    }
}
