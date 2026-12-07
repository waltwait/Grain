package tw.luma.camera.camera

/**
 * A RAW+JPEG capture as CameraX reports it: onImageSaved once per file, as each is written and in either order, tagged
 * with its format (ImageCapture.OutputFileResults.imageFormat). The capture is done when the file of [wanted] is written;
 * the other is a spare.
 */
internal class PairedCapture(private val wanted: Int) {
    private var done = false

    /** True exactly once: when the file just written is the one asked for. */
    @Synchronized fun saved(format: Int): Boolean {
        if (done || format != wanted) return false
        done = true
        return true
    }

    /** True when a failure ends a capture still waiting for its file. */
    @Synchronized fun failed(): Boolean {
        if (done) return false
        done = true
        return true
    }
}
