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

    @Test fun toneLeavesMidGreyAndZeroSettingsAlone() {
        for (h in listOf(-100f, 0f, 100f)) for (s in listOf(-100f, 0f, 100f)) assertEquals(1f, RawTone.toneGain(.18f, h, s), 1e-6f)
        for (y in listOf(.001f, .05f, .18f, 1f, 8f)) assertEquals(1f, RawTone.toneGain(y, 0f, 0f), 1e-6f)
    }

    @Test fun shadowsMoveOnlyTheDarkEnd() {
        assertEquals(2.8284f, RawTone.toneGain(.18f / 16, 0f, 100f), 1e-3f) // 4 stops under: the full 1.5 EV
        assertEquals(.3536f, RawTone.toneGain(.18f / 16, 0f, -100f), 1e-3f)
        assertEquals(1f, RawTone.toneGain(.18f * 4, 0f, 100f), 1e-6f)
    }

    @Test fun highlightsMoveOnlyTheBrightEnd() {
        assertEquals(.3536f, RawTone.toneGain(.18f * 2f.pow(RawTone.HIGHLIGHT_STOPS), -100f, 0f), 1e-3f)
        assertEquals(1f, RawTone.toneGain(.18f / 4, -100f, 0f), 1e-6f)
    }

    @Test fun toneNeverReversesBrightness() {
        for (h in -100..100 step 50) for (s in -100..100 step 50) {
            var last = 0f
            for (i in 0..400) {
                val y = 1e-4f * 2f.pow(i * .05f)
                val out = y * RawTone.toneGain(y, h.toFloat(), s.toFloat())
                assertTrue("h=$h s=$s y=$y", out > last)
                last = out
            }
        }
    }

    @Test fun toneKeepsEnoughContrastToAvoidBanding() {
        // Local contrast in stops out per stop in: where it sinks far below 1, an 8-bit sky shows steps.
        for (h in -100..100 step 50) for (s in -100..100 step 50) for (i in -80..80) {
            val stops = i * .1f
            val y = .18f * 2f.pow(stops)
            fun out(v: Float) = kotlin.math.log2(v * RawTone.toneGain(v, h.toFloat(), s.toFloat()))
            val slope = (out(y * 2f.pow(.01f)) - out(y * 2f.pow(-.01f))) / .02f
            assertTrue("h=$h s=$s at $stops stops: slope $slope", slope >= .38f)
        }
    }
}
