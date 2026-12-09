package tw.luma.camera.gallery

import kotlinx.coroutines.CancellationException
import tw.luma.camera.raw.DngReader
import tw.luma.camera.storage.ImageFormat
import java.io.File

/** Which photos the viewer develops itself instead of handing them to the phone's decoder. */
internal object ViewerDecode {
    /**
     * A DNG Grain can read: the phone's decoder ignores the Orientation of a DNG without a JPEG preview (as DngCreator
     * writes them) and shows it sideways or upside down, while Grain turns it upright as the editor does.
     */
    fun developsItself(mime: String?, file: File): Boolean = mime == ImageFormat.DNG && DngReader.supports(file)

    /** Runs Grain's own DNG development; returns null on failure or OOM so the caller falls back to the phone's decoder. */
    inline fun <T> developOrNull(onOutOfMemory: () -> Unit = {}, develop: () -> T?): T? = try {
        develop()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: OutOfMemoryError) {
        onOutOfMemory()
        null
    } catch (_: Exception) {
        null
    }
}
