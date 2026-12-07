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

/** The next photo is developed from RAW only when RAW is chosen, the bound camera writes it, it is a photo and only one camera takes it. */
fun rawShot(mode: OriginalMode, rawSupported: Boolean, together: Boolean, photo: Boolean, zoom: Float): Boolean =
    mode == OriginalMode.RAW && rawSupported && !together && photo && RawZoomRule.allows(zoom)

/**
 * Camera2 never crops a RAW frame for zoom, and a zoomed logical camera may hand over to another lens, so a RAW photo
 * keeps its framing only at the main lens's own 1×. Other zooms take a JPEG; S24 checks may add lens stops later.
 */
object RawZoomRule {
    private const val TOLERANCE = .02f
    fun allows(zoom: Float): Boolean = kotlin.math.abs(zoom - 1f) <= TOLERANCE
}
