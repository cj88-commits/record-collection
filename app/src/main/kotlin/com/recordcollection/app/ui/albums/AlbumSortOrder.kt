package com.recordcollection.app.ui.albums

/** The only way the crate is ordered: by artist, by title, or by year. */
enum class AlbumSortOrder(val label: String) {
    ARTIST("Artist"),
    TITLE("Title"),
    BY_YEAR("Year"),
}
