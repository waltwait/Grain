package tw.luma.camera.raw

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class RawToneTest {
    @Test fun identityBelowKnee() {
        for (x in listOf(-0.1f, 0f, 0.5f, RawTone.KNEE)) assertEquals(x, RawTone.shoulder(x), 1e-6f)
    }

    @Test fun continuousWithSlopeOneAtKnee() {
        val h = 1e-4f
        val slope = (RawTone.shoulder(RawTone.KNEE + h) - RawTone.shoulder(RawTone.KNEE - h)) / (2 * h)
        assertEquals(1f, slope, 1e-2f)
    }

    @Test fun monotonicAndBelowOne() {
        // Strictly below 1 while float can still tell; far above the knee it rounds to exactly 1, never past it.
        val values = listOf(0.9f, 1.2f, 2f, 3f).map { RawTone.shoulder(it) }
        assertTrue(values.all { it < 1f })
        assertTrue(values.zipWithNext().all { (a, b) -> b > a })
        val far = listOf(3f, 10f, 100f, 1e6f).map { RawTone.shoulder(it) }
        assertTrue(far.all { it <= 1f })
        assertTrue(far.zipWithNext().all { (a, b) -> b >= a })
    }

    @Test fun exposureScaleUsesBaseline() {
        assertEquals(2f * 2f.pow(RawTone.BASE_EXPOSURE_EV), RawTone.exposureScale(1.0), 1e-5f)
        assertEquals(2f.pow(RawTone.BASE_EXPOSURE_EV), RawTone.exposureScale(0.0), 1e-5f)
    }
}
