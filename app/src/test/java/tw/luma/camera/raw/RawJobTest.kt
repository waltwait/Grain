package tw.luma.camera.raw

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import tw.luma.camera.lut.CubeLut
import tw.luma.camera.lut.LutEncoding

class RawJobTest {
    private val job = RawJob(time = "20261207_101010_000", lutId = "fuji-velvia", strength = 0.7f, encoding = LutEncoding.FLOG2,
        warmth = 0.25f, tint = -0.1f, brightnessEv = 0.3f, aspect = "RATIO_3_2", kelvin = 5200, wbTint = 3, attempts = 2)

    @Test fun jsonRoundTripsEveryField() {
        assertEquals(job, RawJob.fromJson(job.toJson()))
        val plain = job.copy(lutId = null, kelvin = null, attempts = 0)
        assertEquals(plain, RawJob.fromJson(plain.toJson()))
    }

    @Test fun corruptJsonIsNull() {
        assertNull(RawJob.fromJson(""))
        assertNull(RawJob.fromJson("{\"time\":"))
        assertNull(RawJob.fromJson("{\"lutId\":\"x\"}"))
    }

    @Test fun unknownKeysAreIgnored() {
        val text = job.toJson().removeSuffix("}") + ",\"future\":1}"
        assertEquals(job, RawJob.fromJson(text))
    }

    @Test fun missingLutDevelopsWithoutFilm() {
        val filter = job.filter { null }
        assertNull(filter.lut)
        assertEquals(0.7f, filter.strength)
        assertEquals(LutEncoding.FLOG2, filter.encoding)
        assertEquals(0.25f, filter.warmth)
        assertEquals(-0.1f, filter.tint)
        assertEquals(0.3f, filter.brightnessEv)
        val film = CubeLut.generate("Velvia", 2) { r, g, b -> floatArrayOf(r, g, b) }
        assertSame(film, job.filter { if (it == "fuji-velvia") film else null }.lut)
    }
}
