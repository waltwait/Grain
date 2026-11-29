package tw.luma.camera.editor

import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.ExportException

/**
 * A smaller output for a clip the phone's H.264 encoder refuses at its own size and frame rate, such as 8K, 4K at 60 fps
 * or slow motion. [shortSide] null keeps the clip's size; [frameRate] caps how many frames a second are kept.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
internal data class VideoFit(val shortSide: Int?, val frameRate: Float) {
    companion object {
        private const val FRAME_RATE = 30f

        /**
         * What to try after the clip's own format is refused: 4K, then 1080p, both at 30 fps, never scaling a clip up.
         * [shortSide] is the clip's shorter side in pixels, or 0 when it could not be read.
         */
        fun fallbacks(shortSide: Int): List<VideoFit> = listOf(2160, 1080).map { side ->
            VideoFit(side.takeIf { shortSide <= 0 && side < 2160 || shortSide > side }, FRAME_RATE)
        }.distinct()

        /** Refusals a smaller output can get past; any other failure ends the conversion. */
        fun retries(errorCode: Int) = errorCode == ExportException.ERROR_CODE_ENCODER_INIT_FAILED ||
            errorCode == ExportException.ERROR_CODE_ENCODING_FORMAT_UNSUPPORTED
    }
}
