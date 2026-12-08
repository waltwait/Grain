package tw.luma.camera.raw

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DngReaderTest {
    @get:Rule val folder = TemporaryFolder()

    private val pixels = IntArray(8 * 6) { 64 + (it * 37) % 900 }

    private fun write(spec: DngSpec) = folder.newFile().also { DngTestWriter.write(it, spec) }

    private fun DngRaw.values(): IntArray = IntArray(width * height) { pixels.get(it).toInt() and 0xFFFF }

    @Test fun readsLittleAndBigEndianWithTheSameValues() {
        val big = DngReader.read(write(DngSpec(pixels, bigEndian = true, black = intArrayOf(60, 61, 62, 63))))
        val little = DngReader.read(write(DngSpec(pixels, bigEndian = false, black = intArrayOf(60, 61, 62, 63))))
        assertArrayEquals(pixels, big.values())
        assertArrayEquals(big.values(), little.values())
        assertArrayEquals(big.blackLevel, little.blackLevel, 0f)
        assertEquals(1023, big.whiteLevel)
        assertEquals(big.whiteLevel, little.whiteLevel)
        assertArrayEquals(DngTestWriter.SRGB_TO_XYZ_D50, big.color.forwardMatrix1, 1e-6)
        assertArrayEquals(big.color.forwardMatrix1, little.color.forwardMatrix1, 0.0)
        assertArrayEquals(big.color.colorMatrix1, little.color.colorMatrix1, 0.0)
    }

    @Test fun findsTheRawImageInASubIfdBehindAThumbnail() {
        val raw = DngReader.read(write(DngSpec(pixels, thumbnailFirst = true)))
        assertEquals(8, raw.width)
        assertEquals(6, raw.height)
        assertArrayEquals(pixels, raw.values())
        assertArrayEquals(DngTestWriter.XYZ_D65_TO_SRGB, raw.color.colorMatrix1, 1e-6)
    }

    @Test fun expandsASingleBlackLevelToAllFourSites() {
        assertArrayEquals(floatArrayOf(64f, 64f, 64f, 64f), DngReader.read(write(DngSpec(pixels, black = intArrayOf(64)))).blackLevel, 0f)
        assertArrayEquals(floatArrayOf(60f, 61f, 62f, 63f), DngReader.read(write(DngSpec(pixels, black = intArrayOf(60, 61, 62, 63)))).blackLevel, 0f)
    }

    @Test fun mapsEveryCfaPattern() {
        val patterns = mapOf(
            CfaPattern.RGGB to byteArrayOf(0, 1, 1, 2), CfaPattern.GRBG to byteArrayOf(1, 0, 2, 1),
            CfaPattern.GBRG to byteArrayOf(1, 2, 0, 1), CfaPattern.BGGR to byteArrayOf(2, 1, 1, 0))
        for ((expected, bytes) in patterns) assertEquals(expected, DngReader.read(write(DngSpec(pixels, cfa = bytes))).cfa)
        assertEquals(1, CfaPattern.GBRG.colorAt(0, 0))
        assertEquals(2, CfaPattern.GBRG.colorAt(1, 0))
        assertEquals(0, CfaPattern.GBRG.colorAt(0, 1))
        assertEquals(1, CfaPattern.GBRG.colorAt(1, 1))
        assertEquals(0, CfaPattern.RGGB.colorAt(2, 4))
    }

    @Test fun readsWarpRectilinearFromOpcodeList3() {
        val warp = DngReader.read(write(DngSpec(pixels, warp = doubleArrayOf(1.0, 0.01, 0.0, 0.0, 0.0, 0.0, 0.5, 0.5), bigEndian = false))).warp
        assertNotNull(warp)
        assertEquals(1, warp!!.planes.size)
        assertArrayEquals(doubleArrayOf(1.0, 0.01, 0.0, 0.0, 0.0, 0.0), warp.planes[0], 0.0)
        assertEquals(0.5, warp.centerX, 0.0)
        assertEquals(0.5, warp.centerY, 0.0)
        assertEquals(null, DngReader.read(write(DngSpec(pixels))).warp)
    }

    @Test fun readsIsoOrientationBaselineAndNoise() {
        val raw = DngReader.read(write(DngSpec(pixels, iso = 800, orientation = 6, baselineExposure = 0.5, noiseProfile = doubleArrayOf(2e-4, 1e-6))))
        assertEquals(800, raw.iso)
        assertEquals(6, raw.orientation)
        assertEquals(0.5, raw.baselineExposure, 1e-6)
        assertArrayEquals(doubleArrayOf(2e-4, 1e-6), raw.noiseProfile, 0.0)
        assertArrayEquals(doubleArrayOf(1.0, 1.0, 1.0), raw.color.asShotNeutral, 1e-6)
        assertEquals(21, raw.color.illuminant1)
        assertEquals(null, raw.color.forwardMatrix2)
    }

    @Test fun rejectsUnsupportedFiles() {
        for (spec in listOf(DngSpec(pixels, compression = 7), DngSpec(pixels, photometric = 34892), DngSpec(pixels, forwardMatrix1 = null))) {
            val file = write(spec)
            assertThrows(UnsupportedDngException::class.java) { DngReader.read(file) }
            assertFalse(DngReader.supports(file))
        }
        assertFalse(DngReader.supports(folder.newFile().apply { writeText("not a tiff") }))
        assertTrue(DngReader.supports(write(DngSpec(pixels))))
    }

    @Test fun withoutPixelsKeepsWhatDevelopingNeedsAndLetsTheSensorValuesGo() {
        val raw = DngReader.read(write(DngSpec(pixels, black = intArrayOf(60, 61, 62, 63))))
        val light = raw.withoutPixels()
        assertEquals(0, light.pixels.capacity())
        assertEquals(raw.width, light.width)
        assertEquals(raw.height, light.height)
        assertEquals(raw.cfa, light.cfa)
        assertArrayEquals(raw.blackLevel, light.blackLevel, 0f)
        assertEquals(raw.whiteLevel, light.whiteLevel)
        assertTrue(raw.color === light.color)
        assertEquals(raw.baselineExposure, light.baselineExposure, 0.0)
        assertEquals(raw.orientation, light.orientation)
        assertEquals(raw.iso, light.iso)
        assertTrue(raw.noiseProfile === light.noiseProfile && raw.warp === light.warp)
    }
}
