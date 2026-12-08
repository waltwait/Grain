package tw.luma.camera.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.luma.camera.gallery.FilmIndex
import tw.luma.camera.gl.FilterSettings
import tw.luma.camera.lut.CubeLut
import tw.luma.camera.lut.LutEncoding

class PhotoCommentTest {
    private val film = CubeLut.generate("Velvia 50", 2) { r, g, b -> floatArrayOf(r, g, b) }
    private val filter = FilterSettings(lut = film, strength = 0.7f, brightnessEv = 0.3f, encoding = LutEncoding.FLOG2)

    @Test fun jpegCommentIsUnchanged() {
        // The line PhotoStorage wrote before RAW existed, kept word for word.
        fun before(f: FilterSettings) = "LUT=${FilmIndex.encodeTitle(f.lut?.title ?: "Original")}; strength=${f.strength}; input=${f.encoding.name}; imageEV=${f.brightnessEv}"
        assertEquals(before(filter), PhotoComment.jpeg(filter))
        assertEquals(before(FilterSettings()), PhotoComment.jpeg(FilterSettings()))
        assertEquals("LUT=Velvia 50; strength=0.7; input=FLOG2; imageEV=0.3", PhotoComment.jpeg(filter))
    }

    @Test fun rawCommentStillIndexesTheFilm() {
        assertEquals("Velvia 50", FilmIndex.filmOf(PhotoComment.raw(filter, 5200, 3, 45, edited = false), "無濾鏡"))
        assertEquals("無濾鏡", FilmIndex.filmOf(PhotoComment.raw(FilterSettings(), 5200, 0, 45, edited = true), "無濾鏡"))
    }

    @Test fun cameraRawRecordsItsImageEvButNoEditorExposure() {
        val comment = PhotoComment.raw(filter, 5200, 3, 45, edited = false)
        assertEquals("LUT=Velvia 50; strength=0.7; input=RAW; encoding=FLOG2; imageEV=0.3; wb=5200K; tint=3; exposure=0.0; highlights=0; shadows=0; denoise=45", comment)
        assertTrue("input=RAW" in comment)
    }

    @Test fun rawCommentRecordsTheEditorTone() {
        val comment = PhotoComment.raw(FilterSettings(brightnessEv = .7f, highlights = -40f, shadows = 25f), 5200, 3, 40, edited = true)
        assertTrue(comment, "exposure=0.7; highlights=-40; shadows=25" in comment)
    }
}
