package tw.luma.camera.raw

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.random.Random

class RawReferenceTest {
    private val color = DngColor(DngTestWriter.XYZ_D65_TO_SRGB, null, null, null, DngTestWriter.SRGB_TO_XYZ_D50, null, 21, null, null)

    private fun raw(values: IntArray, width: Int, height: Int, cfa: CfaPattern = CfaPattern.RGGB, black: Int = 64, white: Int = 1088): DngRaw {
        val pixels = ByteBuffer.allocateDirect(values.size * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
        values.forEach { pixels.put(it.toShort()) }
        pixels.flip()
        return DngRaw(width, height, cfa, FloatArray(4) { black.toFloat() }, white, color, 0.0, null, 1, 100, null, pixels)
    }

    private fun std(values: FloatArray, channel: Int): Double {
        val samples = values.filterIndexed { i, _ -> i % 3 == channel }
        val mean = samples.average()
        return sqrt(samples.sumOf { (it - mean) * (it - mean) } / samples.size)
    }

    @Test fun flatFieldStaysFlatForEveryCfa() {
        for (cfa in CfaPattern.entries) {
            val rgb = RawReference.demosaic(raw(IntArray(12 * 10) { 64 + 512 }, 12, 10, cfa))
            assertEquals(12 * 10 * 3, rgb.size)
            rgb.forEach { assertEquals("$cfa", 0.5f, it, 1e-4f) }
        }
    }

    @Test fun nativeSamplesAreKept() {
        val random = Random(3)
        val values = IntArray(10 * 8) { 64 + random.nextInt(1024) }
        for (cfa in CfaPattern.entries) {
            val rgb = RawReference.demosaic(raw(values, 10, 8, cfa))
            for (y in 0 until 8) for (x in 0 until 10) {
                val expected = ((values[y * 10 + x] - 64) / 1024f).coerceAtLeast(0f)
                assertEquals(expected, rgb[(y * 10 + x) * 3 + cfa.colorAt(x, y)], 1e-6f)
            }
        }
    }

    @Test fun belowBlackIsZero() {
        val rgb = RawReference.demosaic(raw(IntArray(6 * 6) { 10 }, 6, 6))
        rgb.forEach { assertEquals(0f, it, 1e-6f) }
    }

    @Test fun saturatedPixelsStayNeutralWhite() {
        val rgb = RawReference.demosaic(raw(IntArray(6 * 6) { 1088 }, 6, 6))
        val t = RawTransform(floatArrayOf(2f, 1f, 1.6f), floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f), floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f), 5000)
        RawReference.whiteBalance(rgb, t).forEach { assertEquals(1f, it, 1e-6f) }
    }

    @Test fun zeroStrengthDenoiseIsIdentity() {
        val random = Random(5)
        val rgb = FloatArray(16 * 12 * 3) { random.nextFloat() }
        assertArrayEquals(rgb, RawReference.denoise(rgb, 16, 12, RawDenoise.params(0), RawDenoise.noiseModel(null)), 1e-6f)
    }

    @Test fun denoiseHalvesFlatNoise() {
        val random = java.util.Random(7)
        val rgb = FloatArray(64 * 64 * 3) { 0.5f + 0.02f * random.nextGaussian().toFloat() }
        val out = RawReference.denoise(rgb, 64, 64, RawDenoise.params(50), RawDenoise.noiseModel(null))
        for (c in 0..2) assertTrue("channel $c: ${std(out, c)} vs ${std(rgb, c)}", std(out, c) < std(rgb, c) / 2)
    }

    @Test fun denoiseKeepsAStepEdge() {
        val rgb = FloatArray(32 * 16 * 3) { i -> if ((i / 3) % 32 < 16) 0.2f else 0.8f }
        val out = RawReference.denoise(rgb, 32, 16, RawDenoise.params(50), RawDenoise.noiseModel(null))
        for (y in 0 until 16) for (x in listOf(14, 17)) for (c in 0..2) {
            val i = (y * 32 + x) * 3 + c
            assertTrue("x $x: ${out[i]} vs ${rgb[i]}", abs(out[i] - rgb[i]) < 0.05f)
        }
    }

    @Test fun defaultStrengthFollowsIso() {
        assertEquals(15, RawDenoise.defaultStrength(100))
        assertEquals(45, RawDenoise.defaultStrength(800))
        assertEquals(75, RawDenoise.defaultStrength(6400))
        assertEquals(35, RawDenoise.defaultStrength(null))
        assertEquals(75, RawDenoise.defaultStrength(25600))
        assertEquals(15, RawDenoise.defaultStrength(50))
        assertEquals(30, RawDenoise.defaultStrength(283))
    }

    @Test fun noiseModelAveragesTheProfile() {
        assertEquals(2e-4f to 1e-6f, RawDenoise.noiseModel(null))
        val (s, o) = RawDenoise.noiseModel(doubleArrayOf(1e-4, 2e-6, 3e-4, 4e-6))
        assertEquals(2e-4f, s, 1e-9f)
        assertEquals(3e-6f, o, 1e-12f)
        assertEquals(RawDenoise.Params(1.5f, 4f), RawDenoise.params(50))
        assertEquals(RawDenoise.Params(1.5f, 2f), RawDenoise.params(50, scale = 2))
    }
}
