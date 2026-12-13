package tw.luma.camera.raw

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DngCropTest {
    @get:Rule val folder = TemporaryFolder()

    private val pixels = IntArray(8 * 6) { 64 + it * 11 }

    private fun write(spec: DngSpec) = folder.newFile().also { DngTestWriter.write(it, spec) }

    @Test fun zoomNarrowsTheCropToItsMiddle() {
        for (bigEndian in listOf(true, false)) for (short in listOf(false, true)) {
            val file = write(DngSpec(pixels, bigEndian = bigEndian, defaultCrop = intArrayOf(0, 0, 8, 6), shortCrop = short))
            assertTrue(DngCrop.zoom(file, 2f))
            assertArrayEquals("big endian $bigEndian, short $short", intArrayOf(2, 2, 4, 3), DngCrop.read(file))
        }
    }

    @Test fun zoomKeepsTheMarginTheCameraLeft() {
        val file = write(DngSpec(pixels, width = 8, height = 6, defaultCrop = intArrayOf(1, 1, 6, 4)))
        assertTrue(DngCrop.zoom(file, 2f))
        assertArrayEquals(intArrayOf(3, 2, 3, 2), DngCrop.read(file))
    }

    @Test fun theRawUnderTheCropIsUntouched() {
        val file = write(DngSpec(pixels, defaultCrop = intArrayOf(0, 0, 8, 6), thumbnailFirst = true))
        val before = DngReader.read(file).let { raw -> IntArray(raw.width * raw.height) { raw.pixels.get(it).toInt() } }
        assertTrue(DngCrop.zoom(file, 2f))
        val after = DngReader.read(file)
        assertArrayEquals(before, IntArray(after.width * after.height) { after.pixels.get(it).toInt() })
        assertArrayEquals(floatArrayOf(.25f, 2 / 6f, .75f, 5 / 6f), after.crop, 1e-6f)
    }

    @Test fun aFileWithoutACropIsLeftWhole() {
        val file = write(DngSpec(pixels))
        val bytes = file.readBytes()
        assertFalse(DngCrop.zoom(file, 2f))
        assertNull(DngCrop.read(file))
        assertArrayEquals(bytes, file.readBytes())
        assertNull(DngReader.read(file).crop)
    }

    @Test fun theReaderGivesTheCropAsFractionsOfTheActiveArea() {
        val raw = DngReader.read(write(DngSpec(pixels, defaultCrop = intArrayOf(2, 1, 4, 3))))
        assertArrayEquals(floatArrayOf(.25f, 1 / 6f, .75f, 4 / 6f), raw.crop, 1e-6f)
        assertEquals(null, DngReader.read(write(DngSpec(pixels, defaultCrop = intArrayOf(0, 0, 0, 3)))).crop)
    }
}
