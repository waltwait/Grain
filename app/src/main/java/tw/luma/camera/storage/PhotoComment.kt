package tw.luma.camera.storage

import tw.luma.camera.gallery.FilmIndex
import tw.luma.camera.gl.FilterSettings
import kotlin.math.roundToInt

/** The EXIF user comment that records how a photo was made; "LUT=" always comes first, which the gallery's film index reads. */
object PhotoComment {
    fun jpeg(filter: FilterSettings): String =
        "LUT=${title(filter)}; strength=${filter.strength}; input=${filter.encoding.name}; imageEV=${filter.brightnessEv}"

    /**
     * imageEV is the brightness the photo was developed with, as in [jpeg]. Exposure is the editor's 曝光 only: an [edited]
     * photo's image EV comes from it, a camera shot's from the camera, which leaves it 0. Highlights and shadows are the
     * editor's tone.
     */
    fun raw(filter: FilterSettings, kelvin: Int, tint: Int, denoise: Int, edited: Boolean): String =
        "LUT=${title(filter)}; strength=${filter.strength}; input=RAW; encoding=${filter.encoding.name}; imageEV=${filter.brightnessEv}; " +
            "wb=${kelvin}K; tint=$tint; exposure=${if (edited) filter.brightnessEv else 0f}; highlights=${filter.highlights.roundToInt()}; " +
            "shadows=${filter.shadows.roundToInt()}; denoise=$denoise"

    private fun title(filter: FilterSettings) = FilmIndex.encodeTitle(filter.lut?.title ?: "Original")
}
