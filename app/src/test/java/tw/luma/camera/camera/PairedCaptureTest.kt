package tw.luma.camera.camera

import android.graphics.ImageFormat
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PairedCaptureTest {
    // CameraX calls onImageSaved once per file of a RAW+JPEG capture, in whichever order they are written.

    @Test fun aRawPhotoIsDoneWhenItsDngIsWrittenNotItsJpeg() {
        val capture = PairedCapture(ImageFormat.RAW_SENSOR)
        assertFalse("The JPEG is written first; the DNG is not there yet", capture.saved(ImageFormat.JPEG))
        assertTrue(capture.saved(ImageFormat.RAW_SENSOR))
        assertFalse("Reported once", capture.saved(ImageFormat.RAW_SENSOR))
        assertFalse("A later failure of the spare changes nothing", capture.failed())
    }

    @Test fun aZoomedPhotoIsDoneWhenItsJpegIsWritten() {
        val capture = PairedCapture(ImageFormat.JPEG)
        assertFalse(capture.saved(ImageFormat.RAW_SENSOR))
        assertTrue(capture.saved(ImageFormat.JPEG))
    }

    @Test fun aFailureBeforeTheFileEndsTheCaptureOnce() {
        val capture = PairedCapture(ImageFormat.RAW_SENSOR)
        assertTrue(capture.failed())
        assertFalse(capture.failed())
        assertFalse(capture.saved(ImageFormat.RAW_SENSOR))
    }
}
