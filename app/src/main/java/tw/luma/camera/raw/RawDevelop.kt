package tw.luma.camera.raw

import android.graphics.Bitmap
import android.opengl.GLES30
import tw.luma.camera.camera.FrameAspect
import tw.luma.camera.gl.EglCore
import tw.luma.camera.gl.FilterSettings
import tw.luma.camera.gl.LutRenderer
import tw.luma.camera.performance.grainTrace
import java.io.File
import java.nio.FloatBuffer

/** RAW development choices; null means the shot's own value (AsShotNeutral, ISO-based noise reduction). */
data class RawOptions(val kelvin: Int? = null, val tint: Int = 0, val denoise: Int? = null)

/** Upright linear light with sRGB primaries, RGBA float, row 0 first. */
class LinearPixels(val width: Int, val height: Int, val rgba: FloatBuffer)

/**
 * An editor preview: [base] is [linear] shown without film, for the first frame and the original comparison; [kelvin]
 * and [denoise] are the shot's own white balance and noise reduction.
 */
class RawPreview(val base: Bitmap, val linear: LinearPixels, val kelvin: Int, val tint: Int, val denoise: Int)

class RawDeveloped(val bitmap: Bitmap, val kelvin: Int, val denoise: Int, val preview: Bitmap? = null)

/** Develops a Grain DNG file. Each call makes its own GL context and blocks the calling (IO) thread. */
object RawDevelop {
    /** Full resolution, upright, cropped to the DNG's own frame and then [aspect] from the middle, filmed with [filter]. */
    fun render(dng: File, filter: FilterSettings, aspect: FrameAspect?, options: RawOptions, includePreview: Boolean = false): RawDeveloped {
        var raw = grainTrace("Grain.raw.read") { DngReader.read(dng) }
        val transform = RawColor.transform(raw.color, RawColor.neutral(raw.color, options.kelvin, options.tint))
        val denoise = options.denoise ?: RawDenoise.defaultStrength(raw.iso)
        val (bitmap, preview) = EglCore().use {
            RawDeveloper().use { developer ->
                val output = developer.develop(raw, transform, denoise)
                raw = raw.withoutPixels()
                try {
                    val crop = RawGeometry.frameCrop(raw.crop, raw.orientation, aspect, output.width, output.height)
                    LutRenderer(false).use { renderer ->
                        val filmed = grainTrace("Grain.raw.film") { renderer.renderTiles(output.texture, output.width, output.height, crop, filter, linear = true) }
                        val thumb = if (!includePreview) null else {
                            val previewCrop = RawGeometry.frameCrop(raw.crop, raw.orientation, null, output.width, output.height)
                            val (pw, ph) = DngPreview.previewSize(previewCrop.width, previewCrop.height)
                            try {
                                renderer.renderScaled(output.texture, output.width, output.height, previewCrop, pw, ph, FilterSettings(), linear = true)
                            } catch (e: Throwable) { filmed.recycle(); throw e }
                        }
                        filmed to thumb
                    }
                } finally { GLES30.glDeleteTextures(1, intArrayOf(output.texture), 0) }
            }
        }
        return RawDeveloped(bitmap, transform.kelvin, denoise, preview)
    }

    /**
     * Half-size development (2×2 binned) no larger than [maxPixels], with the shot's own white balance and noise
     * reduction, cropped to [aspect] from the middle.
     */
    fun preview(dng: File, maxPixels: Int, aspect: FrameAspect? = null): RawPreview {
        var raw = grainTrace("Grain.raw.read") { DngReader.read(dng) }
        val neutral = RawColor.neutral(raw.color, null, 0)
        val transform = RawColor.transform(raw.color, neutral)
        val tint = RawColor.tintOf(raw.color, neutral)
        val denoise = RawDenoise.defaultStrength(raw.iso)
        return EglCore().use {
            RawDeveloper().use { developer ->
                val output = developer.develop(raw, transform, denoise, binned = true, maxPixels = maxPixels)
                raw = raw.withoutPixels()
                try {
                    val crop = RawGeometry.frameCrop(raw.crop, raw.orientation, aspect, output.width, output.height)
                    val linear = LinearPixels(crop.width, crop.height, developer.readLinear(output, crop))
                    val base = LutRenderer(false).use {
                        it.renderTiles(output.texture, output.width, output.height, crop, FilterSettings(), linear = true)
                    }
                    RawPreview(base, linear, transform.kelvin, tint, denoise)
                } finally { GLES30.glDeleteTextures(1, intArrayOf(output.texture), 0) }
            }
        }
    }

    /**
     * Half-size upright bitmap (2×2 binned) no larger than [maxPixels], with the shot's own white balance and noise
     * reduction, without reading a float linear copy back to CPU memory.
     */
    fun bitmap(dng: File, maxPixels: Int, aspect: FrameAspect? = null): Bitmap {
        var raw = grainTrace("Grain.raw.read") { DngReader.read(dng) }
        val neutral = RawColor.neutral(raw.color, null, 0)
        val transform = RawColor.transform(raw.color, neutral)
        val denoise = RawDenoise.defaultStrength(raw.iso)
        return EglCore().use {
            RawDeveloper().use { developer ->
                val output = developer.develop(raw, transform, denoise, binned = true, maxPixels = maxPixels)
                raw = raw.withoutPixels()
                try {
                    val crop = RawGeometry.frameCrop(raw.crop, raw.orientation, aspect, output.width, output.height)
                    LutRenderer(false).use {
                        it.renderTiles(output.texture, output.width, output.height, crop, FilterSettings(), linear = true)
                    }
                } finally { GLES30.glDeleteTextures(1, intArrayOf(output.texture), 0) }
            }
        }
    }
}
