package tw.luma.camera.raw

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import tw.luma.camera.camera.FrameAspect
import tw.luma.camera.lut.CubeLut
import tw.luma.camera.storage.ImageFormat
import tw.luma.camera.storage.PhotoNames
import tw.luma.camera.storage.PhotoStorage
import tw.luma.camera.storage.SaveTarget
import java.io.File

internal const val LUT_WAIT_TIMEOUT_MS = 10_000L

/**
 * Shots without a film do not wait on the LUT library; filmed shots wait up to [timeoutMs] so a slow or failing
 * library load never hangs the queue indefinitely or burns attempts.
 */
internal suspend fun awaitLuts(
    lutId: String?,
    luts: StateFlow<((String) -> CubeLut?)?>,
    timeoutMs: Long = LUT_WAIT_TIMEOUT_MS,
): Boolean = lutId == null || withTimeoutOrNull(timeoutMs) { luts.filterNotNull().first() } != null

/** The one RAW queue of the process: photos keep developing when the camera screen goes away. */
object RawQueueHost {
    private val luts = MutableStateFlow<((String) -> CubeLut?)?>(null)
    @Volatile private var instance: RawQueue<Uri>? = null

    fun queue(context: Context): RawQueue<Uri> = instance ?: synchronized(this) {
        instance ?: run {
            val app = context.applicationContext
            RawQueue<Uri>(
                dir = File(app.filesDir, "raw-queue"),
                scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
                develop = { job, dng ->
                    val resolve: (String) -> CubeLut? = if (job.lutId == null) { _ -> null }
                    else requireNotNull(luts.value) { "濾鏡庫尚未載入" }
                    val originalName = PhotoNames.original(SaveTarget.CAMERA, job.time, ImageFormat.extension(ImageFormat.DNG))
                    val saveOriginal = PhotoStorage.findPublished(app, SaveTarget.CAMERA, originalName) == null
                    PhotoStorage.processAndSave(app, dng, job.filter(resolve), SaveTarget.CAMERA, saveOriginal = saveOriginal, time = job.time,
                        aspect = FrameAspect.parse(job.aspect, FrameAspect.PHOTO_DEFAULT), raw = RawOptions(job.kelvin, job.wbTint))
                },
                orphan = { dng, time -> PhotoStorage.publishOrphanDng(app, dng, time) },
                adopted = { time, dng ->
                    PhotoStorage.findPublished(app, SaveTarget.CAMERA, PhotoNames.edited(SaveTarget.CAMERA, time))?.also {
                        PhotoStorage.publishOriginal(app, dng, SaveTarget.CAMERA, time, ImageFormat.DNG)
                    }
                },
                ready = { job -> awaitLuts(job.lutId, luts) },
            ).also {
                // Once per process and before any capture: a resume during a capture would drop its unfinished DNG.
                it.resume()
                instance = it
            }
        }
    }

    /** How a job's film id becomes its LUT; development waits for the first call. */
    fun provideLuts(resolve: (String) -> CubeLut?) { luts.value = resolve }
}
