package com.recordcollection.app.ui.common

import java.text.Normalizer

/**
 * How a crate is filed: ignore leading punctuation and a leading "The", "A" or "An",
 * so "The Beatles" sits under B and "(What's the Story) Morning Glory?" under W.
 * Other languages' articles are left alone on purpose ("Die Antwoord", "The The" are real names).
 */
fun sortKey(name: String): String {
    var s = name.trim().dropWhile { !it.isLetterOrDigit() }
    for (article in ARTICLES) {
        if (s.length > article.length && s.startsWith(article, ignoreCase = true)) {
            val rest = s.substring(article.length).dropWhile { !it.isLetterOrDigit() }
            if (rest.isNotEmpty()) { s = rest; break }
        }
    }
    return Normalizer.normalize(s, Normalizer.Form.NFD)
        .filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
        .lowercase()
}

private val ARTICLES = listOf("the ", "an ", "a ")

/** Section mark for a name: "A"–"Z", "#" for digits, "…" for scripts outside A–Z (Hangul, kana, Cyrillic…). */
fun sectionOf(name: String): String {
    val c = sortKey(name).firstOrNull() ?: return "#"
    return when {
        c in 'a'..'z' -> c.uppercaseChar().toString()
        c.isDigit() -> "#"
        c.isLetter() -> "…"
        else -> "#"
    }
}

/** Order of section marks along the shelf: "#", A–Z, then "…". */
fun sectionRank(label: String): Int = when (label) {
    "#" -> 0
    "…" -> 2
    else -> 1
}
