package tw.luma.camera.storage

import tw.luma.camera.gallery.FilmIndex
import tw.luma.camera.gl.FilterSettings

/** The EXIF user comment that records how a photo was made; "LUT=" always comes first, which the gallery's film index reads. */
object PhotoComment {
    fun jpeg(filter: FilterSettings): String =
        "LUT=${title(filter)}; strength=${filter.strength}; input=${filter.encoding.name}; imageEV=${filter.brightnessEv}"

    /** Phase 1 develops with defaults: exposure, highlights and shadows are recorded at 0 until the editor can change them. */
    fun raw(filter: FilterSettings, kelvin: Int, tint: Int, denoise: Int): String =
        "LUT=${title(filter)}; strength=${filter.strength}; input=RAW; encoding=${filter.encoding.name}; imageEV=${filter.brightnessEv}; " +
            "wb=${kelvin}K; tint=$tint; exposure=0.0; highlights=0; shadows=0; denoise=$denoise"

    private fun title(filter: FilterSettings) = FilmIndex.encodeTitle(filter.lut?.title ?: "Original")
}
