package tw.luma.camera.raw

import android.opengl.GLES30
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import tw.luma.camera.camera.FrameAspect
import tw.luma.camera.camera.PhotoCrop
import tw.luma.camera.gl.EglCore
import tw.luma.camera.gl.FilterSettings
import tw.luma.camera.gl.LutRenderer
import tw.luma.camera.performance.grainTrace

/**
 * A RAW photo kept on the GPU while the editor changes its white balance, tint and noise reduction: the half-size
 * (2×2 binned) development of [RawDevelop.preview], with its sensor values, demosaiced and denoised images kept so a
 * change redoes only the passes it affects ([RawEditPlan]). Every GL call runs on the session's own thread.
 */
internal class RawEditSession private constructor(
    private val thread: ExecutorCoroutineDispatcher,
    /** Without its sensor values once they are uploaded to [bayer]. */
    private var raw: DngRaw,
    private val maxPixels: Int,
    private val aspect: FrameAspect?,
) : AutoCloseable {
    private val defaultDenoise = RawDenoise.defaultStrength(raw.iso)
    private var egl: EglCore? = null
    private var developer: RawDeveloper? = null
    private var bayer = 0
    private var demosaiced: RawDeveloper.Stage? = null
    private var denoised: RawDeveloper.Stage? = null
    /** What [demosaiced] and [denoised] were made with; null when they are missing. */
    private var developed: RawOptions? = null
    @Volatile private var closed = false
    private var released = false

    /** The photo as shot: its own white balance and noise reduction, no adjustment. */
    lateinit var preview: RawPreview
        private set

    /** [options] at preview size, upright and cropped as [preview]. Throws once the session is closed. */
    suspend fun develop(options: RawOptions): LinearPixels {
        check(!closed) { "RAW 編輯已結束" }
        return withContext(thread) {
            check(!released) { "RAW 編輯已結束" }
            grainTrace("Grain.raw.edit") { light(options).let { (output, crop) -> read(output, crop) } }
        }
    }

    /** Frees the GPU after any development in flight, then stops the thread. */
    override fun close() {
        if (closed) return
        closed = true
        thread.executor.execute { release() }
        thread.close()
    }

    private fun start() {
        val developer = requireNotNull(developer)
        bayer = developer.upload(raw)
        raw = raw.withoutPixels()
        val (output, crop) = light(RawOptions())
        try {
            val linear = LinearPixels(crop.width, crop.height, developer.readLinear(output, crop))
            val base = LutRenderer(false).use {
                it.renderTiles(output.texture, output.width, output.height, crop, FilterSettings(), linear = true)
            }
            val neutral = RawColor.neutral(raw.color, null, 0)
            val kelvin = RawColor.transform(raw.color, neutral).kelvin
            preview = RawPreview(base, linear, kelvin, RawColor.tintOf(raw.color, neutral), defaultDenoise)
        } finally { developer.delete(output.texture) }
    }

    /** Redoes what [options] changed and colours the result; the caller deletes the output's texture. */
    private fun light(options: RawOptions): Pair<RawDeveloper.Output, PhotoCrop> {
        val developer = requireNotNull(developer)
        val t = RawColor.transform(raw.color, RawColor.neutral(raw.color, options.kelvin, options.tint))
        val strength = options.denoise ?: defaultDenoise
        val redo = RawEditPlan.redo(developed, options, defaultDenoise)
        if (redo != RawRedo.NOTHING) {
            // Until this succeeds the kept images no longer match any options.
            developed = null
            dropDenoised()
            if (redo == RawRedo.DEMOSAIC) {
                demosaiced?.let { developer.delete(it.texture) }
                demosaiced = null
                demosaiced = developer.demosaic(bayer, raw, t, binned = true)
            }
            denoised = developer.denoise(requireNotNull(demosaiced), raw, strength, binned = true, keepInput = true)
        }
        developed = options
        val output = developer.color(requireNotNull(denoised), raw, t, maxPixels)
        return output to (aspect?.centerCrop(output.width, output.height) ?: PhotoCrop(0, 0, output.width, output.height))
    }

    private fun read(output: RawDeveloper.Output, crop: PhotoCrop): LinearPixels {
        val developer = requireNotNull(developer)
        try { return LinearPixels(crop.width, crop.height, developer.readLinear(output, crop)) }
        finally { developer.delete(output.texture) }
    }

    /** The denoised image, unless it is the demosaiced one itself (no noise reduction). */
    private fun dropDenoised() {
        val image = denoised ?: return
        denoised = null
        if (image !== demosaiced) developer?.delete(image.texture)
    }

    private fun release() {
        if (released) return
        released = true
        runCatching {
            dropDenoised()
            demosaiced?.let { developer?.delete(it.texture) }
            demosaiced = null
            if (bayer != 0) developer?.delete(bayer)
            bayer = 0
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        }
        runCatching { developer?.close() }
        runCatching { egl?.close() }
        developer = null
        egl = null
    }

    companion object {
        /** Reads and develops [dng] as shot; throws when the file cannot be read or this GPU cannot develop it. */
        suspend fun open(dng: File, maxPixels: Int, aspect: FrameAspect?): RawEditSession {
            val raw = withContext(Dispatchers.IO) { grainTrace("Grain.raw.read") { DngReader.read(dng) } }
            val thread = Executors.newSingleThreadExecutor { Thread(it, "Grain-raw-edit") }.asCoroutineDispatcher()
            var session: RawEditSession? = null
            try {
                withContext(thread) {
                    val opened = RawEditSession(thread, raw, maxPixels, aspect)
                    try {
                        opened.egl = EglCore()
                        opened.developer = RawDeveloper()
                        opened.start()
                    } catch (e: Throwable) { opened.release(); throw e }
                    session = opened
                }
                return requireNotNull(session)
            } catch (e: Throwable) {
                // Also when the caller was cancelled after the session opened: nobody else will close it.
                session?.close() ?: thread.close()
                throw e
            }
        }
    }
}
