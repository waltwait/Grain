package tw.luma.camera.gallery

import tw.luma.camera.storage.PhotoNames

internal data class EditRow(val id: Long, val name: String, val addedSeconds: Long = 0)

internal data class EditPair(val edited: EditRow, val original: EditRow?)

/** Pairs edited photos with their original copies by file name alone; no index is kept anywhere. */
internal object EditPairing {
    /** Keeps the input order, lists only edited photos, and ignores originals whose edit is gone. */
    fun pair(rows: List<EditRow>): List<EditPair> {
        val originals = rows.filter { PhotoNames.isOriginal(it.name) }.associateBy { it.name.substringBeforeLast('.') }
        return rows.filterNot { PhotoNames.isOriginal(it.name) }
            .map { edited -> EditPair(edited, PhotoNames.originalBase(edited.name)?.let(originals::get)) }
    }

    /**
     * Camera photos: a DNG original is not listed on its own but rides on its photo, or every RAW photo would show twice.
     * JPEG originals stay listed beside their photos as before, and a DNG original whose photo is gone stays visible.
     */
    fun attachRawOriginals(rows: List<EditRow>): List<EditPair> {
        fun rawOriginal(row: EditRow) = PhotoNames.isOriginal(row.name) && row.name.endsWith(".dng", ignoreCase = true)
        val raws = rows.filter(::rawOriginal).associateBy { it.name }
        fun originalOf(row: EditRow) = if (rawOriginal(row)) null else PhotoNames.rawOriginalName(row.name)?.let(raws::get)
        val attached = rows.mapNotNull(::originalOf).toSet()
        return rows.filterNot { it in attached }.map { EditPair(it, originalOf(it)) }
    }
}
