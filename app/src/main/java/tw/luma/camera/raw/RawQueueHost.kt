package tw.luma.camera.raw

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import tw.luma.camera.camera.FrameAspect
import tw.luma.camera.lut.CubeLut
import tw.luma.camera.storage.PhotoStorage
import tw.luma.camera.storage.SaveTarget
import java.io.File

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
                    // A photo's film is only known once the LUT library has loaded.
                    val resolve = luts.filterNotNull().first()
                    PhotoStorage.processAndSave(app, dng, job.filter(resolve), SaveTarget.CAMERA, saveOriginal = true, time = job.time,
                        aspect = FrameAspect.parse(job.aspect, FrameAspect.PHOTO_DEFAULT), raw = RawOptions(job.kelvin, job.wbTint))
                },
                orphan = { dng, time -> PhotoStorage.publishOrphanDng(app, dng, time) },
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
