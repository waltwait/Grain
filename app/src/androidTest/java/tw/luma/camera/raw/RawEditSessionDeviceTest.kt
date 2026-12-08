package tw.luma.camera.raw

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.random.Random

/** Runs real shaders. Emulator or spare phone only: never on the phone that has the personal build installed. */
@RunWith(AndroidJUnit4::class)
class RawEditSessionDeviceTest {
    private val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir

    private fun dng(width: Int = 64, height: Int = 48): File {
        val random = Random(7)
        return File.createTempFile("edit", ".dng", dir).also {
            DngTestWriter.write(it, DngSpec(IntArray(width * height) { 64 + random.nextInt(960) }, width, height, bigEndian = false, white = 1023))
        }
    }

    @Test fun returningToTheShotMatchesTheFirstPreview() = runBlocking {
        val file = dng()
        val session = RawEditSession.open(file, 1_500_000, null)
        try {
            session.develop(RawOptions(kelvin = 3000))
            val again = session.develop(RawOptions())
            val first = session.preview.linear
            assertEquals(first.width, again.width)
            assertEquals(first.height, again.height)
            for (i in 0 until first.width * first.height * 4) assertEquals("value $i", first.rgba.get(i), again.rgba.get(i), 1e-3f)
        } finally { session.close(); file.delete() }
    }

    @Test fun denoiseChangeKeepsTheSize() = runBlocking {
        val file = dng()
        val session = RawEditSession.open(file, 1_500_000, null)
        try {
            val light = session.develop(RawOptions(denoise = 90))
            assertEquals(session.preview.base.width, light.width)
            assertEquals(session.preview.base.height, light.height)
        } finally { session.close(); file.delete() }
    }

    @Test fun developAfterCloseFails() = runBlocking {
        val file = dng()
        val session = RawEditSession.open(file, 1_500_000, null)
        session.close()
        file.delete()
        assertThrows(IllegalStateException::class.java) { runBlocking { session.develop(RawOptions()) } }
        Unit
    }

    @Test fun sessionPreviewMatchesThePlainPreview() = runBlocking {
        // Several photos use RawDevelop.preview, one photo a session: the same photo must look the same either way.
        val file = dng()
        val plain = RawDevelop.preview(file, 1_500_000, null)
        val session = RawEditSession.open(file, 1_500_000, null)
        try {
            val kept = session.preview
            assertEquals(plain.kelvin, kept.kelvin)
            assertEquals(plain.tint, kept.tint)
            assertEquals(plain.denoise, kept.denoise)
            assertEquals(plain.linear.width, kept.linear.width)
            assertEquals(plain.linear.height, kept.linear.height)
            for (i in 0 until plain.linear.width * plain.linear.height * 4)
                assertEquals("value $i", plain.linear.rgba.get(i), kept.linear.rgba.get(i), 1e-3f)
        } finally { session.close(); plain.base.recycle(); file.delete() }
    }
}
