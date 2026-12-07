package tw.luma.camera.raw

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import tw.luma.camera.CameraUiState
import tw.luma.camera.camera.CaptureSettings
import tw.luma.camera.camera.FrameAspect
import tw.luma.camera.gl.FilterSettings
import tw.luma.camera.lut.LutEncoding

class RawJobsTest {
    @Test
    fun snapshotTakesTheShutterMomentSettings() {
        val state = CameraUiState(
            selectedLut = "fuji-classic-chrome",
            filter = FilterSettings(strength = 0.7f, brightnessEv = -0.3f, encoding = LutEncoding.FLOG2, warmth = 0.2f, tint = -0.1f),
            capture = CaptureSettings(kelvin = 5200, tint = 3),
            photoAspect = FrameAspect.RATIO_4_3,
        )

        val job = RawJobs.snapshot(state, "20261208_101500_123")

        assertEquals(
            RawJob(
                time = "20261208_101500_123", lutId = "fuji-classic-chrome", strength = 0.7f, encoding = LutEncoding.FLOG2,
                warmth = 0.2f, tint = -0.1f, brightnessEv = -0.3f, aspect = "RATIO_4_3", kelvin = 5200, wbTint = 3, attempts = 0,
            ),
            job,
        )
        assertNull(RawJobs.snapshot(state.copy(capture = CaptureSettings()), "t").kelvin)
    }
}
