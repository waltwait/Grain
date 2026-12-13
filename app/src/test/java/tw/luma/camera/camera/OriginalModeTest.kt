package tw.luma.camera.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OriginalModeTest {
    @Test fun legacyBooleanMapsToOffOrJpg() {
        assertEquals(OriginalMode.JPG, OriginalMode.restore(null, true))
        assertEquals(OriginalMode.OFF, OriginalMode.restore(null, false))
        assertEquals(OriginalMode.OFF, OriginalMode.restore(null, null))
    }

    @Test fun storedNameWinsAndBadNamesFallBackToLegacy() {
        assertEquals(OriginalMode.RAW, OriginalMode.restore("RAW", false))
        assertEquals(OriginalMode.JPG, OriginalMode.restore("bogus", true))
    }

    @Test fun tapsCycleOffJpgRaw() {
        assertEquals(listOf(OriginalMode.JPG, OriginalMode.RAW, OriginalMode.OFF), OriginalMode.entries.map { it.next() })
        assertEquals(listOf("關", "JPG", "RAW"), OriginalMode.entries.map { it.label })
    }

    @Test fun rawOnlyForSupportedSingleCameraPhotos() {
        assertTrue(rawShot(OriginalMode.RAW, rawSupported = true, together = false, photo = true))
        assertFalse(rawShot(OriginalMode.RAW, rawSupported = false, together = false, photo = true))
        assertFalse(rawShot(OriginalMode.RAW, rawSupported = true, together = true, photo = true))
        assertFalse(rawShot(OriginalMode.RAW, rawSupported = true, together = false, photo = false))
        assertFalse(rawShot(OriginalMode.JPG, rawSupported = true, together = false, photo = true))
    }

    /** On the S24 the ultra-wide, main and telephoto lenses sit at about .6, 1 and 3; the rest is digital zoom. */
    @Test fun rawCropIsTheZoomPastTheLensInUse() {
        val s24 = listOf(.6f, 1f, 3f)
        for ((zoom, crop) in listOf(.6f to 1f, .8f to .8f / .6f, 1f to 1f, 2f to 2f, 2.9f to 2.9f, 3f to 1f, 10f to 10f / 3f))
            assertEquals("${zoom}×", crop, RawZoomRule.crop(zoom, s24, multiLens = true), 1e-4f)
        assertEquals("Just under a stop still counts as it", 1f, RawZoomRule.crop(2.99f, s24, multiLens = true), .01f)
    }

    @Test fun theLensTheCameraReportsWinsOverTheZoomStops() {
        val s24 = listOf(.6f, 1f, 3f)
        // In dim light the camera may stay on the main lens at 3× and crop it.
        assertEquals(3f, RawZoomRule.crop(3f, s24, multiLens = true, active = 1f), 1e-4f)
        assertEquals(2f, RawZoomRule.crop(2f, s24, multiLens = true, active = 1f), 1e-4f)
        assertEquals(10f / 3f, RawZoomRule.crop(10f, s24, multiLens = true, active = 3f), 1e-4f)
        assertEquals("Never wider than the lens's own frame", 1f, RawZoomRule.crop(2f, s24, multiLens = true, active = 3f), 0f)
    }

    @Test fun aSingleLensZoomsDigitallyFromItsOwnFrame() {
        assertEquals(2f, RawZoomRule.crop(2f, emptyList()), 0f)
        assertEquals(1f, RawZoomRule.crop(1f, emptyList()), 0f)
        assertEquals(1f, RawZoomRule.crop(.6f, listOf(1f)), 0f)
    }

    @Test fun unknownLensesKeepTheWholeRaw() {
        assertEquals(1f, RawZoomRule.crop(2f, emptyList(), multiLens = true), 0f)
        assertEquals(1f, RawZoomRule.crop(10f, emptyList(), multiLens = true), 0f)
    }

    @Test fun lensZoomsAreScaledToTheMainLens() {
        val lenses = RawZoomRule.normalize(mapOf("2" to .57f, "0" to 1.04f, "3" to 3.12f))
        assertEquals(1f, lenses.getValue("0"), 1e-6f)
        assertEquals(.57f / 1.04f, lenses.getValue("2"), 1e-6f)
        assertEquals(3f, lenses.getValue("3"), 1e-6f)
        assertTrue("No lens near 1× means the numbers describe another frame", RawZoomRule.normalize(mapOf("1" to 1.6f, "2" to 2.9f)).isEmpty())
        assertTrue(RawZoomRule.normalize(emptyMap<String, Float>()).isEmpty())
    }
}
