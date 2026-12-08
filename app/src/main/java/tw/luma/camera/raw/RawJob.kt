package tw.luma.camera.raw

import org.json.JSONObject
import tw.luma.camera.gl.FilterSettings
import tw.luma.camera.lut.CubeLut
import tw.luma.camera.lut.LutEncoding

/**
 * What one RAW photo is developed with, taken at the shutter moment and kept beside its DNG, so later changes to the
 * film or settings never reach a photo already taken. [kelvin] and [wbTint] are the camera's manual white balance, if set.
 */
data class RawJob(
    val time: String,
    val lutId: String?,
    val strength: Float,
    val encoding: LutEncoding,
    val warmth: Float,
    val tint: Float,
    val brightnessEv: Float,
    val aspect: String,
    val kelvin: Int?,
    val wbTint: Int,
    val attempts: Int = 0,
) {
    fun toJson(): String = JSONObject().apply {
        put("time", time)
        put("lutId", lutId ?: JSONObject.NULL)
        put("strength", strength.toDouble())
        put("encoding", encoding.name)
        put("warmth", warmth.toDouble())
        put("tint", tint.toDouble())
        put("brightnessEv", brightnessEv.toDouble())
        put("aspect", aspect)
        put("kelvin", kelvin ?: JSONObject.NULL)
        put("wbTint", wbTint)
        put("attempts", attempts)
    }.toString()

    /** The film settings; a film that no longer exists (an imported LUT deleted meanwhile) develops without film. */
    fun filter(resolve: (String) -> CubeLut?): FilterSettings =
        FilterSettings(lut = lutId?.let(resolve), strength = strength, brightnessEv = brightnessEv, encoding = encoding, warmth = warmth, tint = tint)

    companion object {
        /** Null for text that is not a whole job; unknown keys are ignored. */
        fun fromJson(text: String): RawJob? = try {
            val o = JSONObject(text)
            RawJob(
                time = o.getString("time"),
                lutId = if (o.isNull("lutId")) null else o.getString("lutId"),
                strength = o.getDouble("strength").toFloat(),
                encoding = LutEncoding.entries.firstOrNull { it.name == o.optString("encoding") } ?: LutEncoding.SRGB,
                warmth = o.getDouble("warmth").toFloat(),
                tint = o.getDouble("tint").toFloat(),
                brightnessEv = o.getDouble("brightnessEv").toFloat(),
                aspect = o.getString("aspect"),
                kelvin = if (o.isNull("kelvin")) null else o.getInt("kelvin"),
                wbTint = o.getInt("wbTint"),
                attempts = o.optInt("attempts", 0),
            )
        } catch (_: Exception) { null }
    }
}
