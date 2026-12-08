package tw.luma.camera.raw

import tw.luma.camera.CameraUiState

object RawJobs {
    /** The film, framing and manual white balance in effect when the shutter fired. */
    fun snapshot(state: CameraUiState, time: String): RawJob = RawJob(
        time = time,
        lutId = state.selectedLut,
        strength = state.filter.strength,
        encoding = state.filter.encoding,
        warmth = state.filter.warmth,
        tint = state.filter.tint,
        brightnessEv = state.filter.brightnessEv,
        aspect = state.photoAspect.name,
        kelvin = state.capture.kelvin,
        wbTint = state.capture.tint,
    )
}
