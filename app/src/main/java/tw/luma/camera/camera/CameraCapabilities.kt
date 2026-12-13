package tw.luma.camera.camera

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.params.ColorSpaceTransform
import android.os.Build
import android.util.Range
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.core.CameraInfo

data class WhiteBalance(val mode: Int, val label: String)

@androidx.annotation.OptIn(markerClass = [androidx.camera.camera2.interop.ExperimentalCamera2Interop::class])
data class CameraCapabilities(
    val id: String = "",
    val manualSensor: Boolean = false,
    val isoRange: Range<Int>? = null,
    val shutterRange: Range<Long>? = null,
    val maxFrameDuration: Long = 0,
    val apertures: List<Float> = emptyList(),
    val whiteBalances: List<WhiteBalance> = emptyList(),
    val awbLock: Boolean = false,
    val cctRange: Range<Int>? = null,
    val exposureRange: Range<Int> = Range(0, 0),
    val exposureStep: Float = 0f,
    val aeLock: Boolean = false,
    val manualWhiteBalance: Boolean = false,
    val sensorColorCalibration: SensorColorCalibration? = null,
    /**
     * Each physical lens's zoom against the main one (about .6, 1 and 3 on the S24), by its Camera2 id; empty for a
     * single lens or lenses whose numbers do not add up.
     */
    val lenses: Map<String, Float> = emptyMap(),
    /** The camera switches between several physical lenses as it zooms. */
    val multiLens: Boolean = false,
) {
    val adjustableAperture get() = manualSensor && apertures.size > 1
    val hasEv get() = exposureRange.lower != exposureRange.upper
    val whiteBalanceBackend get() = WhiteBalanceBackend.choose(cctRange?.let { it.upper > it.lower } == true, manualWhiteBalance)
    val kelvinRange get() = cctRange?.takeIf { it.upper > it.lower } ?: if (manualWhiteBalance) Range(2000, 10000) else null

    companion object {
        fun read(info: CameraInfo, context: android.content.Context): CameraCapabilities {
            val camera = Camera2CameraInfo.from(info)
            fun <T> get(key: CameraCharacteristics.Key<T>): T? = camera.getCameraCharacteristic(key)
            val manager = context.getSystemService(android.hardware.camera2.CameraManager::class.java)
            val characteristics = manager.getCameraCharacteristics(camera.cameraId)
            val requestKeys = characteristics.availableCaptureRequestKeys.orEmpty()
            val resultKeys = characteristics.availableCaptureResultKeys.orEmpty()
            val sensor = get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) == true &&
                get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES)?.contains(CaptureRequest.CONTROL_AE_MODE_OFF) == true &&
                CaptureRequest.SENSOR_EXPOSURE_TIME in requestKeys && CaptureRequest.SENSOR_SENSITIVITY in requestKeys
            val modes = get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES) ?: intArrayOf()
            val allWb = listOf(WhiteBalance(CaptureRequest.CONTROL_AWB_MODE_AUTO, "自動"),
                WhiteBalance(CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT, "日光"), WhiteBalance(CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT, "陰天"),
                WhiteBalance(CaptureRequest.CONTROL_AWB_MODE_SHADE, "陰影"), WhiteBalance(CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT, "鎢絲燈"),
                WhiteBalance(CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT, "螢光燈"))
            val cct = if (Build.VERSION.SDK_INT >= 36 && modes.contains(CaptureRequest.CONTROL_AWB_MODE_OFF) &&
                get(CameraCharacteristics.COLOR_CORRECTION_AVAILABLE_MODES)?.contains(CameraMetadata.COLOR_CORRECTION_MODE_CCT) == true &&
                CaptureRequest.COLOR_CORRECTION_COLOR_TEMPERATURE in requestKeys && CaptureRequest.COLOR_CORRECTION_COLOR_TINT in requestKeys)
                get(CameraCharacteristics.COLOR_CORRECTION_COLOR_TEMPERATURE_RANGE) else null
            val manualWb = get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                ?.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING) == true &&
                CaptureRequest.CONTROL_AWB_MODE_OFF in modes &&
                CaptureRequest.COLOR_CORRECTION_GAINS in requestKeys && CaptureRequest.COLOR_CORRECTION_TRANSFORM in requestKeys &&
                CaptureResult.COLOR_CORRECTION_GAINS in resultKeys && CaptureResult.COLOR_CORRECTION_TRANSFORM in resultKeys
            fun nativeTransform(color: ColorSpaceTransform?, calibration: ColorSpaceTransform?): DoubleArray? {
                val c = color?.values() ?: return null
                val combined = calibration?.let { ColorMatrix.multiply(it.values(), c) } ?: c
                return combined.takeIf { ColorMatrix.inverse(it) != null }
            }
            fun illuminant(value: Int?): Int? = Illuminants.kelvin(value)
            val first = nativeTransform(get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1), get(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM1))
            val second = nativeTransform(get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM2), get(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM2))
            val calibration = first?.let { SensorColorCalibration(it, illuminant(get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1)),
                second, illuminant(get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT2)?.toInt())) }
            val exposure = info.exposureState
            // A lens's field of view follows its shortest focal length over its sensor's diagonal.
            fun view(c: CameraCharacteristics): Double? {
                val focal = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.minOrNull()?.toDouble() ?: return null
                val size = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return null
                return (focal / kotlin.math.hypot(size.width.toDouble(), size.height.toDouble())).takeIf { it > 0 }
            }
            val physical = characteristics.physicalCameraIds
            val lenses = view(characteristics)?.let { main ->
                RawZoomRule.normalize(physical.mapNotNull { id ->
                    runCatching { view(manager.getCameraCharacteristics(id)) }.getOrNull()?.let { id to (it / main).toFloat() }
                }.toMap())
            }.orEmpty()
            return CameraCapabilities(camera.cameraId, sensor,
                get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE), get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE),
                get(CameraCharacteristics.SENSOR_INFO_MAX_FRAME_DURATION) ?: 0,
                if (CaptureRequest.LENS_APERTURE in requestKeys) get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.toList().orEmpty() else emptyList(),
                allWb.filter { it.mode in modes }, get(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE) == true, cct,
                exposure.exposureCompensationRange, exposure.exposureCompensationStep.toFloat(), get(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE) == true,
                manualWb, calibration, lenses, physical.size > 1)
        }
    }
}

data class CaptureSettings(
    val manual: Boolean = false,
    val iso: Int = 100,
    val shutterNs: Long = 8_000_000,
    val aperture: Float? = null,
    val evIndex: Int = 0,
    val wbMode: Int = CaptureRequest.CONTROL_AWB_MODE_AUTO,
    val wbLocked: Boolean = false,
    val kelvin: Int? = null,
    val tint: Int = 0,
    val zoom: Float = 1f,
    val flash: FlashMode = FlashMode.OFF,
)

data class ActualCapture(val iso: Int? = null, val shutterNs: Long? = null, val aperture: Float? = null, val kelvin: Int? = null,
    val tint: Int? = null, val manualWbReady: Boolean = false, val manualWbApplied: Boolean? = null, val awbMode: Int? = null,
    /** Target whose gain request was confirmed; not a measured color temperature. */
    val manualWbTargetKelvin: Int? = null)

internal fun ColorSpaceTransform.values() = DoubleArray(9) { getElement(it % 3, it / 3).toDouble() }

fun shutterLabel(ns: Long?): String {
    if (ns == null || ns <= 0) return "—"
    val seconds = ns / 1_000_000_000.0
    return if (seconds >= .5) "%.1f s".format(java.util.Locale.US, seconds) else "1/${(1.0 / seconds).toInt()} s"
}
