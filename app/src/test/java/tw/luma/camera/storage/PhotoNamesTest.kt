package tw.luma.camera.storage

import org.junit.Assert.*
import org.junit.Test

class PhotoNamesTest {
    @Test fun aRawOriginalNamesItsPhoto() {
        assertEquals("GRAIN_20261208_101500_123.jpg", PhotoNames.photoOfRawOriginal("GRAIN_20261208_101500_123_original.dng"))
        assertEquals("GRAIN_EDIT_20261208_101500_123.jpg", PhotoNames.photoOfRawOriginal("GRAIN_EDIT_20261208_101500_123_original.dng"))
        assertNull(PhotoNames.photoOfRawOriginal("GRAIN_20261208_101500_123.dng"))
        assertNull(PhotoNames.photoOfRawOriginal("GRAIN_20261208_101500_123_original.jpg"))
    }

    private val time = "20261004_201530_123"

    @Test fun editedAndOriginalNamesUseTheTargetPrefix() {
        assertEquals("GRAIN_EDIT_20261004_201530_123.jpg", PhotoNames.edited(SaveTarget.EDIT, time))
        assertEquals("GRAIN_EDIT_20261004_201530_123_original.jpg", PhotoNames.original(SaveTarget.EDIT, time))
        assertEquals("GRAIN_20261004_201530_123.jpg", PhotoNames.edited(SaveTarget.CAMERA, time))
        assertEquals("GRAIN_20261004_201530_123_original.jpg", PhotoNames.original(SaveTarget.CAMERA, time))
    }

    @Test fun queryPathsEndWithASlash() {
        assertEquals("Pictures/Grain Edits/", SaveTarget.EDIT.queryPath)
        assertEquals("Pictures/Grain/", SaveTarget.CAMERA.queryPath)
        assertTrue(SaveTarget.EDIT.alwaysSaveOriginal)
        assertFalse(SaveTarget.CAMERA.alwaysSaveOriginal)
    }

    @Test fun originalBaseIsTheEditedNameWithoutExtensionPlusSuffix() {
        assertEquals("GRAIN_EDIT_x_original", PhotoNames.originalBase("GRAIN_EDIT_x.jpg"))
        assertNull(PhotoNames.originalBase("GRAIN_EDIT_x_original.jpg"))
        assertNull(PhotoNames.originalBase("GRAIN_EDIT_x_original.png"))
        assertNull(PhotoNames.originalBase("note.png"))
    }

    @Test fun originalKeepsTheSourceExtension() {
        assertEquals("GRAIN_EDIT_20261004_201530_123_original.png", PhotoNames.original(SaveTarget.EDIT, time, "png"))
        assertEquals("GRAIN_EDIT_20261004_201530_123_original.heic", PhotoNames.original(SaveTarget.EDIT, time, "heic"))
    }

    @Test fun isOriginalRecognizesTheSuffixOnly() {
        assertTrue(PhotoNames.isOriginal("GRAIN_EDIT_x_original.jpg"))
        assertFalse(PhotoNames.isOriginal("GRAIN_EDIT_x.jpg"))
        assertTrue("A renamed duplicate original is still an original, so it never shows up as an edit", PhotoNames.isOriginal("GRAIN_EDIT_x_original (1).jpg"))
        assertTrue(PhotoNames.isOriginal("GRAIN_EDIT_x_original (12).png"))
        assertFalse("An edit that was renamed is still an edit", PhotoNames.isOriginal("GRAIN_EDIT_x (1).jpg"))
        assertNull(PhotoNames.originalBase("GRAIN_EDIT_x_original (1).jpg"))
    }

    @Test fun isOriginalIgnoresTheExtension() {
        assertTrue(PhotoNames.isOriginal("GRAIN_EDIT_x_original.png"))
        assertTrue(PhotoNames.isOriginal("GRAIN_EDIT_x_original.heic"))
    }

    @Test fun furtherOutputsOfTheSamePhotoGetASequenceNumber() {
        assertEquals("GRAIN_EDIT_20261004_201530_123.jpg", PhotoNames.edited(SaveTarget.EDIT, time, 1))
        assertEquals("GRAIN_EDIT_20261004_201530_123-2.jpg", PhotoNames.edited(SaveTarget.EDIT, time, 2))
        assertEquals("GRAIN_EDIT_20261004_201530_123-10.jpg", PhotoNames.edited(SaveTarget.EDIT, time, 10))
    }

    @Test fun everyOutputOfAPhotoPointsAtTheSameOriginal() {
        assertEquals("GRAIN_EDIT_x_original", PhotoNames.originalBase("GRAIN_EDIT_x-2.jpg"))
        assertEquals("GRAIN_EDIT_x_original", PhotoNames.originalBase("GRAIN_EDIT_x-17.jpg"))
        assertEquals("GRAIN_EDIT_x_original", PhotoNames.originalBase("GRAIN_EDIT_x.jpg"))
    }

    @Test fun aRenamedDuplicateStillDoesNotFindAnOriginal() {
        assertEquals("GRAIN_EDIT_x (1)_original", PhotoNames.originalBase("GRAIN_EDIT_x (1).jpg"))
    }

    @Test fun rawNames() {
        assertEquals("GRAIN_20261207_101010_000.dng", PhotoNames.rawOnly("20261207_101010_000"))
        assertEquals("GRAIN_x_original.dng", PhotoNames.rawOriginalName("GRAIN_x-2.jpg"))
        assertEquals("GRAIN_x_original.dng", PhotoNames.rawOriginalName("GRAIN_x.jpg"))
        assertNull(PhotoNames.rawOriginalName("GRAIN_x.dng"))
        assertNull(PhotoNames.rawOriginalName("GRAIN_x_original.jpg"))
        assertFalse(PhotoNames.isOriginal("GRAIN_x.dng"))
        assertTrue(PhotoNames.isOriginal("GRAIN_x_original.dng"))
    }

    @Test fun grainRawIsADngGrainWrote() {
        for (name in listOf("GRAIN_x_original.dng", "GRAIN_x.DNG", "GRAIN_EDIT_x_original.dng")) assertTrue(name, PhotoNames.isGrainRaw(name))
        for (name in listOf("IMG_1234.dng", "GRAIN_x.jpg", "GRAIN_x_original.jpg")) assertFalse(name, PhotoNames.isGrainRaw(name))
    }
}
