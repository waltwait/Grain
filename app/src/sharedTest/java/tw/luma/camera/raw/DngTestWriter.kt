package tw.luma.camera.raw

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToLong

/** One synthetic DNG. Defaults describe an 8×6 RGGB sensor whose camera RGB equals linear sRGB under D65. */
data class DngSpec(
    val pixels: IntArray,
    val width: Int = 8,
    val height: Int = 6,
    val cfa: ByteArray = byteArrayOf(0, 1, 1, 2),
    val black: IntArray = intArrayOf(64),
    val white: Int = 1023,
    val colorMatrix1: DoubleArray = DngTestWriter.XYZ_D65_TO_SRGB,
    val forwardMatrix1: DoubleArray? = DngTestWriter.SRGB_TO_XYZ_D50,
    val asShotNeutral: DoubleArray = doubleArrayOf(1.0, 1.0, 1.0),
    val illuminant1: Int = 21,
    val colorMatrix2: DoubleArray? = null,
    val forwardMatrix2: DoubleArray? = null,
    val illuminant2: Int? = null,
    val cameraCalibration1: DoubleArray? = null,
    val cameraCalibration2: DoubleArray? = null,
    val orientation: Int = 1,
    val bigEndian: Boolean = true,
    val thumbnailFirst: Boolean = false,
    val compression: Int = 1,
    val photometric: Int = 32803,
    /** kr0, kr1, kr2, kr3, kt0, kt1, cx, cy of one WarpRectilinear plane. */
    val warp: DoubleArray? = null,
    val iso: Int = 100,
    val baselineExposure: Double = 0.0,
    val noiseProfile: DoubleArray? = null,
    /** DefaultCropOrigin x, y and DefaultCropSize width, height, as LONGs like DngCreator writes them (SHORTs with [shortCrop]). */
    val defaultCrop: IntArray? = null,
    val shortCrop: Boolean = false,
)

/** Writes the uncompressed 16-bit CFA DNG layout CameraX produces, small enough for unit tests. */
object DngTestWriter {
    val XYZ_D65_TO_SRGB = doubleArrayOf(3.2404542, -1.5371385, -0.4985314, -0.9692660, 1.8760108, 0.0415560, 0.0556434, -0.2040259, 1.0572252)
    val SRGB_TO_XYZ_D50 = doubleArrayOf(0.4360747, 0.3850649, 0.1430804, 0.2225045, 0.7168786, 0.0606169, 0.0139322, 0.0971045, 0.7141733)

    private const val BYTE = 1; private const val SHORT = 3; private const val LONG = 4; private const val RATIONAL = 5
    private const val UNDEFINED = 7; private const val SRATIONAL = 10; private const val DOUBLE = 12

    private class Entry(val tag: Int, val type: Int, val count: Int, var data: ByteArray)

    fun write(file: File, spec: DngSpec) {
        require(spec.pixels.size == spec.width * spec.height)
        val order = if (spec.bigEndian) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN
        fun buf(size: Int) = ByteBuffer.allocate(size).order(order)
        fun shorts(vararg v: Int) = buf(v.size * 2).apply { v.forEach { putShort(it.toShort()) } }.array()
        fun longs(vararg v: Long) = buf(v.size * 4).apply { v.forEach { putInt(it.toInt()) } }.array()
        fun rationals(v: DoubleArray) = buf(v.size * 8).apply { v.forEach { putInt((it * 1_000_000).roundToLong().toInt()); putInt(1_000_000) } }.array()
        fun doubles(v: DoubleArray) = buf(v.size * 8).apply { v.forEach { putDouble(it) } }.array()

        val color = mutableListOf(
            Entry(274, SHORT, 1, shorts(spec.orientation)),
            Entry(34855, SHORT, 1, shorts(spec.iso)),
            Entry(50706, BYTE, 4, byteArrayOf(1, 4, 0, 0)),
            Entry(50721, SRATIONAL, 9, rationals(spec.colorMatrix1)),
            Entry(50728, RATIONAL, 3, rationals(spec.asShotNeutral)),
            Entry(50730, SRATIONAL, 1, rationals(doubleArrayOf(spec.baselineExposure))),
            Entry(50778, SHORT, 1, shorts(spec.illuminant1)),
        )
        spec.colorMatrix2?.let { color += Entry(50722, SRATIONAL, 9, rationals(it)) }
        spec.cameraCalibration1?.let { color += Entry(50723, SRATIONAL, 9, rationals(it)) }
        spec.cameraCalibration2?.let { color += Entry(50724, SRATIONAL, 9, rationals(it)) }
        spec.illuminant2?.let { color += Entry(50779, SHORT, 1, shorts(it)) }
        spec.forwardMatrix1?.let { color += Entry(50964, SRATIONAL, 9, rationals(it)) }
        spec.forwardMatrix2?.let { color += Entry(50965, SRATIONAL, 9, rationals(it)) }

        val rawStrip = Entry(273, LONG, 1, longs(0))
        val raw = mutableListOf(
            Entry(254, LONG, 1, longs(0)),
            Entry(256, LONG, 1, longs(spec.width.toLong())),
            Entry(257, LONG, 1, longs(spec.height.toLong())),
            Entry(258, SHORT, 1, shorts(16)),
            Entry(259, SHORT, 1, shorts(spec.compression)),
            Entry(262, SHORT, 1, shorts(spec.photometric)),
            rawStrip,
            Entry(277, SHORT, 1, shorts(1)),
            Entry(278, LONG, 1, longs(spec.height.toLong())),
            Entry(279, LONG, 1, longs(spec.width * spec.height * 2L)),
            Entry(284, SHORT, 1, shorts(1)),
            Entry(33421, SHORT, 2, shorts(2, 2)),
            Entry(33422, BYTE, 4, spec.cfa),
            Entry(50713, SHORT, 2, if (spec.black.size == 4) shorts(2, 2) else shorts(1, 1)),
            Entry(50714, LONG, spec.black.size, longs(*spec.black.map { it.toLong() }.toLongArray())),
            Entry(50717, LONG, 1, longs(spec.white.toLong())),
        )
        spec.noiseProfile?.let { raw += Entry(51041, DOUBLE, it.size, doubles(it)) }
        spec.defaultCrop?.let { c ->
            fun two(a: Int, b: Int) = if (spec.shortCrop) Entry(0, SHORT, 2, shorts(a, b)) else Entry(0, LONG, 2, longs(a.toLong(), b.toLong()))
            two(c[0], c[1]).let { raw += Entry(50719, it.type, 2, it.data) }
            two(c[2], c[3]).let { raw += Entry(50720, it.type, 2, it.data) }
        }
        spec.warp?.let { w ->
            // Opcode lists are big-endian whatever the file's byte order.
            val body = ByteBuffer.allocate(4 + 8 * 8).order(ByteOrder.BIG_ENDIAN).apply { putInt(1); w.forEach { putDouble(it) } }.array()
            val list = ByteBuffer.allocate(4 + 16 + body.size).order(ByteOrder.BIG_ENDIAN)
                .putInt(1).putInt(1).putInt(0x01030000).putInt(0).putInt(body.size).put(body).array()
            raw += Entry(51022, UNDEFINED, list.size, list)
        }

        val pixelBytes = buf(spec.pixels.size * 2).apply { spec.pixels.forEach { putShort(it.toShort()) } }.array()
        val ifds: List<MutableList<Entry>>
        var thumbStrip: Entry? = null
        var subIfds: Entry? = null
        val thumbBytes = ByteArray(2 * 2 * 3) { 128.toByte() }
        if (spec.thumbnailFirst) {
            thumbStrip = Entry(273, LONG, 1, longs(0))
            subIfds = Entry(330, LONG, 1, longs(0))
            val thumb = mutableListOf(
                Entry(254, LONG, 1, longs(1)), Entry(256, LONG, 1, longs(2)), Entry(257, LONG, 1, longs(2)),
                Entry(258, SHORT, 3, shorts(8, 8, 8)), Entry(259, SHORT, 1, shorts(1)), Entry(262, SHORT, 1, shorts(2)),
                thumbStrip, Entry(277, SHORT, 1, shorts(3)), Entry(278, LONG, 1, longs(2)),
                Entry(279, LONG, 1, longs(thumbBytes.size.toLong())), subIfds,
            )
            ifds = listOf((thumb + color).toMutableList(), raw)
        } else {
            ifds = listOf((raw + color).toMutableList())
        }
        ifds.forEach { list -> list.sortBy { it.tag } }

        fun ifdSize(list: List<Entry>) = 2 + 12 * list.size + 4 + list.filter { it.data.size > 4 }.sumOf { (it.data.size + 1) and 1.inv() }
        val ifdOffsets = IntArray(ifds.size)
        var at = 8
        ifds.forEachIndexed { i, list -> ifdOffsets[i] = at; at += ifdSize(list) }
        val rawOffset = at
        val thumbOffset = rawOffset + pixelBytes.size
        rawStrip.data = longs(rawOffset.toLong())
        thumbStrip?.data = longs(thumbOffset.toLong())
        subIfds?.data = longs(ifdOffsets[1].toLong())

        val out = buf(thumbOffset + if (spec.thumbnailFirst) thumbBytes.size else 0)
        out.put(if (spec.bigEndian) byteArrayOf(0x4D, 0x4D) else byteArrayOf(0x49, 0x49)).putShort(42).putInt(8)
        ifds.forEachIndexed { i, list ->
            out.position(ifdOffsets[i])
            var extra = ifdOffsets[i] + 2 + 12 * list.size + 4
            out.putShort(list.size.toShort())
            for (e in list) {
                out.putShort(e.tag.toShort()).putShort(e.type.toShort()).putInt(e.count)
                if (e.data.size <= 4) out.put(e.data.copyOf(4))
                else {
                    out.putInt(extra)
                    val keep = out.position()
                    out.position(extra); out.put(e.data); out.position(keep)
                    extra += (e.data.size + 1) and 1.inv()
                }
            }
            out.putInt(0) // Only IFD0 is chained; the raw IFD is reached through SubIFDs.
        }
        out.position(rawOffset); out.put(pixelBytes)
        if (spec.thumbnailFirst) out.put(thumbBytes)
        file.writeBytes(out.array())
    }
}
