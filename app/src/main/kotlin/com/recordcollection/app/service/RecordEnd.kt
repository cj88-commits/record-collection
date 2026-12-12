package com.recordcollection.app.service

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Set to the album's id when its last track finishes (the needle lifts); cleared the next time
 * anything starts playing. The album screen uses it to show a quiet "End of record" line.
 */
object RecordEnd {
    val finishedAlbumId = MutableStateFlow<String?>(null)
}
