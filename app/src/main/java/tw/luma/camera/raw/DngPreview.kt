package tw.luma.camera.raw

import android.graphics.Bitmap
import android.graphics.Matrix
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Embeds a baseline JPEG preview SubIFD (> 512 px) into a Grain DNG in the DNG's stored sensor orientation, carrying a
 * matching minimal APP1 EXIF Orientation tag. DNG-spec readers (Lightroom, DNG SDK, macOS Preview) apply IFD0's
 * Orientation to the sensor-oriented pixels, shipping AOSP `SkRawCodec` (`SkJpegCodec`) applies the APP1 tag directly,
 * and newer Skia (after passing `defaultOrigin`) prefers the APP1 tag without double-rotating.
 */
object DngPreview {
    const val MAX_PREVIEW_EDGE = 1024
    private const val THUMBNAIL_MAX_EDGE = 512
    private const val JPEG_QUALITY = 85

    private const val TAG_NEW_SUBFILE_TYPE = 254
    private const val TAG_IMAGE_WIDTH = 256
    private const val TAG_IMAGE_LENGTH = 257
    private const val TAG_BITS_PER_SAMPLE = 258
    private const val TAG_COMPRESSION = 259
    private const val TAG_PHOTOMETRIC = 262
    private const val TAG_STRIP_OFFSETS = 273
    private const val TAG_ORIENTATION = 274
    private const val TAG_SAMPLES_PER_PIXEL = 277
    private const val TAG_ROWS_PER_STRIP = 278
    private const val TAG_STRIP_BYTE_COUNTS = 279
    private const val TAG_PLANAR_CONFIG = 284
    private const val TAG_SUB_IFDS = 330
    private const val TAG_YCBCR_SUB_SAMPLING = 530
    private const val TAG_YCBCR_POSITIONING = 531

    private const val TYPE_SHORT = 3
    private const val TYPE_LONG = 4
    private const val TYPE_IFD = 13

    private const val MAX_TIFF_OFFSET = 0xFFFF_FFFFL

    internal data class JpegInfo(val width: Int, val height: Int, val subSamplingH: Int, val subSamplingV: Int)

    private data class RawEntry(val tag: Int, val type: Int, val count: Int, val rawValue: ByteArray)

    private class Header(val order: ByteOrder, val ifd0Offset: Long)

    private class Ifd(val entries: List<RawEntry>, val nextIfdOffset: Long)

    /**
     * Parses baseline SOF0 (`0xFFC0`) dimensions and Y component chroma subsampling from [jpeg].
     * Rejects non-baseline (e.g. progressive `0xFFC2`) streams because `piex::GetJpegDimensions` only scans for SOF0.
     */
    internal fun parseJpegInfo(jpeg: ByteArray): JpegInfo? {
        if (jpeg.size < 4 || (jpeg[0].toInt() and 0xFF) != 0xFF || (jpeg[1].toInt() and 0xFF) != 0xD8) return null
        var offset = 2
        while (offset + 1 < jpeg.size) {
            if ((jpeg[offset].toInt() and 0xFF) != 0xFF) return null
            // Skip fill bytes (0xFF padding).
            while (offset < jpeg.size && (jpeg[offset].toInt() and 0xFF) == 0xFF) offset++
            if (offset >= jpeg.size) return null
            val marker = jpeg[offset].toInt() and 0xFF
            offset++
            if (marker == 0x00 || marker == 0x01 || marker in 0xD0..0xD7) continue
            if (marker == 0xD9 || marker == 0xDA || marker == 0xC2) return null
            if (offset + 2 > jpeg.size) return null
            val length = u16be(jpeg, offset)
            if (length < 2 || offset + length > jpeg.size) return null
            if (marker == 0xC0) {
                if (length < 8) return null
                val height = u16be(jpeg, offset + 3)
                val width = u16be(jpeg, offset + 5)
                val components = jpeg[offset + 7].toInt() and 0xFF
                if (width <= 0 || height <= 0 || components <= 0) return null
                var subH = 2
                var subV = 2
                if (components == 3 && length >= 11) {
                    val sampling = jpeg[offset + 9].toInt() and 0xFF
                    val h = (sampling ushr 4) and 0xF
                    val v = sampling and 0xF
                    if (h in 1..4 && v in 1..4) {
                        subH = h
                        subV = v
                    }
                }
                return JpegInfo(width, height, subH, subV)
            }
            offset += length
        }
        return null
    }

    /**
     * Exact inverse of ExifInterface's forward transform (`stored -> upright` is `postScale(-1, 1)` when flipped, then
     * `postRotate(rot)`). Apply `postRotate(rotateDegrees)` first, then `if (flipX) postScale(-1f, 1f)` to turn an
     * upright bitmap back into the DNG's stored sensor orientation.
     */
    internal fun inverseOrientation(orientation: Int): Pair<Int, Boolean> = when (orientation) {
        2 -> 0 to true
        3 -> 180 to false
        4 -> 180 to true
        5 -> 90 to true
        6 -> 270 to false
        7 -> 270 to true
        8 -> 90 to false
        else -> 0 to false
    }

    /** Target preview dimensions with the long edge capped at [maxEdge], keeping aspect ratio. */
    internal fun previewSize(width: Int, height: Int, maxEdge: Int = MAX_PREVIEW_EDGE): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return 0 to 0
        val longest = max(width, height)
        if (longest <= maxEdge) return width to height
        val scale = maxEdge.toDouble() / longest
        return (width * scale).roundToInt().coerceAtLeast(1) to (height * scale).roundToInt().coerceAtLeast(1)
    }

    /** Reads IFD0 tag 274 (Orientation) from [dng]; returns 1 if absent, or null if not a valid TIFF. */
    fun readOrientation(dng: File): Int? = runCatching {
        RandomAccessFile(dng, "r").use { raf ->
            val header = readHeader(raf) ?: return null
            val ifd0 = readIfd(raf, header.ifd0Offset, header.order) ?: return null
            val entry = ifd0.entries.firstOrNull { it.tag == TAG_ORIENTATION } ?: return 1
            if (entry.type != TYPE_SHORT || entry.count < 1) return 1
            readShortValue(entry.rawValue, 0, header.order)
        }
    }.getOrNull()

    /** True when [dng] already lists a JPEG preview SubIFD larger than 512 px on its long edge. */
    fun hasPreview(dng: File): Boolean = runCatching {
        RandomAccessFile(dng, "r").use { raf ->
            val header = readHeader(raf) ?: return false
            val ifd0 = readIfd(raf, header.ifd0Offset, header.order) ?: return false
            hasPreviewSubIfd(raf, header.order, ifd0)
        }
    }.getOrDefault(false)

    /**
     * Appends a clean baseline JPEG preview SubIFD to [dng] and atomically swaps the TIFF header's IFD0 offset last.
     * Idempotent: returns false without modifying the file if a preview SubIFD already exists or inputs are invalid.
     */
    fun embed(dng: File, jpegBytes: ByteArray): Boolean {
        val jpegInfo = parseJpegInfo(jpegBytes) ?: return false
        return runCatching {
            RandomAccessFile(dng, "rw").use { raf ->
                val header = readHeader(raf) ?: return false
                val ifd0 = readIfd(raf, header.ifd0Offset, header.order) ?: return false
                if (hasPreviewSubIfd(raf, header.order, ifd0)) return false

                val existingSubIfds = readSubIfdOffsets(raf, header.order, ifd0)
                val fileLen = raf.length()
                if (fileLen < 8L || fileLen + jpegBytes.size.toLong() + 4096L > MAX_TIFF_OFFSET) return false

                val start = align4(fileLen)
                val jpegOffset = start
                val bitsPerSampleOffset = align4(jpegOffset + jpegBytes.size.toLong())
                val previewIfdOffset = align4(bitsPerSampleOffset + 6L)

                val previewEntries = listOf(
                    longEntry(TAG_NEW_SUBFILE_TYPE, 1L, header.order),
                    longEntry(TAG_IMAGE_WIDTH, jpegInfo.width.toLong(), header.order),
                    longEntry(TAG_IMAGE_LENGTH, jpegInfo.height.toLong(), header.order),
                    RawEntry(TAG_BITS_PER_SAMPLE, TYPE_SHORT, 3, uint32Bytes(bitsPerSampleOffset, header.order)),
                    shortEntry(TAG_COMPRESSION, 7, header.order),
                    shortEntry(TAG_PHOTOMETRIC, 6, header.order),
                    longEntry(TAG_STRIP_OFFSETS, jpegOffset, header.order),
                    shortEntry(TAG_SAMPLES_PER_PIXEL, 3, header.order),
                    longEntry(TAG_ROWS_PER_STRIP, jpegInfo.height.toLong(), header.order),
                    longEntry(TAG_STRIP_BYTE_COUNTS, jpegBytes.size.toLong(), header.order),
                    shortEntry(TAG_PLANAR_CONFIG, 1, header.order),
                    short2Entry(TAG_YCBCR_SUB_SAMPLING, jpegInfo.subSamplingH, jpegInfo.subSamplingV, header.order),
                    shortEntry(TAG_YCBCR_POSITIONING, 1, header.order),
                ).sortedBy { it.tag }

                val previewIfdEnd = previewIfdOffset + 2L + 12L * previewEntries.size + 4L
                val allSubIfds = existingSubIfds + previewIfdOffset
                val subIfdArrayOffset = align4(previewIfdEnd)
                val subIfdsEntry = if (allSubIfds.size == 1) {
                    longEntry(TAG_SUB_IFDS, previewIfdOffset, header.order)
                } else {
                    RawEntry(TAG_SUB_IFDS, TYPE_LONG, allSubIfds.size, uint32Bytes(subIfdArrayOffset, header.order))
                }
                val afterSubIfds = if (allSubIfds.size == 1) previewIfdEnd else subIfdArrayOffset + 4L * allSubIfds.size
                val newIfd0Offset = align4(afterSubIfds)
                val newIfd0Entries = (ifd0.entries.filterNot { it.tag == TAG_SUB_IFDS } + subIfdsEntry).sortedBy { it.tag }
                val totalEnd = newIfd0Offset + 2L + 12L * newIfd0Entries.size + 4L
                if (totalEnd > MAX_TIFF_OFFSET) return false

                val appendSize = (totalEnd - fileLen).toInt()
                val buf = ByteBuffer.allocate(appendSize).order(header.order)
                fun seek(absOffset: Long) { buf.position((absOffset - fileLen).toInt()) }

                seek(jpegOffset)
                buf.put(jpegBytes)

                seek(bitsPerSampleOffset)
                buf.putShort(8).putShort(8).putShort(8)

                seek(previewIfdOffset)
                writeIfd(buf, previewEntries, nextIfdOffset = 0L)

                if (allSubIfds.size > 1) {
                    seek(subIfdArrayOffset)
                    for (sub in allSubIfds) buf.putInt(sub.toInt())
                }

                seek(newIfd0Offset)
                writeIfd(buf, newIfd0Entries, nextIfdOffset = ifd0.nextIfdOffset)

                raf.seek(fileLen)
                raf.write(buf.array())
                // Swap IFD0 pointer last so a crash mid-append leaves the original DNG valid.
                raf.seek(4L)
                raf.write(uint32Bytes(newIfd0Offset, header.order))
                true
            }
        }.getOrDefault(false)
    }

    /**
     * Inserts a minimal 36-byte APP1 EXIF segment carrying only IFD0 Orientation ([orientation]) into [jpeg] right
     * after SOI (or after a leading JFIF APP0 segment if present). Returns [jpeg] unchanged for invalid inputs.
     */
    internal fun withExifOrientation(jpeg: ByteArray, orientation: Int): ByteArray {
        if (orientation !in 1..8 || jpeg.size < 4 ||
            (jpeg[0].toInt() and 0xFF) != 0xFF || (jpeg[1].toInt() and 0xFF) != 0xD8
        ) return jpeg
        var insertAt = 2
        if (jpeg.size >= 6 && (jpeg[2].toInt() and 0xFF) == 0xFF && (jpeg[3].toInt() and 0xFF) == 0xE0) {
            val app0Len = u16be(jpeg, 4)
            if (app0Len >= 2 && 4 + app0Len <= jpeg.size) insertAt = 4 + app0Len
        }
        val app1 = byteArrayOf(
            0xFF.toByte(), 0xE1.toByte(), 0x00, 0x22,
            'E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0x00, 0x00,
            'M'.code.toByte(), 'M'.code.toByte(), 0x00, 0x2A, 0x00, 0x00, 0x00, 0x08,
            0x00, 0x01,
            0x01, 0x12, 0x00, 0x03, 0x00, 0x00, 0x00, 0x01, 0x00, orientation.toByte(), 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00,
        )
        return ByteArray(jpeg.size + app1.size).also { out ->
            System.arraycopy(jpeg, 0, out, 0, insertAt)
            System.arraycopy(app1, 0, out, insertAt, app1.size)
            System.arraycopy(jpeg, insertAt, out, insertAt + app1.size, jpeg.size - insertAt)
        }
    }

    /**
     * Scales [upright] to at most [MAX_PREVIEW_EDGE], turns it back into [dng]'s stored sensor orientation, encodes a
     * baseline JPEG with a matching minimal APP1 EXIF Orientation tag, and embeds it as a DNG Preview SubIFD. Never
     * recycles [upright].
     */
    fun embedFromUpright(dng: File, upright: Bitmap): Boolean {
        if (hasPreview(dng)) return false
        val orientation = readOrientation(dng) ?: return false
        val (targetW, targetH) = previewSize(upright.width, upright.height)
        if (targetW <= 0 || targetH <= 0) return false

        var scaled: Bitmap? = null
        var stored: Bitmap? = null
        return try {
            scaled = if (targetW != upright.width || targetH != upright.height) {
                Bitmap.createScaledBitmap(upright, targetW, targetH, true)
            } else upright
            val (rotateDegrees, flipX) = inverseOrientation(orientation)
            stored = if (rotateDegrees != 0 || flipX) {
                val matrix = Matrix().apply {
                    if (rotateDegrees != 0) postRotate(rotateDegrees.toFloat())
                    if (flipX) postScale(-1f, 1f)
                }
                Bitmap.createBitmap(scaled, 0, 0, scaled.width, scaled.height, matrix, true)
            } else scaled
            val out = ByteArrayOutputStream()
            if (!stored.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) return false
            embed(dng, withExifOrientation(out.toByteArray(), orientation))
        } finally {
            if (stored != null && stored !== scaled && stored !== upright) stored.recycle()
            if (scaled != null && scaled !== upright) scaled.recycle()
        }
    }

    private fun readHeader(raf: RandomAccessFile): Header? {
        if (raf.length() < 8L) return null
        val bytes = ByteArray(8)
        raf.seek(0L)
        raf.readFully(bytes)
        val order = when {
            bytes[0] == 0x49.toByte() && bytes[1] == 0x49.toByte() -> ByteOrder.LITTLE_ENDIAN
            bytes[0] == 0x4D.toByte() && bytes[1] == 0x4D.toByte() -> ByteOrder.BIG_ENDIAN
            else -> return null
        }
        val buf = ByteBuffer.wrap(bytes).order(order)
        if ((buf.getShort(2).toInt() and 0xFFFF) != 42) return null
        val ifd0Offset = buf.getInt(4).toLong() and 0xFFFF_FFFFL
        if (ifd0Offset < 8L || ifd0Offset + 2L > raf.length()) return null
        return Header(order, ifd0Offset)
    }

    private fun readIfd(raf: RandomAccessFile, offset: Long, order: ByteOrder): Ifd? {
        val len = raf.length()
        if (offset < 8L || offset + 2L > len) return null
        raf.seek(offset)
        val countBytes = ByteArray(2)
        raf.readFully(countBytes)
        val count = ByteBuffer.wrap(countBytes).order(order).getShort(0).toInt() and 0xFFFF
        val tableBytes = count.toLong() * 12L + 4L
        if (offset + 2L + tableBytes > len) return null
        val raw = ByteArray(tableBytes.toInt())
        raf.readFully(raw)
        val buf = ByteBuffer.wrap(raw).order(order)
        val entries = ArrayList<RawEntry>(count)
        for (i in 0 until count) {
            val at = i * 12
            val tag = buf.getShort(at).toInt() and 0xFFFF
            val type = buf.getShort(at + 2).toInt() and 0xFFFF
            val n = buf.getInt(at + 4)
            val value = raw.copyOfRange(at + 8, at + 12)
            entries += RawEntry(tag, type, n, value)
        }
        val next = buf.getInt(count * 12).toLong() and 0xFFFF_FFFFL
        return Ifd(entries, next)
    }

    private fun readSubIfdOffsets(raf: RandomAccessFile, order: ByteOrder, ifd0: Ifd): List<Long> {
        val entry = ifd0.entries.firstOrNull { it.tag == TAG_SUB_IFDS } ?: return emptyList()
        if ((entry.type != TYPE_LONG && entry.type != TYPE_IFD) || entry.count <= 0) return emptyList()
        if (entry.count == 1) return listOf(readUint32(entry.rawValue, 0, order))
        val arrayOffset = readUint32(entry.rawValue, 0, order)
        val byteCount = entry.count.toLong() * 4L
        if (arrayOffset < 8L || arrayOffset + byteCount > raf.length()) return emptyList()
        val data = ByteArray(byteCount.toInt())
        raf.seek(arrayOffset)
        raf.readFully(data)
        val buf = ByteBuffer.wrap(data).order(order)
        return List(entry.count) { i -> buf.getInt(i * 4).toLong() and 0xFFFF_FFFFL }
    }

    private fun hasPreviewSubIfd(raf: RandomAccessFile, order: ByteOrder, ifd0: Ifd): Boolean {
        for (subOffset in readSubIfdOffsets(raf, order, ifd0)) {
            val sub = readIfd(raf, subOffset, order) ?: continue
            val subType = sub.entries.firstOrNull { it.tag == TAG_NEW_SUBFILE_TYPE }?.let { readNumber(it, order) }
            val compression = sub.entries.firstOrNull { it.tag == TAG_COMPRESSION }?.let { readNumber(it, order) }
            val width = sub.entries.firstOrNull { it.tag == TAG_IMAGE_WIDTH }?.let { readNumber(it, order) } ?: 0L
            val height = sub.entries.firstOrNull { it.tag == TAG_IMAGE_LENGTH }?.let { readNumber(it, order) } ?: 0L
            if (subType == 1L && (compression == 6L || compression == 7L) && max(width, height) > THUMBNAIL_MAX_EDGE) {
                return true
            }
        }
        return false
    }

    private fun readNumber(entry: RawEntry, order: ByteOrder): Long? = when (entry.type) {
        TYPE_SHORT -> if (entry.count >= 1) readShortValue(entry.rawValue, 0, order).toLong() else null
        TYPE_LONG, TYPE_IFD -> if (entry.count >= 1) readUint32(entry.rawValue, 0, order) else null
        else -> null
    }

    private fun writeIfd(buf: ByteBuffer, entries: List<RawEntry>, nextIfdOffset: Long) {
        buf.putShort(entries.size.toShort())
        for (entry in entries) {
            buf.putShort(entry.tag.toShort())
            buf.putShort(entry.type.toShort())
            buf.putInt(entry.count)
            buf.put(entry.rawValue)
        }
        buf.putInt(nextIfdOffset.toInt())
    }

    /** TIFF inline single SHORT: left-justified in bytes 0..1 for both LE and BE. */
    private fun shortEntry(tag: Int, value: Int, order: ByteOrder): RawEntry {
        val bytes = ByteArray(4)
        ByteBuffer.wrap(bytes).order(order).putShort(0, value.toShort())
        return RawEntry(tag, TYPE_SHORT, 1, bytes)
    }

    private fun short2Entry(tag: Int, first: Int, second: Int, order: ByteOrder): RawEntry {
        val bytes = ByteArray(4)
        ByteBuffer.wrap(bytes).order(order).putShort(0, first.toShort()).putShort(2, second.toShort())
        return RawEntry(tag, TYPE_SHORT, 2, bytes)
    }

    private fun longEntry(tag: Int, value: Long, order: ByteOrder): RawEntry =
        RawEntry(tag, TYPE_LONG, 1, uint32Bytes(value, order))

    private fun uint32Bytes(value: Long, order: ByteOrder): ByteArray {
        val bytes = ByteArray(4)
        ByteBuffer.wrap(bytes).order(order).putInt(0, value.toInt())
        return bytes
    }

    private fun readShortValue(bytes: ByteArray, offset: Int, order: ByteOrder): Int =
        ByteBuffer.wrap(bytes).order(order).getShort(offset).toInt() and 0xFFFF

    private fun readUint32(bytes: ByteArray, offset: Int, order: ByteOrder): Long =
        ByteBuffer.wrap(bytes).order(order).getInt(offset).toLong() and 0xFFFF_FFFFL

    private fun u16be(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)

    private fun align4(offset: Long): Long = (offset + 3L) and 3L.inv()
}
