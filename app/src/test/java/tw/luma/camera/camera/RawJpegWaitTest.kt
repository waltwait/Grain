package tw.luma.camera.camera

import org.junit.Assert.*
import org.junit.Test

class RawJpegWaitTest {
    @Test fun reportsOnceBothFilesAreIn() {
        val wait = RawJpegWait()
        assertFalse(wait.dngSaved())
        assertTrue(wait.jpegSaved())
        assertTrue(wait.keepsJpeg())
        assertFalse("Only once", wait.jpegSaved())
    }
    @Test fun aJpegFirstWaitsForTheDng() {
        val wait = RawJpegWait()
        assertFalse(wait.jpegSaved())
        assertTrue(wait.dngSaved())
        assertTrue(wait.keepsJpeg())
    }
    @Test fun aLostJpegReportsWithoutIt() {
        val wait = RawJpegWait()
        assertFalse(wait.jpegLost())
        assertTrue(wait.dngSaved())
        assertFalse(wait.keepsJpeg())
    }
    @Test fun aJpegArrivingAfterTheWaitRanOutIsNotKept() {
        val wait = RawJpegWait()
        assertFalse(wait.dngSaved())
        assertTrue(wait.jpegLost())
        assertFalse(wait.jpegSaved())
        assertFalse(wait.keepsJpeg())
    }
    @Test fun nothingIsReportedWithoutTheDng() {
        val wait = RawJpegWait()
        assertFalse(wait.jpegSaved())
        assertFalse(wait.jpegLost())
    }
}
