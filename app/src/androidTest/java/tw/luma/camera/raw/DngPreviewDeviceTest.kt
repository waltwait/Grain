package tw.luma.camera.raw

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.media.ThumbnailUtils
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.random.Random

/** Verifies Android's ImageDecoder/SkRawCodec decodes embedded DNG previews upright. Emulator or spare phone only. */
@RunWith(AndroidJUnit4::class)
class DngPreviewDeviceTest {
    private val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir

    @Test fun imageDecoderRendersEmbeddedPreviewUprightForEveryRotation() {
        val cases = listOf(
            Triple(1, 0, 1024 to 768),
            Triple(3, 180, 1024 to 768),
            Triple(6, 90, 768 to 1024),
            Triple(8, 270, 768 to 1024),
        )
        for ((orientation, expectedDegrees, expectedSize) in cases) {
            val (w, h) = expectedSize
            val random = Random(orientation)
            val file = File.createTempFile("preview-$orientation-", ".dng", dir)
            val upright = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            var decoded: Bitmap? = null
            var thumb: Bitmap? = null
            try {
                DngTestWriter.write(
                    file,
                    DngSpec(
                        pixels = IntArray(64 * 48) { 64 + random.nextInt(960) },
                        width = 64,
                        height = 48,
                        orientation = orientation,
                        bigEndian = false,
                        white = 1023,
                    ),
                )
                Canvas(upright).apply {
                    drawRect(0f, 0f, w.toFloat(), h / 2f, Paint().apply { color = Color.rgb(255, 0, 0) })
                    drawRect(0f, h / 2f, w.toFloat(), h.toFloat(), Paint().apply { color = Color.rgb(0, 0, 255) })
                }

                assertTrue("orientation $orientation embed", DngPreview.embedFromUpright(file, upright))
                assertEquals("orientation $orientation exif", expectedDegrees, ExifInterface(file).rotationDegrees)
                assertTrue("orientation $orientation readable", DngReader.supports(file))

                decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, _, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
                assertEquals("orientation $orientation width", w, decoded.width)
                assertEquals("orientation $orientation height", h, decoded.height)

                val top = decoded.getPixel(w / 2, h / 4)
                val bottom = decoded.getPixel(w / 2, h * 3 / 4)
                assertTrue("orientation $orientation top red=$top", Color.red(top) > 200 && Color.blue(top) < 50)
                assertTrue("orientation $orientation bottom blue=$bottom", Color.blue(bottom) > 200 && Color.red(bottom) < 50)

                thumb = ThumbnailUtils.createImageThumbnail(file, Size(160, 160), null)
                assertEquals("orientation $orientation thumb portrait=${h > w}", h > w, thumb.height > thumb.width)
                val thumbTop = thumb.getPixel(thumb.width / 2, thumb.height / 4)
                val thumbBottom = thumb.getPixel(thumb.width / 2, thumb.height * 3 / 4)
                assertTrue("orientation $orientation thumb top red=$thumbTop", Color.red(thumbTop) > 200 && Color.blue(thumbTop) < 50)
                assertTrue("orientation $orientation thumb bottom blue=$thumbBottom", Color.blue(thumbBottom) > 200 && Color.red(thumbBottom) < 50)
            } finally {
                thumb?.recycle()
                decoded?.recycle()
                upright.recycle()
                file.delete()
            }
        }
    }
}
