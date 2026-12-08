package tw.luma.camera.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import tw.luma.camera.gl.FilterSettings
import tw.luma.camera.raw.RawOptions

class AdjustDraftTest {
    private fun store() = HashMap<String, Any?>()

    @Test fun draftSurvivesProcessDeath() {
        val draft = Adjustment(FilterSettings(brightnessEv = .4f, warmth = 0f, tint = 0f, highlights = -30f, shadows = 20f),
            RawOptions(kelvin = 4800, tint = -6, denoise = 55))
        val saved = store()
        AdjustDraft.write(draft) { key, value -> saved[key] = value }
        assertEquals(draft, AdjustDraft.read({ saved[it] }, 1f))
    }

    @Test fun jpegWarmthAndTintSurviveToo() {
        val draft = Adjustment(FilterSettings(strength = .5f, warmth = 35f, tint = -12f), RawOptions())
        val saved = store()
        AdjustDraft.write(draft) { key, value -> saved[key] = value }
        assertEquals(draft, AdjustDraft.read({ saved[it] }, .5f))
    }

    @Test fun missingOrBrokenValuesFallBackToDefaults() {
        assertEquals(Adjustment(FilterSettings(strength = .6f), RawOptions()), AdjustDraft.read({ null }, .6f))
        val broken = mapOf<String, Any?>("exposure" to Float.NaN, "raw-tint" to "x")
        assertEquals(Adjustment(FilterSettings(), RawOptions()), AdjustDraft.read({ broken[it] }, 1f))
    }

    @Test fun shotValuesStayNull() {
        val saved = store()
        AdjustDraft.write(Adjustment(FilterSettings(), RawOptions(kelvin = 4000, denoise = 20))) { key, value -> saved[key] = value }
        AdjustDraft.write(Adjustment(FilterSettings(), RawOptions())) { key, value -> saved[key] = value }
        val read = AdjustDraft.read({ saved[it] }, 1f)
        assertNull(read.raw.kelvin)
        assertNull(read.raw.denoise)
    }
}
