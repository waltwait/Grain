package tw.luma.camera.camera

/** What the 存原圖 tile keeps next to each photo: nothing, the camera's JPEG, or the sensor's RAW (DNG), which the photo is then developed from. */
enum class OriginalMode(val label: String) {
    OFF("關"), JPG("JPG"), RAW("RAW");

    fun next(): OriginalMode = entries[(ordinal + 1) % entries.size]

    companion object {
        /** Older versions stored only the boolean "saveOriginal"; true meant the JPEG original. */
        fun restore(stored: String?, legacySaveOriginal: Boolean?): OriginalMode =
            entries.firstOrNull { it.name == stored } ?: if (legacySaveOriginal == true) JPG else OFF
    }
}

/** The next photo keeps a RAW only when RAW is chosen, the bound camera writes it, it is a photo and only one camera takes it. */
fun rawShot(mode: OriginalMode, rawSupported: Boolean, together: Boolean, photo: Boolean): Boolean =
    mode == OriginalMode.RAW && rawSupported && !together && photo

/**
 * Camera2 never crops a RAW frame for zoom: it is the whole frame of the lens in use, and the camera zooms that lens
 * digitally until the next one takes over (on the S24 the ultra-wide below 1×, the main lens up to 3×, the telephoto
 * from 3×). The rest of the zoom is written into the DNG's DefaultCrop ([tw.luma.camera.raw.DngCrop]).
 */
object RawZoomRule {
    private const val TOLERANCE = .02f
    private val MAIN_SPREAD = kotlin.math.ln(1.15f)

    /**
     * How far into the RAW frame a photo at [zoom] reaches, as a zoom of its own: [zoom] over the zoom of the lens in
     * use. That is [active], the lens the camera reported, when known; otherwise the longest of [lenses] (each lens's
     * zoom against the main one) not beyond [zoom]. A camera with one lens zooms its own frame; a [multiLens] camera
     * whose lenses are unknown cannot place the frame, so the RAW stays whole (1).
     */
    fun crop(zoom: Float, lenses: Collection<Float>, multiLens: Boolean = false, active: Float? = null): Float {
        val lens = active ?: lenses.filter { it <= zoom + TOLERANCE }.maxOrNull() ?: lenses.minOrNull()
            ?: return if (multiLens) 1f else maxOf(1f, zoom)
        return maxOf(1f, zoom / lens)
    }

    /**
     * Lens zooms worked out from focal lengths and sensor sizes, rescaled so the one nearest 1× (the main lens) is
     * exactly 1×; empty when none comes within 15 % of 1×, as those numbers then describe some other frame.
     */
    fun <K> normalize(stops: Map<K, Float>): Map<K, Float> {
        val main = stops.values.filter { it > 0f }.minByOrNull { kotlin.math.abs(kotlin.math.ln(it)) } ?: return emptyMap()
        if (kotlin.math.abs(kotlin.math.ln(main)) > MAIN_SPREAD) return emptyMap()
        return stops.filterValues { it > 0f }.mapValues { it.value / main }
    }
}
