package tw.luma.camera.editor

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tw.luma.camera.raw.DngSpec
import tw.luma.camera.raw.DngTestWriter

class PhotoEditorSourceTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun onlyAGrainNamedDngGrainCanReadIsDevelopedAsRaw() {
        val grain = folder.newFile().also { DngTestWriter.write(it, DngSpec(IntArray(48) { 200 + it })) }
        assertTrue(PhotoEditorSource.rawDng(grain, "GRAIN_20261208_101500_123_original.dng"))
        assertFalse("Another app's DNG opens as a photo", PhotoEditorSource.rawDng(grain, "IMG_0001.dng"))
        assertFalse(PhotoEditorSource.rawDng(grain, null))
        // Another app's compressed DNG kept as an edit's original carries a Grain name.
        val foreign = folder.newFile().also { DngTestWriter.write(it, DngSpec(IntArray(48) { 200 + it }, compression = 7)) }
        assertFalse(PhotoEditorSource.rawDng(foreign, "GRAIN_EDIT_20261208_101500_123_original.dng"))
    }

    @Test fun aRawPhotoStaysOnTheGpuOnlyWhenItCanBeAdjusted() {
        assertTrue(PhotoEditorSource.keepsRawOnGpu(raw = true, sourceCount = 1))
        assertFalse("Several photos have no 調整 tab", PhotoEditorSource.keepsRawOnGpu(raw = true, sourceCount = 2))
        assertFalse(PhotoEditorSource.keepsRawOnGpu(raw = false, sourceCount = 1))
    }

    @Test fun fallsBackOnUnreadablePrimaryButPropagatesCancellation() = runBlocking {
        assertEquals("primary", PhotoEditorSource.tryPrimaryOrFallback({ "primary" }, { "fallback" }))
        assertEquals("fallback", PhotoEditorSource.tryPrimaryOrFallback({ throw IllegalStateException("bad dng") }, { "fallback" }))
        assertEquals("fallback", PhotoEditorSource.tryPrimaryOrFallback({ throw OutOfMemoryError("oom") }, { "fallback" }))
        assertThrows(CancellationException::class.java) {
            runBlocking { PhotoEditorSource.tryPrimaryOrFallback({ throw CancellationException("cancelled") }, { "fallback" }) }
        }
        Unit
    }
}
