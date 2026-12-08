package tw.luma.camera.editor

import tw.luma.camera.gl.FilterSettings
import tw.luma.camera.raw.RawOptions

/** The 調整 tab's values in the editor's saved state, so they come back after the system ends the app. */
internal object AdjustDraft {
    fun write(a: Adjustment, put: (String, Any?) -> Unit) {
        put(EXPOSURE, a.filter.brightnessEv)
        put(WARMTH, a.filter.warmth)
        put(TINT, a.filter.tint)
        put(HIGHLIGHTS, a.filter.highlights)
        put(SHADOWS, a.filter.shadows)
        put(RAW_KELVIN, a.raw.kelvin)
        put(RAW_TINT, a.raw.tint)
        put(RAW_DENOISE, a.raw.denoise)
    }

    /** The film itself is not part of the draft: [Adjustment.filter] has no LUT, and [strength] as given. */
    fun read(get: (String) -> Any?, strength: Float): Adjustment {
        fun float(key: String) = (get(key) as? Float)?.takeIf { it.isFinite() } ?: 0f
        return Adjustment(
            FilterSettings(strength = strength, brightnessEv = float(EXPOSURE), warmth = float(WARMTH), tint = float(TINT),
                highlights = float(HIGHLIGHTS), shadows = float(SHADOWS)),
            RawOptions(kelvin = get(RAW_KELVIN) as? Int, tint = get(RAW_TINT) as? Int ?: 0, denoise = get(RAW_DENOISE) as? Int))
    }

    private const val EXPOSURE = "exposure"
    private const val WARMTH = "warmth"
    private const val TINT = "tint"
    private const val HIGHLIGHTS = "highlights"
    private const val SHADOWS = "shadows"
    private const val RAW_KELVIN = "raw-kelvin"
    private const val RAW_TINT = "raw-tint"
    private const val RAW_DENOISE = "raw-denoise"
}
