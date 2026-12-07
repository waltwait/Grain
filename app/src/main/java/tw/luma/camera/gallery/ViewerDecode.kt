package tw.luma.camera.gallery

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
}
