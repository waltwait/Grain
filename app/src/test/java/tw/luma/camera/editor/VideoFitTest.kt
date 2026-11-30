package tw.luma.camera.editor

import androidx.media3.transformer.ExportException
import org.junit.Assert.*
import org.junit.Test

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class VideoFitTest {
    @Test fun eightKFallsTo4KThen1080pAtThirty() {
        assertEquals(listOf(VideoFit(2160, 30f), VideoFit(1080, 30f)), VideoFit.fallbacks(4320))
    }
    @Test fun fourKKeepsItsSizeAtThirtyBeforeShrinkingTo1080p() {
        assertEquals(listOf(VideoFit(null, 30f), VideoFit(1080, 30f)), VideoFit.fallbacks(2160))
        assertEquals(listOf(VideoFit(null, 30f), VideoFit(1080, 30f)), VideoFit.fallbacks(1440))
    }
    @Test fun smallClipsOnlyDropFramesNeverScaleUp() {
        // Slow motion at 1080p or 720p: only the frame rate can come down.
        assertEquals(listOf(VideoFit(null, 30f)), VideoFit.fallbacks(1080))
        assertEquals(listOf(VideoFit(null, 30f)), VideoFit.fallbacks(720))
    }
    @Test fun anUnreadableSizeStillEndsAt1080p() {
        assertEquals(listOf(VideoFit(null, 30f), VideoFit(1080, 30f)), VideoFit.fallbacks(0))
    }
    @Test fun clipsBeyond4KSkipTheAttemptAtTheirOwnSize() {
        assertEquals(listOf(VideoFit(2160, 30f), VideoFit(1080, 30f)), VideoFit.attempts(4320))
        assertEquals(listOf(null, VideoFit(null, 30f), VideoFit(1080, 30f)), VideoFit.attempts(2160))
        assertEquals(listOf(null, VideoFit(null, 30f)), VideoFit.attempts(1080))
        assertEquals(listOf(null, VideoFit(null, 30f), VideoFit(1080, 30f)), VideoFit.attempts(0))
    }
    @Test fun onlyEncoderRefusalsAreRetried() {
        assertTrue(VideoFit.retries(ExportException.ERROR_CODE_ENCODER_INIT_FAILED))
        assertTrue(VideoFit.retries(ExportException.ERROR_CODE_ENCODING_FORMAT_UNSUPPORTED))
        assertFalse(VideoFit.retries(ExportException.ERROR_CODE_DECODER_INIT_FAILED))
        assertFalse(VideoFit.retries(ExportException.ERROR_CODE_IO_FILE_NOT_FOUND))
    }
}
