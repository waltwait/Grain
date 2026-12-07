package tw.luma.camera.camera

/** EXIF/DNG LightSource codes used as calibration illuminants, as colour temperatures. */
object Illuminants {
    fun kelvin(code: Int?): Int? = when (code) {
        1, 20 -> 5500; 3, 24 -> 3200; 17 -> 2856; 18 -> 4874; 19 -> 6774
        21 -> 6500; 22 -> 7500; 23 -> 5000; else -> null
    }
}
