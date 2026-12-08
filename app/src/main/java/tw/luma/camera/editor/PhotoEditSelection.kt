package tw.luma.camera.editor

import tw.luma.camera.gl.FilterSettings
import tw.luma.camera.raw.RawOptions

/** Editor selections never write camera preferences. Only the currently rendered revision can be saved. */
data class PhotoEditSelection(
    val selectedId: String? = null,
    /** Every checked filter, in the order they were checked; [selectedId] is the one shown in the preview. */
    val chosen: List<String> = emptyList(),
    val filter: FilterSettings = FilterSettings(),
    val comparing: Boolean = false,
    val revision: Long = 0,
    val renderedRevision: Long = -1,
    val savedFilter: FilterSettings? = null,
    /** A RAW photo's white balance, tint and noise reduction; a JPEG photo keeps the default. */
    val raw: RawOptions = RawOptions(),
    /** What was last saved; until then [savedFilter] being null is what marks the photo unsaved. */
    val savedRaw: RawOptions = RawOptions(),
) {
    val previewSettings get() = if (comparing) FilterSettings() else filter
    val canSave get() = !comparing && renderedRevision == revision && (filter != savedFilter || raw != savedRaw)
    /** The photo was saved with exactly these choices. */
    val saved get() = savedFilter != null && savedFilter == filter && savedRaw == raw
    val adjustment get() = Adjustment(filter, raw)

    fun adjusted(next: FilterSettings, id: String? = selectedId, checked: List<String> = chosen): PhotoEditSelection =
        if (next == filter && id == selectedId && checked == chosen && !comparing) this
        else copy(selectedId = id, filter = next, chosen = checked, comparing = false, revision = revision + 1)

    /** The 調整 tab's change; the same values, outside a comparison, keep this selection. */
    fun edited(next: Adjustment): PhotoEditSelection =
        if (next.filter == filter && next.raw == raw && !comparing) this
        else copy(filter = next.filter, raw = next.raw, comparing = false, revision = revision + 1)

    /** A RAW photo's newly developed light needs its own frame before it can be saved. */
    fun relit(): PhotoEditSelection = copy(revision = revision + 1)

    /** Several photos are developed with their own defaults; one photo, even filmed twice, with its adjustments. */
    fun rawFor(sourceCount: Int): RawOptions = if (sourceCount == 1) raw else RawOptions()

    fun compare(original: Boolean): PhotoEditSelection =
        if (original == comparing) this else copy(comparing = original, revision = revision + 1)

    fun presented(frameRevision: Long): PhotoEditSelection =
        if (frameRevision != revision || renderedRevision == revision) this else copy(renderedRevision = revision)
}
