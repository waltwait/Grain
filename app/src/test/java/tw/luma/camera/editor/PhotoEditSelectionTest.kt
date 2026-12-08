package tw.luma.camera.editor

import org.junit.Assert.*
import org.junit.Test
import tw.luma.camera.gl.FilterSettings
import tw.luma.camera.raw.RawOptions

class PhotoEditSelectionTest {
    @Test fun saveWaitsForTheCurrentPreview() {
        val original = PhotoEditSelection()
        assertFalse(original.canSave)
        val shown = original.presented(original.revision)
        assertTrue(shown.canSave)
        val changed = shown.adjusted(FilterSettings(strength = .5f))
        assertFalse(changed.canSave)
        assertSame(changed, changed.presented(original.revision))
        assertTrue(changed.presented(changed.revision).canSave)
    }
    @Test fun comparingOriginalKeepsTheExportSettings() {
        val filter = FilterSettings(brightnessEv = 1f)
        val edited = PhotoEditSelection().adjusted(filter, "test-film")
        val original = edited.compare(true)
        assertEquals(FilterSettings(), original.previewSettings)
        assertEquals(filter, original.filter)
        assertEquals("test-film", original.selectedId)
        assertFalse(original.presented(original.revision).canSave)
        assertEquals(filter, original.compare(false).previewSettings)
    }
    @Test fun savedSettingsCannotBeExportedAgainUntilChanged() {
        val edited = PhotoEditSelection().presented(0)
        val saved = edited.copy(savedFilter = edited.filter)
        assertFalse(saved.canSave)
        val changed = saved.adjusted(FilterSettings(brightnessEv = .5f))
        assertTrue(changed.presented(changed.revision).canSave)
    }
    @Test fun repeatedValuesDoNotRequestAnotherGpuFrame() {
        val selection = PhotoEditSelection().presented(0)
        assertSame(selection, selection.adjusted(selection.filter, selection.selectedId))
        assertSame(selection, selection.compare(false))
    }
    @Test fun rawChangeNeedsANewFrame() {
        val s = PhotoEditSelection(revision = 3, renderedRevision = 3)
        val e = s.edited(Adjustment(s.filter, RawOptions(kelvin = 5200)))
        assertEquals(4L, e.revision)
        assertEquals(RawOptions(kelvin = 5200), e.raw)
        assertFalse(e.canSave)
        assertTrue(e.presented(4).canSave)
    }
    @Test fun savedRawCannotBeSavedAgainUntilChanged() {
        val raw = RawOptions(kelvin = 4800)
        val saved = PhotoEditSelection(raw = raw, savedFilter = FilterSettings(), savedRaw = raw).presented(0)
        assertFalse(saved.canSave)
        assertTrue(saved.saved)
        val changed = saved.edited(Adjustment(saved.filter, raw.copy(denoise = 70)))
        assertFalse(changed.saved)
        assertTrue(changed.presented(changed.revision).canSave)
    }
    @Test fun editingTheSameValuesIsANoOp() {
        val s = PhotoEditSelection(raw = RawOptions(tint = 4)).presented(0)
        assertSame(s, s.edited(s.adjustment))
    }
    @Test fun newLightNeedsANewFrame() {
        val s = PhotoEditSelection().presented(0)
        val lit = s.relit()
        assertEquals(s.revision + 1, lit.revision)
        assertFalse(lit.canSave)
    }
    @Test fun singlePhotoBatchKeepsTheAdjustments() {
        val raw = RawOptions(kelvin = 4800, denoise = 60)
        val s = PhotoEditSelection(raw = raw)
        assertEquals(raw, s.rawFor(1))
        assertEquals(RawOptions(), s.rawFor(3))
    }
}
