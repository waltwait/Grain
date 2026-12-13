package tw.luma.camera.raw

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.roundToInt

/**
 * The DNG DefaultCrop (origin x, y and size width, height, in the stored image from its ActiveArea corner), which
 * editors such as Lightroom and Grain's own developer show as the photo's frame. A digitally zoomed RAW keeps the
 * whole sensor, so its crop is narrowed to the zoomed middle instead.
 */
object DngCrop {
    private const val ORIGIN = 50719
    private const val SIZE = 50720
    private const val SUB_IFDS = 330

    /**
     * Narrows the crop of the DNG in [file] to its middle 1/[zoom], rewriting the two tags in place. False when the file
     * has no such tags to rewrite (CameraX's DngCreator writes both), which leaves it whole.
     */
    fun zoom(file: File, zoom: Float): Boolean {
        require(zoom >= 1f) { "zoom $zoom" }
        return map(file, write = true) { tags ->
            val (origin, size) = tags ?: return@map false
            val (x, y) = origin.values()
            val (w, h) = size.values()
            val width = (w / zoom).roundToInt()
            val height = (h / zoom).roundToInt()
            origin.write(doubleArrayOf(x + ((w - width) / 2.0).roundToInt(), y + ((h - height) / 2.0).roundToInt()))
            size.write(doubleArrayOf(width.toDouble(), height.toDouble()))
            true
        }
    }

    /** The crop as origin x, y and width, height; null when the file names none. */
    fun read(file: File): IntArray? = map(file, write = false) { tags ->
        tags?.let { (origin, size) -> (origin.values() + size.values()).map { it.roundToInt() }.toIntArray() }
    }

    /** A two-number SHORT, LONG or RATIONAL tag, read and written where it lies in the file. */
    private class Pair2(val buffer: ByteBuffer, val type: Int, val offset: Int) {
        fun values(): DoubleArray = DoubleArray(2) { i ->
            when (type) {
                3 -> (buffer.getShort(offset + 2 * i).toInt() and 0xFFFF).toDouble()
                4 -> (buffer.getInt(offset + 4 * i).toLong() and 0xFFFFFFFFL).toDouble()
                else -> (buffer.getInt(offset + 8 * i).toLong() and 0xFFFFFFFFL).toDouble() /
                    (buffer.getInt(offset + 8 * i + 4).toLong() and 0xFFFFFFFFL).coerceAtLeast(1).toDouble()
            }
        }

        fun write(numbers: DoubleArray) = numbers.forEachIndexed { i, n ->
            when (type) {
                3 -> buffer.putShort(offset + 2 * i, n.roundToInt().coerceIn(0, 0xFFFF).toShort())
                4 -> buffer.putInt(offset + 4 * i, n.roundToInt())
                else -> { buffer.putInt(offset + 8 * i, n.roundToInt()); buffer.putInt(offset + 8 * i + 4, 1) }
            }
        }
    }

    private class Entry(val type: Int, val count: Int, val offset: Int)

    private fun size(type: Int) = when (type) { 3 -> 2; 4 -> 4; 5 -> 8; else -> 1 }

    /** Finds the two tags, in a raw sub-image before IFD0 as DngCreator and the DNG spec may place them, for [block]. */
    private fun <T> map(file: File, write: Boolean, block: (Pair<Pair2, Pair2>?) -> T): T =
        RandomAccessFile(file, if (write) "rw" else "r").use { f ->
            if (f.length() < 8) throw UnsupportedDngException("not a TIFF file")
            val buffer = f.channel.map(if (write) FileChannel.MapMode.READ_WRITE else FileChannel.MapMode.READ_ONLY, 0, f.length())
            buffer.order(when (buffer.getShort(0).toInt()) {
                0x4949 -> ByteOrder.LITTLE_ENDIAN
                0x4D4D -> ByteOrder.BIG_ENDIAN
                else -> throw UnsupportedDngException("not a TIFF file")
            })
            if (buffer.getShort(2).toInt() != 42) throw UnsupportedDngException("not a TIFF file")
            fun ifd(at: Int): Map<Int, Entry> {
                if (at <= 0 || at + 2 > buffer.limit()) throw UnsupportedDngException("bad IFD offset")
                val count = buffer.getShort(at).toInt() and 0xFFFF
                return (0 until count).associate { i ->
                    val entry = at + 2 + 12 * i
                    val type = buffer.getShort(entry + 2).toInt() and 0xFFFF
                    val n = buffer.getInt(entry + 4)
                    val offset = if (size(type).toLong() * n <= 4) entry + 8 else buffer.getInt(entry + 8)
                    (buffer.getShort(entry).toInt() and 0xFFFF) to Entry(type, n, offset)
                }
            }
            fun Map<Int, Entry>.pair(tag: Int): Pair2? = this[tag]
                ?.takeIf { it.type in 3..5 && it.count == 2 && it.offset >= 0 && it.offset + 2 * size(it.type) <= buffer.limit() }
                ?.let { Pair2(buffer, it.type, it.offset) }
            val ifd0 = ifd(buffer.getInt(4))
            val subs = ifd0[SUB_IFDS]?.takeIf { it.type == 4 || it.type == 13 }
                ?.let { s -> (0 until s.count).map { ifd(buffer.getInt(s.offset + 4 * it)) } }.orEmpty()
            val found = (subs + ifd0).firstNotNullOfOrNull { tags ->
                val origin = tags.pair(ORIGIN)
                val size = tags.pair(SIZE)
                if (origin != null && size != null) origin to size else null
            }
            block(found).also { if (write) buffer.force() }
        }
}
