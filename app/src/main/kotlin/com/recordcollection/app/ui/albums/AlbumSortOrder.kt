package com.recordcollection.app.ui.albums

enum class AlbumSortOrder(val label: String) {
    ARTIST("Artist"),
    TITLE("Title A–Z"),
    BY_YEAR("By Year"),
    RECENTLY_PLAYED("Recently Played"),
    STARRED("Starred"),
}

/** Which records the crate holds: everything, only full-length records, or only singles and EPs. */
enum class ReleaseKind(val label: String) {
    ALL("All releases"),
    FULL("Full records"),
    SHORT("Singles and EPs");

    fun next(): ReleaseKind = entries[(ordinal + 1) % entries.size]
}
