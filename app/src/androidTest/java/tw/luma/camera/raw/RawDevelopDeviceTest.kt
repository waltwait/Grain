package tw.luma.camera.raw

import android.graphics.Bitmap
import android.graphics.Color
import android.opengl.GLES30
import android.opengl.GLUtils
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tw.luma.camera.camera.PhotoCrop
import tw.luma.camera.gl.EglCore
import tw.luma.camera.gl.FilterSettings
import tw.luma.camera.gl.LutRenderer
import tw.luma.camera.lut.CubeLut
import java.io.File
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.random.Random

/** Runs real shaders. Emulator or spare phone only: never on the phone that has the personal build installed. */
@RunWith(AndroidJUnit4::class)
class RawDevelopDeviceTest {
    private val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir

    private fun dng(width: Int, height: Int, orientation: Int = 1): File {
        val random = Random(11)
        return File.createTempFile("raw", ".dng", dir).also {
            DngTestWriter.write(it, DngSpec(IntArray(width * height) { 64 + random.nextInt(960) }, width, height,
                orientation = orientation, bigEndian = false, white = 1023))
        }
    }

    private fun encode(v: Float): Int {
        val x = RawTone.shoulder(v).coerceAtLeast(0f)
        val s = if (x <= 0.0031308f) x * 12.92f else 1.055f * x.pow(1 / 2.4f) - 0.055f
        return (s.coerceIn(0f, 1f) * 255).roundToInt()
    }

    @Test fun gpuMatchesCpuReference() {
        val file = dng(64, 48)
        val developed = RawDevelop.render(file, FilterSettings(), null, RawOptions(denoise = 0))
        val raw = DngReader.read(file)
        val t = RawColor.transform(raw.color, RawColor.neutral(raw.color, null, 0))
        val expected = RawReference.toLinearSrgb(RawReference.whiteBalance(RawReference.demosaic(raw), t), t,
            RawTone.exposureScale(raw.baselineExposure))
        try {
            assertEquals(64, developed.bitmap.width)
            assertEquals(48, developed.bitmap.height)
            assertEquals(0, developed.denoise)
            var worst = 0
            for (y in 0 until 48) for (x in 0 until 64) {
                val pixel = developed.bitmap.getPixel(x, y)
                val channels = intArrayOf(Color.red(pixel), Color.green(pixel), Color.blue(pixel))
                for (c in 0..2) worst = maxOf(worst, abs(channels[c] - encode(expected[(y * 64 + x) * 3 + c])))
            }
            assertTrue("largest 8-bit difference $worst", worst <= 2)
        } finally { developed.bitmap.recycle(); file.delete() }
    }

    @Test fun orientationSixSwapsTheOutput() {
        val file = dng(64, 48, orientation = 6)
        val developed = RawDevelop.render(file, FilterSettings(), null, RawOptions())
        try {
            assertEquals(48, developed.bitmap.width)
            assertEquals(64, developed.bitmap.height)
        } finally { developed.bitmap.recycle(); file.delete() }
    }

    @Test fun previewStaysUnderItsPixelBudget() {
        val file = dng(64, 48)
        val preview = RawDevelop.preview(file, 600)
        try {
            assertTrue(preview.linear.width * preview.linear.height <= 600)
            assertEquals(preview.linear.width, preview.base.width)
            assertEquals(preview.linear.height, preview.base.height)
            assertEquals(preview.linear.width * preview.linear.height * 4, preview.linear.rgba.capacity())
        } finally { preview.base.recycle(); file.delete() }
    }

    @Test fun bitmapMatchesPreviewBase() {
        val file = dng(64, 48)
        val preview = RawDevelop.preview(file, 600)
        val bitmap = RawDevelop.bitmap(file, 600)
        try {
            assertEquals(preview.base.width, bitmap.width)
            assertEquals(preview.base.height, bitmap.height)
            for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
                assertEquals("($x, $y)", preview.base.getPixel(x, y), bitmap.getPixel(x, y))
            }
        } finally { preview.base.recycle(); bitmap.recycle(); file.delete() }
    }

    @Test fun linearModeOffMatchesTodayBitForBit() {
        val size = 48
        val input = Bitmap.createBitmap(IntArray(size * size) { Color.rgb(it % size * 5, it / size * 5, (it * 7) % 256) }, size, size, Bitmap.Config.ARGB_8888)
        val film = CubeLut.generate("Curve", 17) { r, g, b -> floatArrayOf(r * r, g, 1 - b) }
        val settings = FilterSettings(lut = film, strength = 0.8f, brightnessEv = 0.3f, warmth = 0.2f)
        val today = LutRenderer.apply(input, settings)
        val tiled = EglCore().use {
            LutRenderer(false).use { renderer ->
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                val texture = LutRenderer.texture(GLES30.GL_TEXTURE_2D)
                GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, input, 0)
                try { renderer.renderTiles(texture, size, size, PhotoCrop(0, 0, size, size), settings, linear = false) }
                finally { GLES30.glDeleteTextures(1, intArrayOf(texture), 0) }
            }
        }
        try {
            for (y in 0 until size) for (x in 0 until size) assertEquals("($x, $y)", today.getPixel(x, y), tiled.getPixel(x, y))
        } finally { input.recycle(); today.recycle(); tiled.recycle() }
    }
}
