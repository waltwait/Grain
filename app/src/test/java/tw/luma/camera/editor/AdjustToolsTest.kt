package tw.luma.camera.editor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.luma.camera.editor.AdjustTool.*
import tw.luma.camera.gl.FilterSettings
import tw.luma.camera.raw.DngColor
import tw.luma.camera.raw.DngTestWriter
import tw.luma.camera.raw.RawColor
import tw.luma.camera.raw.RawOptions

class AdjustToolsTest {
    private val shot = RawShot(5100, 35)
    private val start = Adjustment(FilterSettings(), RawOptions())

    @Test fun rawPhotosGetSixToolsInOrder() {
        assertEquals(listOf("白平衡", "色偏", "曝光", "亮部", "暗部", "降噪"), AdjustTools.tools(shot).map { it.title })
    }

    @Test fun jpegPhotosGetExposureWarmthTint() {
        assertEquals(listOf("曝光", "冷暖", "色偏"), AdjustTools.tools(null).map { it.title })
    }

    @Test fun adjustTabOnlyForOnePhoto() {
        assertTrue(AdjustTools.visible(1))
        assertFalse(AdjustTools.visible(0))
        assertFalse(AdjustTools.visible(2))
    }

    @Test fun rangesAndSteps() {
        assertEquals(AdjustRange(2000f..10000f, 159), AdjustTools.range(WHITE_BALANCE, shot))
        assertEquals(AdjustRange(-50f..50f, 99), AdjustTools.range(TINT, shot))
        assertEquals(AdjustRange(-100f..100f, 199), AdjustTools.range(TINT, null))
        assertEquals(AdjustRange(-3f..3f, 59), AdjustTools.range(EXPOSURE, shot))
        assertEquals(AdjustRange(-2f..2f, 39), AdjustTools.range(EXPOSURE, null))
        assertEquals(AdjustRange(-100f..100f, 199), AdjustTools.range(HIGHLIGHTS, shot))
        assertEquals(AdjustRange(-100f..100f, 199), AdjustTools.range(SHADOWS, shot))
        assertEquals(AdjustRange(0f..100f, 99), AdjustTools.range(DENOISE, shot))
        assertEquals(AdjustRange(-100f..100f, 199), AdjustTools.range(WARMTH, null))
    }

    @Test fun whiteBalanceShowsTheShotUntilMoved() {
        assertEquals(5100f, AdjustTools.value(WHITE_BALANCE, start, shot))
        val moved = AdjustTools.set(WHITE_BALANCE, 5234f, start, shot)
        assertEquals(5250, moved.raw.kelvin)
        assertEquals(5250f, AdjustTools.value(WHITE_BALANCE, moved, shot))
        assertEquals("5250K", AdjustTools.label(WHITE_BALANCE, 5250f))
    }

    @Test fun resetWhiteBalanceReturnsToTheShot() {
        val moved = start.copy(raw = RawOptions(kelvin = 5250))
        val reset = AdjustTools.reset(WHITE_BALANCE, moved, shot)
        assertNull(reset.raw.kelvin)
        assertTrue(AdjustTools.isDefault(WHITE_BALANCE, reset, shot))
        assertFalse("A chosen 5100 K is not the shot's own neutral",
            AdjustTools.isDefault(WHITE_BALANCE, start.copy(raw = RawOptions(kelvin = 5100)), shot))
    }

    @Test fun denoiseDefaultsToTheIsoValue() {
        assertEquals(35f, AdjustTools.value(DENOISE, start, shot))
        val moved = AdjustTools.set(DENOISE, 60f, start, shot)
        assertEquals(60, moved.raw.denoise)
        assertNull(AdjustTools.reset(DENOISE, moved, shot).raw.denoise)
    }

    @Test fun exposureSnapsToTenthsAndClamps() {
        assertEquals(.3f, AdjustTools.set(EXPOSURE, .34f, start, shot).filter.brightnessEv, 1e-6f)
        assertEquals(3f, AdjustTools.set(EXPOSURE, 9f, start, shot).filter.brightnessEv, 1e-6f)
        assertEquals(2f, AdjustTools.set(EXPOSURE, 9f, start, null).filter.brightnessEv, 1e-6f)
        assertEquals(10000, AdjustTools.set(WHITE_BALANCE, 50000f, start, shot).raw.kelvin)
    }

    @Test fun toolsWriteOnlyTheirOwnField() {
        assertEquals(start.copy(raw = RawOptions(tint = 12)), AdjustTools.set(TINT, 12f, start, shot))
        assertEquals(start.copy(filter = FilterSettings(tint = 12f)), AdjustTools.set(TINT, 12f, start, null))
        assertEquals(start.copy(filter = FilterSettings(warmth = -20f)), AdjustTools.set(WARMTH, -20f, start, null))
        assertEquals(start.copy(filter = FilterSettings(highlights = -40f)), AdjustTools.set(HIGHLIGHTS, -40f, start, shot))
        assertEquals(start.copy(filter = FilterSettings(shadows = 30f)), AdjustTools.set(SHADOWS, 30f, start, shot))
        assertEquals(start.copy(raw = RawOptions(kelvin = 4000)), AdjustTools.set(WHITE_BALANCE, 4000f, start, shot))
        assertEquals(start.copy(raw = RawOptions(denoise = 70)), AdjustTools.set(DENOISE, 70f, start, shot))
        assertEquals(start.copy(filter = FilterSettings(brightnessEv = 1f)), AdjustTools.set(EXPOSURE, 1f, start, shot))
    }

    @Test fun labels() {
        assertEquals("+0.3 EV", AdjustTools.label(EXPOSURE, .3f))
        assertEquals("+0.0 EV", AdjustTools.label(EXPOSURE, 0f))
        assertEquals("-1.0 EV", AdjustTools.label(EXPOSURE, -1f))
        assertEquals("+12", AdjustTools.label(TINT, 12f))
        assertEquals("0", AdjustTools.label(SHADOWS, 0f))
        assertEquals("-5", AdjustTools.label(SHADOWS, -5f))
        assertEquals("35", AdjustTools.label(DENOISE, 35f))
    }

    @Test fun whiteBalanceNudgeKeepsTheShotsGreen() {
        // A shot under a greenish light: its neutral is off the temperature curve.
        val color = DngColor(DngTestWriter.XYZ_D65_TO_SRGB, null, null, null, DngTestWriter.SRGB_TO_XYZ_D50, null, 21, null,
            doubleArrayOf(0.8, 1.0, 0.7))
        val asShot = RawColor.neutral(color, null, 0)
        val shot = RawShot(RawColor.kelvinOf(color, asShot), 35, RawColor.tintOf(color, asShot))
        assertTrue(shot.tint != 0)
        // Touching 白平衡 without moving it away from the shot's own temperature keeps the shot's colour.
        val touched = shot.develop(RawOptions(kelvin = shot.kelvin))
        val developed = RawColor.neutral(color, touched.kelvin, touched.tint)
        // A neutral's scale does not matter, only its balance against green.
        assertArrayEquals(DoubleArray(3) { asShot[it] / asShot[1] }, DoubleArray(3) { developed[it] / developed[1] }, 0.01)
    }

    @Test fun shotTintIsAddedOnlyOnceAKelvinIsChosen() {
        val green = RawShot(5000, 35, tint = 12)
        assertEquals(RawOptions(kelvin = 5200, tint = 9), green.develop(RawOptions(kelvin = 5200, tint = -3)))
        assertEquals(RawOptions(tint = -3, denoise = 20), green.develop(RawOptions(tint = -3, denoise = 20)))
        assertEquals(50, green.develop(RawOptions(kelvin = 5200, tint = 45)).tint)
    }

    @Test fun toolStripLabelsFitSixAcrossTheLandscapePanel() {
        assertEquals("+0.3", AdjustTools.shortLabel(EXPOSURE, .3f))
        assertEquals("-1.0", AdjustTools.shortLabel(EXPOSURE, -1f))
        assertEquals("5250K", AdjustTools.shortLabel(WHITE_BALANCE, 5250f))
        // Six cells in a 320 dp panel leave about 42 dp of text each: six characters.
        for (photo in listOf(shot, null)) for (tool in AdjustTools.tools(photo)) {
            val r = AdjustTools.range(tool, photo).range
            for (v in listOf(r.start, r.endInclusive, -.3f)) assertTrue("$tool $v", AdjustTools.shortLabel(tool, v).length <= 6)
        }
    }
}
