package tw.luma.camera.camera

/**
 * A RAW photo is filmed from the JPEG the camera takes with its DNG, so its capture is reported only once the DNG is
 * saved and the JPEG has either arrived or been given up on. Every call that returns true is the one moment to report;
 * it happens once. Files may arrive in either order; the JPEG may also fail or never come.
 */
internal class RawJpegWait {
    private var dng = false
    private var jpeg: Boolean? = null
    private var reported = false

    @Synchronized fun dngSaved(): Boolean { dng = true; return due() }
    @Synchronized fun jpegSaved(): Boolean { if (jpeg == null) jpeg = true; return due() }
    /** The JPEG failed, or did not come in time: the photo is developed from the DNG instead. */
    @Synchronized fun jpegLost(): Boolean { if (jpeg == null) jpeg = false; return due() }
    /** Whether the JPEG file is to be kept; a JPEG arriving after it was given up on is not. */
    @Synchronized fun keepsJpeg(): Boolean = jpeg == true

    private fun due(): Boolean {
        if (reported || !dng || jpeg == null) return false
        reported = true
        return true
    }
}
