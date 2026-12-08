package tw.luma.camera.storage

import tw.luma.camera.gallery.FilmIndex
import tw.luma.camera.gl.FilterSettings
import kotlin.math.roundToInt

/** The EXIF user comment that records how a photo was made; "LUT=" always comes first, which the gallery's film index reads. */
object PhotoComment {
    fun jpeg(filter: FilterSettings): String =
        "LUT=${title(filter)}; strength=${filter.strength}; input=${filter.encoding.name}; imageEV=${filter.brightnessEv}"

    /** Exposure is the film's image EV, which the editor's 曝光 sets; highlights and shadows are the editor's tone. */
    fun raw(filter: FilterSettings, kelvin: Int, tint: Int, denoise: Int): String =
        "LUT=${title(filter)}; strength=${filter.strength}; input=RAW; encoding=${filter.encoding.name}; imageEV=${filter.brightnessEv}; " +
            "wb=${kelvin}K; tint=$tint; exposure=${filter.brightnessEv}; highlights=${filter.highlights.roundToInt()}; " +
            "shadows=${filter.shadows.roundToInt()}; denoise=$denoise"

    private fun title(filter: FilterSettings) = FilmIndex.encodeTitle(filter.lut?.title ?: "Original")
}
