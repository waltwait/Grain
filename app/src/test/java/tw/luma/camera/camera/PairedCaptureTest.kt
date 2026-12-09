package tw.luma.camera.camera

import android.graphics.ImageFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import tw.luma.camera.camera.PairedCapture.Action

class PairedCaptureTest {
    // CameraX calls onImageSaved once per file of a RAW+JPEG capture, in whichever order they are written.

    @Test fun aRawPhotoIsDoneWhenItsDngIsWrittenNotItsJpeg() {
        val capture = PairedCapture<String>(ImageFormat.RAW_SENSOR)
        assertEquals("The JPEG is written first; the DNG is not there yet", Action.DeleteSpare, capture.saved(ImageFormat.JPEG))
        assertEquals(Action.Succeeded, capture.saved(ImageFormat.RAW_SENSOR))
        assertEquals("Reported once; a repeat must never touch the file that was handed on", Action.Ignore, capture.saved(ImageFormat.RAW_SENSOR))
        assertEquals("A later failure of the spare changes nothing", Action.DeleteSpare, capture.failed("jpeg err", perFile = true))
    }

    @Test fun aRepeatedReportAfterSuccessLeavesTheCapturedFileAlone() {
        val capture = PairedCapture<String>(ImageFormat.RAW_SENSOR)
        assertEquals(Action.Succeeded, capture.saved(ImageFormat.RAW_SENSOR))
        assertEquals(Action.Ignore, capture.saved(ImageFormat.RAW_SENSOR))
        assertEquals(Action.Ignore, capture.saved(ImageFormat.RAW_SENSOR))
        assertEquals("The spare is still thrown away", Action.DeleteSpare, capture.saved(ImageFormat.JPEG))
    }

    @Test fun aZoomedPhotoIsDoneWhenItsJpegIsWritten() {
        val capture = PairedCapture<String>(ImageFormat.JPEG)
        assertEquals(Action.DeleteSpare, capture.saved(ImageFormat.RAW_SENSOR))
        assertEquals(Action.Succeeded, capture.saved(ImageFormat.JPEG))
    }

    @Test fun spareJpegFailingFirstWaitsAndSucceedsWhenWantedDngArrives() {
        val capture = PairedCapture<String>(ImageFormat.RAW_SENSOR)
        assertEquals(Action.WaitForSecond, capture.failed("jpeg encode failed", perFile = true))
        assertEquals(Action.Succeeded, capture.saved(ImageFormat.RAW_SENSOR))
        assertNull(capture.timeout())
    }

    @Test fun wantedDngFailingFirstWaitsAndFailsWhenSpareJpegArrives() {
        val capture = PairedCapture<String>(ImageFormat.RAW_SENSOR)
        assertEquals(Action.WaitForSecond, capture.failed("dng write failed", perFile = true))
        assertEquals(Action.Failed("dng write failed"), capture.saved(ImageFormat.JPEG))
    }

    @Test fun spareSavedThenPerFileFailureFailsImmediately() {
        val capture = PairedCapture<String>(ImageFormat.RAW_SENSOR)
        assertEquals(Action.DeleteSpare, capture.saved(ImageFormat.JPEG))
        assertEquals(Action.Failed("dng write failed"), capture.failed("dng write failed", perFile = true))
    }

    @Test fun twoPerFileFailuresFailOnSecondWithFirstError() {
        val capture = PairedCapture<String>(ImageFormat.RAW_SENSOR)
        assertEquals(Action.WaitForSecond, capture.failed("first", perFile = true))
        assertEquals(Action.Failed("first"), capture.failed("second", perFile = true))
    }

    @Test fun captureLevelFailureFailsImmediatelyAndDiscardsLateWantedFile() {
        val capture = PairedCapture<String>(ImageFormat.RAW_SENSOR)
        assertEquals(Action.Failed("capture aborted"), capture.failed("capture aborted", perFile = false))
        assertEquals(Action.DeleteSpare, capture.failed("second", perFile = false))
        assertEquals(Action.DiscardWanted, capture.saved(ImageFormat.RAW_SENSOR))
    }

    @Test fun singlePerFileFailureTimesOutAndDiscardsLateWantedFile() {
        val capture = PairedCapture<String>(ImageFormat.RAW_SENSOR)
        assertEquals(Action.WaitForSecond, capture.failed("unknown failure", perFile = true))
        assertEquals(Action.Failed("unknown failure"), capture.timeout())
        assertEquals(Action.DiscardWanted, capture.saved(ImageFormat.RAW_SENSOR))
        assertNull(capture.timeout())
    }

    @Test fun zoomedPhotoSucceedsWhenSpareDngFailsFirst() {
        val capture = PairedCapture<String>(ImageFormat.JPEG)
        assertEquals(Action.WaitForSecond, capture.failed("dng failed", perFile = true))
        assertEquals(Action.Succeeded, capture.saved(ImageFormat.JPEG))
    }
}
