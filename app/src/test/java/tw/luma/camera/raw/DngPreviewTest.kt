package tw.luma.camera.raw

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class DngPreviewTest {
    @get:Rule val folder = TemporaryFolder()

    private val pixels = IntArray(8 * 6) { 64 + (it * 37) % 900 }

    private fun baselineJpeg(
        width: Int,
        height: Int,
        subH: Int = 2,
        subV: Int = 2,
        marker: Int = 0xC0,
        includeApp0: Boolean = true,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        // SOI
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        // Optional APP0 JFIF segment
        if (includeApp0) out.write(byteArrayOf(0xFF.toByte(), 0xE0.toByte(), 0x00, 0x04, 0x01, 0x02))
        // SOFn segment: length 17 (2 + 1 + 2 + 2 + 1 + 3*3)
        out.write(byteArrayOf(0xFF.toByte(), marker.toByte(), 0x00, 17, 8))
        out.write(byteArrayOf(((height ushr 8) and 0xFF).toByte(), (height and 0xFF).toByte()))
        out.write(byteArrayOf(((width ushr 8) and 0xFF).toByte(), (width and 0xFF).toByte()))
        out.write(byteArrayOf(3))
        out.write(byteArrayOf(1, (((subH and 0xF) shl 4) or (subV and 0xF)).toByte(), 0))
        out.write(byteArrayOf(2, 0x11, 1))
        out.write(byteArrayOf(3, 0x11, 1))
        // SOS + dummy payload + EOI
        out.write(byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0x00, 0x04, 0x00, 0x00, 0x12, 0x34, 0xFF.toByte(), 0xD9.toByte()))
        return out.toByteArray()
    }

    private fun forwardTransform(orientation: Int): Pair<Int, Boolean> = when (orientation) {
        2 -> 0 to true
        3 -> 180 to false
        4 -> 180 to true
        5 -> 270 to true
        6 -> 90 to false
        7 -> 90 to true
        8 -> 270 to false
        else -> 0 to false
    }

    private fun matMul(a: IntArray, b: IntArray): IntArray = intArrayOf(
        a[0] * b[0] + a[1] * b[2],
        a[0] * b[1] + a[1] * b[3],
        a[2] * b[0] + a[3] * b[2],
        a[2] * b[1] + a[3] * b[3],
    )

    private fun rotMat(degrees: Int): IntArray = when ((degrees % 360 + 360) % 360) {
        90 -> intArrayOf(0, -1, 1, 0)
        180 -> intArrayOf(-1, 0, 0, -1)
        270 -> intArrayOf(0, 1, -1, 0)
        else -> intArrayOf(1, 0, 0, 1)
    }

    private fun flipXMat(flip: Boolean): IntArray = if (flip) intArrayOf(-1, 0, 0, 1) else intArrayOf(1, 0, 0, 1)

    @Test fun inverseOrientationCancelsExifForwardTransformForAllEightOrientations() {
        val identity = intArrayOf(1, 0, 0, 1)
        for (orientation in 1..8) {
            val (fwdRot, fwdFlip) = forwardTransform(orientation)
            // Forward (stored -> upright): postScale(-1, 1) if flipped, then postRotate(rot).
            val forward = matMul(rotMat(fwdRot), flipXMat(fwdFlip))
            val (invRot, invFlip) = DngPreview.inverseOrientation(orientation)
            // Inverse (upright -> stored): postRotate(rot), then postScale(-1, 1) if flipped.
            val inverse = matMul(flipXMat(invFlip), rotMat(invRot))
            assertArrayEquals("orientation $orientation", identity, matMul(inverse, forward))
            assertArrayEquals("orientation $orientation reverse", identity, matMul(forward, inverse))
        }
    }

    @Test fun parseJpegInfoReadsDimensionsAndSubsamplingAndRejectsNonBaseline() {
        assertEquals(DngPreview.JpegInfo(1024, 768, 2, 2), DngPreview.parseJpegInfo(baselineJpeg(1024, 768, 2, 2)))
        assertEquals(DngPreview.JpegInfo(768, 1024, 2, 1), DngPreview.parseJpegInfo(baselineJpeg(768, 1024, 2, 1)))
        assertEquals(DngPreview.JpegInfo(640, 480, 1, 1), DngPreview.parseJpegInfo(baselineJpeg(640, 480, 1, 1)))
        assertNull(DngPreview.parseJpegInfo(baselineJpeg(1024, 768, marker = 0xC2))) // progressive SOF2
        assertNull(DngPreview.parseJpegInfo(byteArrayOf(0x00, 0x01, 0x02, 0x03)))
        assertNull(DngPreview.parseJpegInfo(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())))
    }

    private data class ParsedEntry(val tag: Int, val type: Int, val count: Int, val rawValue: ByteArray) {
        fun u16(order: ByteOrder, index: Int = 0): Int = ByteBuffer.wrap(rawValue).order(order).getShort(index * 2).toInt() and 0xFFFF
        fun u32(order: ByteOrder): Long = ByteBuffer.wrap(rawValue).order(order).getInt(0).toLong() and 0xFFFF_FFFFL
    }

    private fun readIfd(bytes: ByteArray, offset: Int, order: ByteOrder): List<ParsedEntry> {
        val buf = ByteBuffer.wrap(bytes).order(order)
        val count = buf.getShort(offset).toInt() and 0xFFFF
        return List(count) { i ->
            val at = offset + 2 + i * 12
            ParsedEntry(
                tag = buf.getShort(at).toInt() and 0xFFFF,
                type = buf.getShort(at + 2).toInt() and 0xFFFF,
                count = buf.getInt(at + 4),
                rawValue = bytes.copyOfRange(at + 8, at + 12),
            )
        }
    }

    @Test fun embedsPreviewIntoLittleAndBigEndianDngsAndPreservesRawData() {
        val warp = doubleArrayOf(1.0, 0.01, 0.0, 0.0, 0.0, 0.0, 0.5, 0.5)
        val jpeg = baselineJpeg(1024, 768, subH = 2, subV = 2)
        for (bigEndian in listOf(false, true)) for (thumbnailFirst in listOf(false, true)) {
            val label = "bigEndian=$bigEndian thumbnailFirst=$thumbnailFirst"
            val file = folder.newFile()
            DngTestWriter.write(
                file,
                DngSpec(
                    pixels = pixels,
                    orientation = 6,
                    bigEndian = bigEndian,
                    thumbnailFirst = thumbnailFirst,
                    iso = 800,
                    baselineExposure = 0.5,
                    warp = warp,
                    defaultCrop = intArrayOf(0, 0, 8, 6),
                ),
            )
            val order = if (bigEndian) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN
            val beforeRaw = DngReader.read(file)
            val beforePixels = IntArray(beforeRaw.width * beforeRaw.height) { beforeRaw.pixels.get(it).toInt() and 0xFFFF }
            val beforeCrop = DngCrop.read(file)
            val preExistingSubIfds = run {
                val bytes = file.readBytes()
                val buf = ByteBuffer.wrap(bytes).order(order)
                val ifd0 = readIfd(bytes, buf.getInt(4), order)
                ifd0.firstOrNull { it.tag == 330 }?.let { e ->
                    if (e.count == 1) listOf(e.u32(order).toInt())
                    else {
                        val off = e.u32(order).toInt()
                        List(e.count) { buf.getInt(off + it * 4) }
                    }
                }.orEmpty()
            }

            assertFalse(label, DngPreview.hasPreview(file))
            assertEquals(label, 6, DngPreview.readOrientation(file))
            assertTrue(label, DngPreview.embed(file, jpeg))
            assertTrue(label, DngPreview.hasPreview(file))
            assertEquals(label, 6, DngPreview.readOrientation(file))

            // Verify raw data and metadata remain bit-for-bit identical.
            assertTrue(label, DngReader.supports(file))
            val afterRaw = DngReader.read(file)
            val afterPixels = IntArray(afterRaw.width * afterRaw.height) { afterRaw.pixels.get(it).toInt() and 0xFFFF }
            assertEquals(label, beforeRaw.width, afterRaw.width)
            assertEquals(label, beforeRaw.height, afterRaw.height)
            assertEquals(label, beforeRaw.orientation, afterRaw.orientation)
            assertEquals(label, beforeRaw.iso, afterRaw.iso)
            assertEquals(label, beforeRaw.baselineExposure, afterRaw.baselineExposure, 0.0)
            assertArrayEquals(label, beforeRaw.color.colorMatrix1, afterRaw.color.colorMatrix1, 0.0)
            assertArrayEquals(label, beforeRaw.color.forwardMatrix1, afterRaw.color.forwardMatrix1, 0.0)
            assertNotNull(label, afterRaw.warp)
            assertArrayEquals(label, beforeRaw.warp!!.planes[0], afterRaw.warp!!.planes[0], 0.0)
            assertArrayEquals(label, beforePixels, afterPixels)
            assertArrayEquals(label, beforeCrop, DngCrop.read(file))

            // Manually verify IFD0 and Preview SubIFD structure, tag ordering, and embedded JPEG bytes.
            val bytes = file.readBytes()
            val buf = ByteBuffer.wrap(bytes).order(order)
            val ifd0 = readIfd(bytes, buf.getInt(4), order)
            assertEquals(label, ifd0.map { it.tag }.sorted(), ifd0.map { it.tag })
            assertEquals(label, ifd0.size, ifd0.map { it.tag }.toSet().size)
            val subIfdsEntry = ifd0.first { it.tag == 330 }
            val subOffsets = if (subIfdsEntry.count == 1) {
                listOf(subIfdsEntry.u32(order).toInt())
            } else {
                val arrOff = subIfdsEntry.u32(order).toInt()
                List(subIfdsEntry.count) { buf.getInt(arrOff + it * 4) }
            }
            assertEquals(label, preExistingSubIfds.size + 1, subOffsets.size)
            assertEquals(label, preExistingSubIfds, subOffsets.dropLast(1))

            val previewIfd = readIfd(bytes, subOffsets.last(), order)
            assertEquals(label, previewIfd.map { it.tag }.sorted(), previewIfd.map { it.tag })
            val byTag = previewIfd.associateBy { it.tag }
            assertEquals(label, 1L, byTag.getValue(254).u32(order))
            assertEquals(label, 1024L, byTag.getValue(256).u32(order))
            assertEquals(label, 768L, byTag.getValue(257).u32(order))
            val bpsOff = byTag.getValue(258).u32(order).toInt()
            assertEquals(label, 3, byTag.getValue(258).count)
            assertEquals(label, listOf(8, 8, 8), List(3) { buf.getShort(bpsOff + it * 2).toInt() and 0xFFFF })
            assertEquals(label, 7, byTag.getValue(259).u16(order))
            assertEquals(label, 6, byTag.getValue(262).u16(order))
            assertEquals(label, 3, byTag.getValue(277).u16(order))
            assertEquals(label, 768L, byTag.getValue(278).u32(order))
            assertEquals(label, jpeg.size.toLong(), byTag.getValue(279).u32(order))
            assertEquals(label, 1, byTag.getValue(284).u16(order))
            assertEquals(label, 2, byTag.getValue(530).u16(order, 0))
            assertEquals(label, 2, byTag.getValue(530).u16(order, 1))
            assertEquals(label, 1, byTag.getValue(531).u16(order))

            val stripOff = byTag.getValue(273).u32(order).toInt()
            val stripLen = byTag.getValue(279).u32(order).toInt()
            assertArrayEquals(label, jpeg, bytes.copyOfRange(stripOff, stripOff + stripLen))

            // Idempotency: embedding a second time returns false and does not grow the file.
            val sizeAfterFirst = file.length()
            assertFalse(label, DngPreview.embed(file, jpeg))
            assertEquals(label, sizeAfterFirst, file.length())

            // DngCrop.zoom still rewrites DefaultCrop cleanly after embedding a preview.
            assertTrue(label, DngCrop.zoom(file, 2f))
            assertArrayEquals(label, intArrayOf(2, 2, 4, 3), DngCrop.read(file))
        }
    }

    @Test fun invalidInputsLeaveFileUntouched() {
        val dng = folder.newFile().also { DngTestWriter.write(it, DngSpec(pixels, orientation = 6)) }
        val original = dng.readBytes()
        assertFalse(DngPreview.embed(dng, byteArrayOf(1, 2, 3)))
        assertFalse(DngPreview.embed(dng, baselineJpeg(1024, 768, marker = 0xC2)))
        assertArrayEquals(original, dng.readBytes())

        val bad = folder.newFile().apply { writeText("not a tiff") }
        val badBytes = bad.readBytes()
        assertNull(DngPreview.readOrientation(bad))
        assertFalse(DngPreview.hasPreview(bad))
        assertFalse(DngPreview.embed(bad, baselineJpeg(1024, 768)))
        assertArrayEquals(badBytes, bad.readBytes())
    }

    @Test fun previewSizeCapsLongEdgeAndPreservesAspect() {
        assertEquals(1024 to 768, DngPreview.previewSize(4080, 3060))
        assertEquals(768 to 1024, DngPreview.previewSize(3060, 4080))
        assertEquals(1024 to 1024, DngPreview.previewSize(3000, 3000))
        assertEquals(400 to 300, DngPreview.previewSize(400, 300))
    }

    @Test fun withExifOrientationInsertsMinimalApp1ForAllOrientations() {
        for (includeApp0 in listOf(true, false)) {
            val base = baselineJpeg(1024, 768, subH = 2, subV = 1, includeApp0 = includeApp0)
            val expectedInsert = if (includeApp0) 8 else 2
            for (orientation in 1..8) {
                val label = "app0=$includeApp0 orientation=$orientation"
                val tagged = DngPreview.withExifOrientation(base, orientation)
                assertEquals(label, base.size + 36, tagged.size)
                assertEquals(label, 0xFF, tagged[0].toInt() and 0xFF)
                assertEquals(label, 0xD8, tagged[1].toInt() and 0xFF)
                if (includeApp0) {
                    assertArrayEquals(label, base.copyOfRange(2, 8), tagged.copyOfRange(2, 8))
                }
                val app1 = tagged.copyOfRange(expectedInsert, expectedInsert + 36)
                val buf = ByteBuffer.wrap(app1).order(ByteOrder.BIG_ENDIAN)
                assertEquals(label, 0xFFE1, buf.getShort(0).toInt() and 0xFFFF)
                assertEquals(label, 34, buf.getShort(2).toInt() and 0xFFFF)
                assertEquals(label, "Exif\u0000\u0000", String(app1, 4, 6, Charsets.US_ASCII))
                assertEquals(label, "MM", String(app1, 10, 2, Charsets.US_ASCII))
                assertEquals(label, 42, buf.getShort(12).toInt() and 0xFFFF)
                assertEquals(label, 8, buf.getInt(14))
                assertEquals(label, 1, buf.getShort(18).toInt() and 0xFFFF)
                assertEquals(label, 274, buf.getShort(20).toInt() and 0xFFFF)
                assertEquals(label, 3, buf.getShort(22).toInt() and 0xFFFF)
                assertEquals(label, 1, buf.getInt(24))
                assertEquals(label, orientation, buf.getShort(28).toInt() and 0xFFFF)
                assertEquals(label, 0, buf.getShort(30).toInt() and 0xFFFF)
                assertEquals(label, 0, buf.getInt(32))
                assertEquals(label, DngPreview.JpegInfo(1024, 768, 2, 1), DngPreview.parseJpegInfo(tagged))
            }
        }

        val taggedJpeg = DngPreview.withExifOrientation(baselineJpeg(1024, 768), 6)
        val file = folder.newFile()
        DngTestWriter.write(file, DngSpec(pixels, orientation = 6, defaultCrop = intArrayOf(0, 0, 8, 6)))
        assertTrue(DngPreview.embed(file, taggedJpeg))
        assertTrue(DngPreview.hasPreview(file))
        assertTrue(DngReader.supports(file))
        assertArrayEquals(intArrayOf(0, 0, 8, 6), DngCrop.read(file))

        val valid = baselineJpeg(1024, 768)
        assertArrayEquals(valid, DngPreview.withExifOrientation(valid, 0))
        assertArrayEquals(valid, DngPreview.withExifOrientation(valid, 9))
        val invalid = byteArrayOf(1, 2, 3, 4)
        assertArrayEquals(invalid, DngPreview.withExifOrientation(invalid, 6))
    }
}
