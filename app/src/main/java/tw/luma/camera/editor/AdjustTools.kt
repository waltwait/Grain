package tw.luma.camera.editor

import java.util.Locale
import kotlin.math.roundToInt
import tw.luma.camera.gl.FilterSettings
import tw.luma.camera.raw.RawOptions

/** The 調整 tab's tools; [title] is shown word for word. */
enum class AdjustTool(val title: String) {
    WHITE_BALANCE("白平衡"), TINT("色偏"), EXPOSURE("曝光"), HIGHLIGHTS("亮部"), SHADOWS("暗部"), DENOISE("降噪"), WARMTH("冷暖")
}

/**
 * A RAW photo's own values, which 白平衡 and 降噪 show and reset to. [tint] is how far the shot's white balance sits
 * off the temperature curve. A JPEG photo has none.
 */
data class RawShot(val kelvin: Int, val denoise: Int, val tint: Int = 0) {
    /**
     * What to develop for the editor's [raw], whose tint is relative to the shot. Without a kelvin the DNG's own neutral
     * already carries the shot's tint; a chosen kelvin starts from the temperature curve, so the shot's tint is added.
     */
    fun develop(raw: RawOptions): RawOptions =
        if (raw.kelvin == null) raw else raw.copy(tint = (raw.tint + tint).coerceIn(-50, 50))
}

/** What the 調整 tab edits: the film's exposure, warmth, tint and tone, and a RAW photo's development. */
data class Adjustment(val filter: FilterSettings, val raw: RawOptions)

/** [steps] as Compose's Slider counts them: the stops between the two ends. */
data class AdjustRange(val range: ClosedFloatingPointRange<Float>, val steps: Int)

/**
 * Which tools a photo gets, their ranges and labels, and the one field each writes. Exposure, highlights, shadows,
 * warmth and a JPEG's tint live in [FilterSettings], so the preview only changes a uniform; white balance, a RAW
 * photo's tint and noise reduction live in [RawOptions] and develop the DNG again.
 */
object AdjustTools {
    private class Spec(val min: Float, val max: Float, val step: Float)

    private val RAW_TOOLS = listOf(AdjustTool.WHITE_BALANCE, AdjustTool.TINT, AdjustTool.EXPOSURE,
        AdjustTool.HIGHLIGHTS, AdjustTool.SHADOWS, AdjustTool.DENOISE)
    private val JPEG_TOOLS = listOf(AdjustTool.EXPOSURE, AdjustTool.WARMTH, AdjustTool.TINT)

    /** Several photos at once are only filmed: the first version has no 調整 tab for them. */
    fun visible(sourceCount: Int): Boolean = sourceCount == 1

    fun tools(shot: RawShot?): List<AdjustTool> = if (shot != null) RAW_TOOLS else JPEG_TOOLS

    fun range(tool: AdjustTool, shot: RawShot?): AdjustRange {
        val spec = spec(tool, shot != null)
        return AdjustRange(spec.min..spec.max, ((spec.max - spec.min) / spec.step).roundToInt() - 1)
    }

    fun value(tool: AdjustTool, a: Adjustment, shot: RawShot?): Float = when (tool) {
        AdjustTool.WHITE_BALANCE -> (a.raw.kelvin ?: shot?.kelvin ?: DEFAULT_KELVIN).toFloat()
        AdjustTool.TINT -> if (shot != null) a.raw.tint.toFloat() else a.filter.tint
        AdjustTool.EXPOSURE -> a.filter.brightnessEv
        AdjustTool.HIGHLIGHTS -> a.filter.highlights
        AdjustTool.SHADOWS -> a.filter.shadows
        AdjustTool.DENOISE -> (a.raw.denoise ?: shot?.denoise ?: 0).toFloat()
        AdjustTool.WARMTH -> a.filter.warmth
    }

    fun label(tool: AdjustTool, value: Float): String = when (tool) {
        AdjustTool.WHITE_BALANCE -> "${value.roundToInt()}K"
        AdjustTool.EXPOSURE -> "%+.1f EV".format(Locale.US, value)
        AdjustTool.DENOISE -> "${value.roundToInt()}"
        else -> value.roundToInt().let { if (it > 0) "+$it" else "$it" }
    }

    /** [label] for the narrow tool strip, where the tool's name above it says the unit: exposure drops its "EV". */
    fun shortLabel(tool: AdjustTool, value: Float): String =
        if (tool == AdjustTool.EXPOSURE) "%+.1f".format(Locale.US, value) else label(tool, value)

    /** [value] clamped to the tool's range and snapped to its step; a value that is not a number changes nothing. */
    fun set(tool: AdjustTool, value: Float, a: Adjustment, shot: RawShot?): Adjustment {
        if (!value.isFinite()) return a
        val spec = spec(tool, shot != null)
        val clamped = value.coerceIn(spec.min, spec.max)
        val v = if (spec.step < 1f) (clamped * 10).roundToInt() / 10f else ((clamped / spec.step).roundToInt() * spec.step.toInt()).toFloat()
        return when (tool) {
            AdjustTool.WHITE_BALANCE -> a.copy(raw = a.raw.copy(kelvin = v.toInt()))
            AdjustTool.TINT -> if (shot != null) a.copy(raw = a.raw.copy(tint = v.toInt())) else a.copy(filter = a.filter.copy(tint = v))
            AdjustTool.EXPOSURE -> a.copy(filter = a.filter.copy(brightnessEv = v))
            AdjustTool.HIGHLIGHTS -> a.copy(filter = a.filter.copy(highlights = v))
            AdjustTool.SHADOWS -> a.copy(filter = a.filter.copy(shadows = v))
            AdjustTool.DENOISE -> a.copy(raw = a.raw.copy(denoise = v.toInt()))
            AdjustTool.WARMTH -> a.copy(filter = a.filter.copy(warmth = v))
        }
    }

    /** White balance and noise reduction go back to the shot's own (null), everything else to 0. */
    fun reset(tool: AdjustTool, a: Adjustment, shot: RawShot?): Adjustment = when (tool) {
        AdjustTool.WHITE_BALANCE -> a.copy(raw = a.raw.copy(kelvin = null))
        AdjustTool.TINT -> if (shot != null) a.copy(raw = a.raw.copy(tint = 0)) else a.copy(filter = a.filter.copy(tint = 0f))
        AdjustTool.EXPOSURE -> a.copy(filter = a.filter.copy(brightnessEv = 0f))
        AdjustTool.HIGHLIGHTS -> a.copy(filter = a.filter.copy(highlights = 0f))
        AdjustTool.SHADOWS -> a.copy(filter = a.filter.copy(shadows = 0f))
        AdjustTool.DENOISE -> a.copy(raw = a.raw.copy(denoise = null))
        AdjustTool.WARMTH -> a.copy(filter = a.filter.copy(warmth = 0f))
    }

    fun isDefault(tool: AdjustTool, a: Adjustment, shot: RawShot?): Boolean = reset(tool, a, shot) == a

    private fun spec(tool: AdjustTool, raw: Boolean): Spec = when (tool) {
        AdjustTool.WHITE_BALANCE -> Spec(2000f, 10000f, 50f)
        AdjustTool.TINT -> if (raw) Spec(-50f, 50f, 1f) else Spec(-100f, 100f, 1f)
        AdjustTool.EXPOSURE -> if (raw) Spec(-3f, 3f, .1f) else Spec(-2f, 2f, .1f)
        AdjustTool.HIGHLIGHTS, AdjustTool.SHADOWS, AdjustTool.WARMTH -> Spec(-100f, 100f, 1f)
        AdjustTool.DENOISE -> Spec(0f, 100f, 1f)
    }

    private const val DEFAULT_KELVIN = 5500
}
