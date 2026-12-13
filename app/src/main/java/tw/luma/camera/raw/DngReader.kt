package tw.luma.camera.raw

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer
import java.nio.channels.FileChannel

/** The 2×2 colour filter layout, named by its top row then bottom row. */
enum class CfaPattern(private val colors: IntArray) {
    RGGB(intArrayOf(0, 1, 1, 2)), GRBG(intArrayOf(1, 0, 2, 1)), GBRG(intArrayOf(1, 2, 0, 1)), BGGR(intArrayOf(2, 1, 1, 0));

    /** 0 = R, 1 = G, 2 = B */
    fun colorAt(x: Int, y: Int): Int = colors[(y and 1) * 2 + (x and 1)]

    internal companion object {
        fun of(bytes: ByteArray): CfaPattern? = entries.firstOrNull { p -> p.colors.indices.all { p.colors[it] == bytes[it].toInt() } }
    }
}

/** DNG opcode WarpRectilinear: lens distortion as radial (kr0–kr3) and tangential (kt0, kt1) terms around a centre given in 0..1. */
class WarpRectilinear(val planes: List<DoubleArray>, val centerX: Double, val centerY: Double)

/** The DNG colour tags; every matrix is 3×3, row-major. */
class DngColor(
    val colorMatrix1: DoubleArray,
    val colorMatrix2: DoubleArray?,
    val cameraCalibration1: DoubleArray?,
    val cameraCalibration2: DoubleArray?,
    val forwardMatrix1: DoubleArray,
    val forwardMatrix2: DoubleArray?,
    val illuminant1: Int?,
    val illuminant2: Int?,
    val asShotNeutral: DoubleArray?,
)

/** A Bayer DNG's sensor data and what is needed to develop it. */
class DngRaw(
    val width: Int,
    val height: Int,
    val cfa: CfaPattern,
    /** Black level per 2×2 site, indexed [y % 2 * 2 + x % 2]. */
    val blackLevel: FloatArray,
    val whiteLevel: Int,
    val color: DngColor,
    val baselineExposure: Double,
    val noiseProfile: DoubleArray?,
    val orientation: Int,
    val iso: Int?,
    val warp: WarpRectilinear?,
    /** Direct, native order, row-major, unsigned 16-bit. */
    val pixels: ShortBuffer,
    /** The DefaultCrop as left, top, right, bottom fractions of the stored image; null shows all of it. */
    val crop: FloatArray? = null,
) {
    /** The same photo without its sensor values, for keeping once they are on the GPU. */
    fun withoutPixels() = DngRaw(width, height, cfa, blackLevel, whiteLevel, color, baselineExposure, noiseProfile, orientation, iso,
        warp, ByteBuffer.allocateDirect(0).asShortBuffer(), crop)
}

class UnsupportedDngException(message: String) : IOException(message)

/**
 * A minimal TIFF/DNG reader for the uncompressed 16-bit Bayer files CameraX writes. Anything else (compressed, already
 * demosaiced LinearRaw, no ForwardMatrix) is refused, and such files open as ordinary photos instead.
 */
object DngReader {
    fun read(file: File): DngRaw = open(file) { buffer -> parse(buffer, loadPixels = true)!! }

    /** Header and tags only: true for an uncompressed 16-bit CFA DNG with a ForwardMatrix1. */
    fun supports(file: File): Boolean = runCatching { open(file) { parse(it, loadPixels = false) } }.isSuccess

    private fun <T> open(file: File, block: (ByteBuffer) -> T): T = RandomAccessFile(file, "r").use { f ->
        if (f.length() < 8) throw UnsupportedDngException("not a TIFF file")
        block(f.channel.map(FileChannel.MapMode.READ_ONLY, 0, f.length()))
    }

    private class Entry(val type: Int, val count: Int, val valueOffset: Int)

    private class Ifd(val tags: Map<Int, Entry>)

    private fun typeSize(type: Int) = when (type) {
        1, 2, 6, 7 -> 1
        3, 8 -> 2
        4, 9, 11, 13 -> 4
        5, 10, 12 -> 8
        else -> throw UnsupportedDngException("unknown TIFF type $type")
    }

    private fun parse(buffer: ByteBuffer, loadPixels: Boolean): DngRaw? {
        val order = when (buffer.getShort(0).toInt()) {
            0x4949 -> ByteOrder.LITTLE_ENDIAN
            0x4D4D -> ByteOrder.BIG_ENDIAN
            else -> throw UnsupportedDngException("not a TIFF file")
        }
        buffer.order(order)
        if (buffer.getShort(2).toInt() != 42) throw UnsupportedDngException("not a TIFF file")

        fun ifdAt(offset: Int): Ifd {
            if (offset <= 0 || offset + 2 > buffer.limit()) throw UnsupportedDngException("bad IFD offset")
            val count = buffer.getShort(offset).toInt() and 0xFFFF
            val tags = HashMap<Int, Entry>(count)
            for (i in 0 until count) {
                val at = offset + 2 + 12 * i
                val type = buffer.getShort(at + 2).toInt() and 0xFFFF
                val n = buffer.getInt(at + 4)
                val size = typeSize(type).toLong() * n
                val valueOffset = if (size <= 4) at + 8 else buffer.getInt(at + 8)
                if (n < 0 || valueOffset < 0 || valueOffset + size > buffer.limit()) throw UnsupportedDngException("bad tag ${buffer.getShort(at).toInt() and 0xFFFF}")
                tags[buffer.getShort(at).toInt() and 0xFFFF] = Entry(type, n, valueOffset)
            }
            return Ifd(tags)
        }

        fun numbers(e: Entry?): DoubleArray? = e?.let {
            DoubleArray(it.count) { i ->
                val p = it.valueOffset + i * typeSize(it.type)
                when (it.type) {
                    1, 7 -> (buffer.get(p).toInt() and 0xFF).toDouble()
                    6 -> buffer.get(p).toDouble()
                    3 -> (buffer.getShort(p).toInt() and 0xFFFF).toDouble()
                    8 -> buffer.getShort(p).toDouble()
                    4, 13 -> (buffer.getInt(p).toLong() and 0xFFFFFFFFL).toDouble()
                    9 -> buffer.getInt(p).toDouble()
                    5 -> (buffer.getInt(p).toLong() and 0xFFFFFFFFL).toDouble() / (buffer.getInt(p + 4).toLong() and 0xFFFFFFFFL).toDouble()
                    10 -> buffer.getInt(p).toDouble() / buffer.getInt(p + 4).toDouble()
                    11 -> buffer.getFloat(p).toDouble()
                    12 -> buffer.getDouble(p)
                    else -> throw UnsupportedDngException("tag type ${it.type} is not a number")
                }
            }
        }

        fun bytes(e: Entry?): ByteArray? = e?.let { ByteArray(it.count * typeSize(it.type)) { i -> buffer.get(it.valueOffset + i) } }

        val ifd0 = ifdAt(buffer.getInt(4))
        val subs = numbers(ifd0.tags[330])?.map { ifdAt(it.toInt()) }.orEmpty()
        fun Ifd.int(tag: Int, default: Int? = null): Int? = numbers(tags[tag])?.firstOrNull()?.toInt() ?: default
        val raw = (listOf(ifd0) + subs).firstOrNull { it.int(254, 0) == 0 } ?: throw UnsupportedDngException("no main image")
        // Colour and camera tags live in IFD0, sensor tags in the raw IFD; look in the raw IFD first.
        fun tag(id: Int): Entry? = raw.tags[id] ?: ifd0.tags[id]
        fun matrix(id: Int): DoubleArray? = numbers(tag(id))?.also { if (it.size != 9) throw UnsupportedDngException("tag $id is not 3×3") }

        if (raw.int(262) != 32803) throw UnsupportedDngException("not a colour filter array image")
        if (raw.int(259, 1) != 1) throw UnsupportedDngException("compressed DNG")
        if (raw.int(277, 1) != 1 || numbers(raw.tags[258])?.all { it == 16.0 } != true) throw UnsupportedDngException("not 16-bit samples")
        if (raw.tags.containsKey(322)) throw UnsupportedDngException("tiled DNG")
        val forward1 = matrix(50964) ?: throw UnsupportedDngException("no ForwardMatrix1")
        val colorMatrix1 = matrix(50721) ?: throw UnsupportedDngException("no ColorMatrix1")
        val repeat = numbers(tag(33421))?.map { it.toInt() }
        if (repeat != null && repeat != listOf(2, 2)) throw UnsupportedDngException("CFA repeat is not 2×2")
        val cfa = bytes(tag(33422))?.takeIf { it.size == 4 }?.let { CfaPattern.of(it) } ?: throw UnsupportedDngException("unsupported CFA pattern")

        val fullWidth = raw.int(256) ?: throw UnsupportedDngException("no width")
        val fullHeight = raw.int(257) ?: throw UnsupportedDngException("no height")
        // ActiveArea is top, left, bottom, right; the CFA and black level patterns start at its top-left corner.
        val area = numbers(tag(50829))?.map { it.toInt() }?.takeIf { it.size == 4 } ?: listOf(0, 0, fullHeight, fullWidth)
        val (top, left) = area[0] to area[1]
        val width = area[3] - area[1]
        val height = area[2] - area[0]
        if (width <= 0 || height <= 0 || area[2] > fullHeight || area[3] > fullWidth) throw UnsupportedDngException("bad image size")

        val blackRepeat = numbers(tag(50713))?.map { it.toInt() }?.takeIf { it.size == 2 && it[0] in 1..2 && it[1] in 1..2 } ?: listOf(1, 1)
        val blackValues = numbers(tag(50714)) ?: doubleArrayOf(0.0)
        if (blackValues.size < blackRepeat[0] * blackRepeat[1]) throw UnsupportedDngException("short BlackLevel")
        val black = FloatArray(4) { site -> blackValues[((site shr 1) % blackRepeat[0]) * blackRepeat[1] + (site and 1) % blackRepeat[1]].toFloat() }
        val white = numbers(tag(50717))?.firstOrNull()?.toInt() ?: 65535

        val color = DngColor(
            colorMatrix1 = colorMatrix1, colorMatrix2 = matrix(50722),
            cameraCalibration1 = matrix(50723), cameraCalibration2 = matrix(50724),
            forwardMatrix1 = forward1, forwardMatrix2 = matrix(50965),
            illuminant1 = numbers(tag(50778))?.firstOrNull()?.toInt(), illuminant2 = numbers(tag(50779))?.firstOrNull()?.toInt(),
            asShotNeutral = numbers(tag(50728))?.takeIf { it.size == 3 },
        )
        val exif = numbers(ifd0.tags[34665])?.firstOrNull()?.let { runCatching { ifdAt(it.toInt()) }.getOrNull() }
        val iso = numbers(tag(34855) ?: exif?.tags?.get(34855))?.firstOrNull()?.toInt()
        val warp = bytes(tag(51022))?.let { warpOf(it) }
        // DefaultCrop origin and size, from the ActiveArea corner; a zoomed RAW's is its zoomed middle (DngCrop).
        val cropOrigin = numbers(tag(50719))?.takeIf { it.size == 2 }
        val cropSize = numbers(tag(50720))?.takeIf { it.size == 2 && it[0] > 0 && it[1] > 0 }
        val crop = if (cropOrigin == null || cropSize == null) null else floatArrayOf(
            (cropOrigin[0] / width).toFloat(), (cropOrigin[1] / height).toFloat(),
            ((cropOrigin[0] + cropSize[0]) / width).toFloat(), ((cropOrigin[1] + cropSize[1]) / height).toFloat(),
        ).map { it.coerceIn(0f, 1f) }.toFloatArray().takeIf { it[2] > it[0] && it[3] > it[1] }

        if (!loadPixels) return null
        val strips = numbers(raw.tags[273]) ?: throw UnsupportedDngException("no image data")
        val rowsPerStrip = raw.int(278, fullHeight)!!.coerceAtLeast(1)
        val rowBytes = fullWidth * 2
        val pixels = ByteBuffer.allocateDirect(width * height * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
        for (y in 0 until height) {
            val row = top + y
            val start = strips.getOrNull(row / rowsPerStrip)?.toLong()?.plus((row % rowsPerStrip).toLong() * rowBytes + left * 2L)
                ?: throw UnsupportedDngException("missing strip")
            if (start + width * 2L > buffer.limit()) throw UnsupportedDngException("truncated image data")
            buffer.position(start.toInt())
            val source = buffer.slice().order(order).asShortBuffer()
            source.limit(width)
            pixels.put(source)
        }
        pixels.flip()
        return DngRaw(width, height, cfa, black, white, color,
            baselineExposure = numbers(tag(50730))?.firstOrNull() ?: 0.0,
            noiseProfile = numbers(tag(51041)),
            orientation = numbers(ifd0.tags[274] ?: raw.tags[274])?.firstOrNull()?.toInt() ?: 1,
            iso = iso, warp = warp, pixels = pixels, crop = crop)
    }

    /** Opcode lists are always big-endian. Only WarpRectilinear (id 1) is read; other opcodes are skipped by their length. */
    private fun warpOf(list: ByteArray): WarpRectilinear? {
        val b = ByteBuffer.wrap(list).order(ByteOrder.BIG_ENDIAN)
        if (b.remaining() < 4) return null
        repeat(b.int) {
            if (b.remaining() < 16) return null
            val id = b.int
            b.int; b.int // DNG version, flags
            val size = b.int
            if (size < 0 || size > b.remaining()) return null
            val end = b.position() + size
            if (id == 1) {
                val n = b.int
                if (n <= 0 || size != 4 + n * 48 + 16) return null
                val planes = List(n) { DoubleArray(6) { b.double } }
                return WarpRectilinear(planes, b.double, b.double)
            }
            b.position(end)
        }
        return null
    }
}
