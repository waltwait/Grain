package tw.luma.camera.raw

import android.graphics.Bitmap
import android.opengl.GLES30
import tw.luma.camera.camera.FrameAspect
import tw.luma.camera.camera.PhotoCrop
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

class RawDeveloped(val bitmap: Bitmap, val kelvin: Int, val denoise: Int)

/** Develops a Grain DNG file. Each call makes its own GL context and blocks the calling (IO) thread. */
object RawDevelop {
    /** Full resolution, upright, cropped to [aspect] from the middle, filmed with [filter]. */
    fun render(dng: File, filter: FilterSettings, aspect: FrameAspect?, options: RawOptions): RawDeveloped {
        var raw = grainTrace("Grain.raw.read") { DngReader.read(dng) }
        val transform = RawColor.transform(raw.color, RawColor.neutral(raw.color, options.kelvin, options.tint))
        val denoise = options.denoise ?: RawDenoise.defaultStrength(raw.iso)
        val bitmap = EglCore().use {
            RawDeveloper().use { developer ->
                val output = developer.develop(raw, transform, denoise)
                raw = raw.withoutPixels()
                try {
                    val crop = aspect?.centerCrop(output.width, output.height) ?: PhotoCrop(0, 0, output.width, output.height)
                    LutRenderer(false).use { grainTrace("Grain.raw.film") { it.renderTiles(output.texture, output.width, output.height, crop, filter, linear = true) } }
                } finally { GLES30.glDeleteTextures(1, intArrayOf(output.texture), 0) }
            }
        }
        return RawDeveloped(bitmap, transform.kelvin, denoise)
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
                    val crop = aspect?.centerCrop(output.width, output.height) ?: PhotoCrop(0, 0, output.width, output.height)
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
                    val crop = aspect?.centerCrop(output.width, output.height) ?: PhotoCrop(0, 0, output.width, output.height)
                    LutRenderer(false).use {
                        it.renderTiles(output.texture, output.width, output.height, crop, FilterSettings(), linear = true)
                    }
                } finally { GLES30.glDeleteTextures(1, intArrayOf(output.texture), 0) }
            }
        }
    }
}
