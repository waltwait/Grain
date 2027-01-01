package tw.luma.camera.gallery

import tw.luma.camera.storage.PhotoNames

data class MediaRow(val id: Long, val addedSeconds: Long, val video: Boolean, val name: String = "")

/** Which saved photo or video the camera's corner button shows: the newest, ties broken by the higher id. */
object LatestMedia {
    fun newest(rows: List<MediaRow>): MediaRow? = rows.maxWithOrNull(compareBy<MediaRow> { it.addedSeconds }.thenBy { it.id })

    /**
     * Picks the newest camera photo from rows ordered newest-first, skipping `_original` copies (RAW DNG or kept
     * JPEG originals) so the corner button shows the filmed shot. Falls back to the first row only if every image
     * in the folder is an original.
     */
    fun firstPhoto(rowsNewestFirst: Sequence<MediaRow>): MediaRow? {
        var fallback: MediaRow? = null
        for (row in rowsNewestFirst) {
            if (fallback == null) fallback = row
            if (!PhotoNames.isOriginal(row.name)) return row
        }
        return fallback
    }
}
