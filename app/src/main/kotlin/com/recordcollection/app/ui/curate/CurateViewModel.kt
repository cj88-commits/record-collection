package com.recordcollection.app.ui.curate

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
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The conversation: first the decade, then the mood, then one record. */
enum class CurateStage { DECADE, MOOD, RESULT }

data class CurateUiState(
    val stage: CurateStage = CurateStage.DECADE,
    /** The answers so far. null = "no preference". */
    val decade: Int? = null,
    val mood: Mood? = null,
    /** What can be answered at the current step. */
    val decades: List<Int> = emptyList(),
    val moods: List<Mood> = emptyList(),
    /** The record suggested, and the plain fact it is suggested with. */
    val pick: AlbumEntity? = null,
    val reason: String? = null,
    /** How many records fit the answers (shown only as a hint). */
    val matches: Int = 0,
    val loaded: Boolean = false,
)

/**
 * Curate as a short conversation with someone who knows records: it asks for a decade, then a mood,
 * and then suggests one record. Nothing plays or queues. Moods are provisional (guessed from genre)
 * until the library has been tagged.
 */
class CurateViewModel(
    private val db: AppDatabase,
    private val configStore: ServerConfigStore,
    private val connectivityMonitor: ConnectivityMonitor,
) : ViewModel() {

    private var apiClient: SubsonicApiClient? = null

    private class Library(val albums: List<AlbumEntity>, val moods: Map<String, List<Mood>>, val online: Boolean)

    private class Talk(
        val stage: CurateStage = CurateStage.DECADE,
        val decade: Int? = null,
        val mood: Mood? = null,
        val pick: AlbumEntity? = null,
        val reason: String? = null,
        val offered: Set<String> = emptySet(),
    )

    private val talk = MutableStateFlow(Talk())

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val config = configStore.serverConfig.first()
            if (config.isConfigured) apiClient = SubsonicApiClient(config)
        }
    }

    // Moods are worked out once per library change, not on every answer.
    private val library: StateFlow<Library?> = combine(
        db.albumDao().observeAll().map { l -> l.map { it.copy(downloadProgress = 0) } }.distinctUntilChanged()
            .map { albums -> albums to ProvisionalMoods.forAll(albums) }.flowOn(Dispatchers.Default),
        connectivityMonitor.isOnline,
    ) { (albums, moods), online -> Library(albums, moods, online) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private fun decadeOf(a: AlbumEntity) = a.year?.takeIf { it > 0 }?.let { (it / 10) * 10 }

    private fun Library.pool() = if (online) albums else albums.filter { it.downloadState == DownloadState.COMPLETE }

    private fun Library.matching(decade: Int?, mood: Mood?): List<AlbumEntity> = pool().filter { a ->
        (decade == null || decadeOf(a) == decade) && (mood == null || mood in moods[a.id].orEmpty())
    }

    val state: StateFlow<CurateUiState> = combine(library, talk) { lib, t ->
        if (lib == null) return@combine CurateUiState()
        CurateUiState(
            stage = t.stage,
            decade = t.decade,
            mood = t.mood,
            decades = lib.pool().mapNotNull(::decadeOf).distinct().sorted(),
            moods = Mood.entries.filter { m -> lib.matching(t.decade, m).isNotEmpty() },
            pick = t.pick,
            reason = t.reason,
            matches = lib.matching(t.decade, t.mood).size,
            loaded = true,
        )
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CurateUiState())

    /** Answer the first question. A decade with no mood to ask about goes straight to a record. */
    fun answerDecade(decade: Int?) {
        val lib = library.value ?: return
        val moods = Mood.entries.filter { lib.matching(decade, it).isNotEmpty() }
        talk.value = Talk(stage = CurateStage.MOOD, decade = decade)
        if (moods.isEmpty()) suggest(decade, null, emptySet())
    }

    fun answerMood(mood: Mood?) {
        val t = talk.value
        suggest(t.decade, mood, emptySet())
    }

    /** Another record for the same answers. */
    fun another() {
        val t = talk.value
        suggest(t.decade, t.mood, t.offered)
    }

    fun startOver() { talk.value = Talk() }

    /** One step back: from the record to the mood question, from there to the decade question. */
    fun back() {
        val t = talk.value
        talk.value = when (t.stage) {
            CurateStage.RESULT -> Talk(stage = CurateStage.MOOD, decade = t.decade)
            else -> Talk()
        }
    }

    private fun suggest(decade: Int?, mood: Mood?, offered: Set<String>) {
        viewModelScope.launch(Dispatchers.IO) {
            val lib = library.value ?: return@launch
            val crate = lib.matching(decade, mood)
            if (crate.isEmpty()) { talk.value = Talk(); return@launch }
            val recent = db.recentlyPlayedDao().observeRecent().first()
            val justPlayed = recent.firstOrNull()?.albumId
            var fresh = crate.filter { it.id !in offered && it.id != justPlayed }
            var seen = offered
            if (fresh.isEmpty()) { fresh = crate.filter { it.id != talk.value.pick?.id }.ifEmpty { crate }; seen = emptySet() }
            val next = fresh.random()
            val lastPlayed = recent.filter { it.albumId == next.id }.maxOfOrNull { it.playedAt }
            val bits = buildList {
                add(listOfNotNull(mood?.label, decade?.let { "${it}s" }).joinToString(", ").ifEmpty { "From the whole collection" })
                when {
                    lastPlayed != null -> add("last played ${ago(lastPlayed)}")
                    next.starred -> add("one of your starred records")
                    else -> add("not played here yet")
                }
            }
            talk.value = Talk(
                stage = CurateStage.RESULT, decade = decade, mood = mood, pick = next,
                reason = bits.joinToString(". ") { it.replaceFirstChar { c -> c.uppercase() } } + ".",
                offered = seen + next.id,
            )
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
            days < 730 -> "over a year ago"
            else -> "${days / 365} years ago"
        }
    }

    fun getCoverArtUrl(coverArtId: String, size: Int = 600): String? = apiClient?.getCoverArtUrl(coverArtId, size)
}

class CurateViewModelFactory(private val context: Context) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        val app = context.applicationContext as RecordCollectionApp
        return CurateViewModel(
            db = app.database,
            configStore = ServerConfigStore(app),
            connectivityMonitor = app.connectivityMonitor,
        ) as T
    }
}
