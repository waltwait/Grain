package tw.luma.camera.editor

import android.graphics.Bitmap
import org.junit.Assert.*
import org.junit.Test
import tw.luma.camera.gl.FilterSettings
import tw.luma.camera.raw.LinearPixels
import tw.luma.camera.raw.RawOptions
import java.nio.ByteBuffer
import java.nio.ByteOrder

class PhotoEditorUiStateTest {
    private fun batch(vararg status: PhotoBatchStatus) = PhotoBatchProgress(
        status.mapIndexed { index, value -> PhotoBatchItem("photo-$index", value) })

    @Test fun emptyOrUntouchedImportIsNotFinished() {
        assertFalse(PhotoEditorUiState().finished)
        assertFalse(PhotoEditorUiState(sources = listOf("a")).finished)
        assertFalse(PhotoEditorUiState(sources = listOf("a", "b")).finished)
    }

    @Test fun singlePhotoIsFinishedOnlyWhileTheSavedSettingsAreCurrent() {
        val filter = FilterSettings(strength = .6f)
        val saved = PhotoEditorUiState(sources = listOf("a"),
            selection = PhotoEditSelection(filter = filter, savedFilter = filter))
        assertTrue(saved.finished)
        val changed = saved.copy(selection = saved.selection.adjusted(FilterSettings(strength = .3f)))
        assertFalse("A new filter is an unsaved draft", changed.finished)
        assertFalse("Still exporting", saved.copy(saving = true).finished)
    }

    @Test fun batchIsFinishedOnlyWhenEveryPhotoIsSaved() {
        val sources = listOf("photo-0", "photo-1", "photo-2")
        fun state(progress: PhotoBatchProgress?) = PhotoEditorUiState(sources = sources, batch = progress)
        assertTrue(state(batch(PhotoBatchStatus.SAVED, PhotoBatchStatus.SAVED, PhotoBatchStatus.SAVED)).finished)
        assertFalse("Stopped early", state(batch(PhotoBatchStatus.SAVED, PhotoBatchStatus.SAVED, PhotoBatchStatus.PENDING)).finished)
        assertFalse("A failed photo can still be retried", state(batch(PhotoBatchStatus.SAVED, PhotoBatchStatus.FAILED, PhotoBatchStatus.SAVED)).finished)
        assertFalse("Not started", state(null).finished)
        assertFalse(state(batch(PhotoBatchStatus.SAVED, PhotoBatchStatus.SAVED, PhotoBatchStatus.SAVED)).copy(saving = true).finished)
    }

    @Test fun rawPreviewKeepsTheEditorUsable() {
        val linear = LinearPixels(2, 1, ByteBuffer.allocateDirect(2 * 4 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer())
        val state = PhotoEditorUiState(bitmap = placeholderBitmap(), linear = linear, sources = listOf("GRAIN_20261208_101500_123_original.dng"))
        assertTrue(state.canEdit)
        assertSame(linear, state.linear)
    }

    private fun light() = LinearPixels(2, 1, ByteBuffer.allocateDirect(2 * 4 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer())

    @Test fun saveWaitsForTheDevelopedLight() {
        val wanted = RawOptions(kelvin = 5200)
        val selection = PhotoEditSelection(raw = wanted).presented(0)
        val stale = PhotoEditorUiState(bitmap = placeholderBitmap(), linear = light(), linearRaw = RawOptions(), selection = selection,
            sources = listOf("GRAIN_20261208_101500_123_original.dng"))
        assertFalse("The preview still shows the old white balance", stale.canSave)
        assertTrue(stale.copy(linearRaw = wanted).canSave)
    }

    @Test fun comparingShowsTheShotAsTaken() {
        val base = light()
        val edited = light()
        val state = PhotoEditorUiState(bitmap = placeholderBitmap(), linear = edited, baseLinear = base, sources = listOf("a"))
        assertSame(edited, state.previewLinear)
        assertSame(base, state.copy(selection = state.selection.compare(true)).previewLinear)
    }

    @Test fun finishedNeedsTheSavedRaw() {
        val filter = FilterSettings(strength = .6f)
        val state = PhotoEditorUiState(sources = listOf("a"), selection = PhotoEditSelection(filter = filter, savedFilter = filter,
            raw = RawOptions(denoise = 80), savedRaw = RawOptions()))
        assertFalse(state.finished)
        assertTrue(state.copy(selection = state.selection.copy(savedRaw = RawOptions(denoise = 80))).finished)
    }

    private fun failedDevelop(): PhotoEditorUiState {
        val bitmap = placeholderBitmap()
        return PhotoEditorUiState(bitmap = bitmap, linear = light(), linearRaw = RawOptions(),
            selection = PhotoEditSelection(raw = RawOptions(kelvin = 4200)), developError = "預覽暫時無法顯示",
            sources = listOf("GRAIN_20261208_101500_123_original.dng"))
    }

    @Test fun aFailedDevelopStaysOnScreenOverTheOldFrame() {
        val failed = failedDevelop()
        // The previous light is still drawn after the failure; that frame must not hide the message.
        val drawn = failed.presented(failed.bitmap!!, failed.selection.revision)
        assertEquals(failed.selection.revision, drawn.selection.renderedRevision)
        assertEquals("預覽暫時無法顯示", drawn.message)
        assertTrue(drawn.retriesDevelop)
        assertFalse("The old light is not what would be saved", drawn.canSave)
    }

    @Test fun retryIsOfferedOnlyWhileTheLightIsBehind() {
        val failed = failedDevelop()
        assertFalse(failed.copy(linearRaw = failed.selection.raw).retriesDevelop)
        assertFalse(failed.copy(developError = null).retriesDevelop)
        assertNull(failed.copy(developError = null).message)
        assertEquals("照片未儲存", failed.copy(error = "照片未儲存").message)
    }

    /** android.jar's Bitmap is a stub that cannot be built on the JVM; the editor state only checks it is there. */
    private fun placeholderBitmap(): Bitmap {
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        return unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, Bitmap::class.java) as Bitmap
    }
}
