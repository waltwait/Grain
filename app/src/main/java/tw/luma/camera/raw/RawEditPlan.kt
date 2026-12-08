package tw.luma.camera.raw

/** How much of a RAW photo the editor must develop again: white balance is applied before noise reduction. */
internal enum class RawRedo { NOTHING, DENOISE, DEMOSAIC }

internal object RawEditPlan {
    /** [previous] is what the kept images were developed with (null: nothing yet); [defaultDenoise] is the ISO default. */
    fun redo(previous: RawOptions?, next: RawOptions, defaultDenoise: Int): RawRedo = when {
        previous == null || previous.kelvin != next.kelvin || previous.tint != next.tint -> RawRedo.DEMOSAIC
        (previous.denoise ?: defaultDenoise) != (next.denoise ?: defaultDenoise) -> RawRedo.DENOISE
        else -> RawRedo.NOTHING
    }
}
