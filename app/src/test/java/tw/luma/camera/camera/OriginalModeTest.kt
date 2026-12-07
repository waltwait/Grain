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
        assertTrue(rawShot(OriginalMode.RAW, rawSupported = true, together = false, photo = true, zoom = 1f))
        assertFalse(rawShot(OriginalMode.RAW, rawSupported = false, together = false, photo = true, zoom = 1f))
        assertFalse(rawShot(OriginalMode.RAW, rawSupported = true, together = true, photo = true, zoom = 1f))
        assertFalse(rawShot(OriginalMode.RAW, rawSupported = true, together = false, photo = false, zoom = 1f))
        assertFalse(rawShot(OriginalMode.JPG, rawSupported = true, together = false, photo = true, zoom = 1f))
    }

    /** A RAW frame is the whole sensor whatever the zoom, so a zoomed photo would lose its framing. */
    @Test fun rawOnlyAtTheMainLensOwnZoom() {
        assertTrue(rawShot(OriginalMode.RAW, rawSupported = true, together = false, photo = true, zoom = 1.01f))
        for (zoom in listOf(0.6f, 1.5f, 2f, 3f, 10f))
            assertFalse("${zoom}×", rawShot(OriginalMode.RAW, rawSupported = true, together = false, photo = true, zoom = zoom))
    }
}
