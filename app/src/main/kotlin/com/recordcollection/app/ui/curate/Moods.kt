package com.recordcollection.app.ui.curate

import com.recordcollection.app.data.db.entity.AlbumEntity
import java.text.Normalizer

/** The mood words Curate offers. The same list the tagging project will write into the files. */
enum class Mood(val label: String) {
    MELLOW("Mellow"), WARM("Warm"), BRIGHT("Bright"), DRIVING("Driving"), HEAVY("Heavy"),
    DARK("Dark"), DREAMY("Dreamy"), MELANCHOLY("Melancholy"), EUPHORIC("Euphoric"), RAW("Raw"),
}

/**
 * Stand-in moods, guessed from the genre tag, so Curate can be tried before any record is tagged.
 * Replaced by real tags (read from the server) once the tagging project has run. A record with no
 * genre borrows the moods most common among the same artist's other records.
 */
object ProvisionalMoods {

    private val rules: List<Pair<Mood, List<String>>> = listOf(
        Mood.HEAVY to listOf("metal", "hard rock", "hardcore", "grunge"),
        Mood.DARK to listOf("goth", "industrial", "darkwave", "doom"),
        Mood.DREAMY to listOf("shoegaze", "dream", "ambient", "chillout", "downtempo"),
        Mood.EUPHORIC to listOf("techno", "trance", "rave"),
        Mood.MELLOW to listOf("jazz", "swing", "soundtrack", "folk", "classical", "ambient", "singer", "acoustic", "ballad", "lounge", "bossa", "easy listening"),
        Mood.WARM to listOf("blues", "soul", "r&b", "rnb", "r & b", "funk", "country", "reggae", "gospel"),
        Mood.BRIGHT to listOf("pop", "dance", "disco", "synth", "edm", "house", "electro"),
        Mood.DRIVING to listOf("rock", "indie", "alternativ", "punk", "hip-hop", "hip hop", "hiphop", "rap", "new wave"),
        Mood.RAW to listOf("garage", "lo-fi", "lofi"),
    )

    /** At most two moods for one genre string, in the order of [rules]. */
    fun fromGenre(genre: String?): List<Mood> {
        val g = genre?.trim()?.takeIf { it.isNotEmpty() }?.let {
            Normalizer.normalize(it, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase()
        } ?: return emptyList()
        return rules.filter { (_, words) -> words.any { g.contains(it) } }.map { it.first }.take(2)
    }

    /** Moods for every album, including those inherited from the same artist's other records. */
    fun forAll(albums: List<AlbumEntity>): Map<String, List<Mood>> {
        val own = albums.associate { it.id to fromGenre(it.genre) }
        val byArtist: Map<String, List<Mood>> = albums.groupBy { it.artistId }.mapValues { (_, list) ->
            list.flatMap { own[it.id].orEmpty() }
                .groupingBy { it }.eachCount()
                .entries.sortedByDescending { it.value }.take(2).map { it.key }
        }
        return albums.associate { a ->
            a.id to own[a.id].orEmpty().ifEmpty { byArtist[a.artistId].orEmpty() }
        }
    }
}
