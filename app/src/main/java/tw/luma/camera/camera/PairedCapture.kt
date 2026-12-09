package tw.luma.camera.camera

/**
 * A RAW+JPEG capture as CameraX reports it: up to two terminal per-file events in either order, tagged on save
 * with their format (ImageCapture.OutputFileResults.imageFormat). A per-file error on the spare file (e.g. the
 * thrown-away JPEG while shooting RAW) must wait for the wanted file before deciding whether the capture failed.
 */
internal class PairedCapture<E>(private val wanted: Int) {
    sealed interface Action<out E> {
        data object Succeeded : Action<Nothing>
        data object DeleteSpare : Action<Nothing>
        /** The capture already failed, so a wanted file arriving late is not wanted any more. */
        data object DiscardWanted : Action<Nothing>
        /** A repeat of the report that ended the capture successfully: the file was handed on and must stay. */
        data object Ignore : Action<Nothing>
        data object WaitForSecond : Action<Nothing>
        data class Failed<E>(val error: E) : Action<E>
    }

    private var done = false
    private var succeeded = false
    private var spareSaved = false
    private var pendingError: E? = null

    /** Handles a saved file of [format]; guarantees at most one terminal [Action]. */
    @Synchronized fun saved(format: Int): Action<E> {
        if (format == wanted) {
            if (done) return if (succeeded) Action.Ignore else Action.DiscardWanted
            done = true
            succeeded = true
            pendingError = null
            return Action.Succeeded
        }
        if (done) return Action.DeleteSpare
        spareSaved = true
        val err = pendingError ?: return Action.DeleteSpare
        done = true
        pendingError = null
        return Action.Failed(err)
    }

    /**
     * Handles an error. [perFile] indicates one branch failed in processing/disk write and the other format may still
     * arrive; when false (capture/camera-level failure), the capture fails immediately.
     */
    @Synchronized fun failed(error: E, perFile: Boolean): Action<E> {
        if (done) return Action.DeleteSpare
        if (!perFile || spareSaved || pendingError != null) {
            val err = pendingError ?: error
            done = true
            pendingError = null
            return Action.Failed(err)
        }
        pendingError = error
        return Action.WaitForSecond
    }

    /** Ends a capture still waiting on its second file after a single per-file error. */
    @Synchronized fun timeout(): Action<E>? {
        if (done) return null
        val err = pendingError ?: return null
        done = true
        pendingError = null
        return Action.Failed(err)
    }
}
