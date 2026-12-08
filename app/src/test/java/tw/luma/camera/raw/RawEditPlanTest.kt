package tw.luma.camera.raw

import org.junit.Assert.assertEquals
import org.junit.Test

class RawEditPlanTest {
    @Test fun firstDevelopDoesEverything() {
        assertEquals(RawRedo.DEMOSAIC, RawEditPlan.redo(null, RawOptions(), 35))
    }

    @Test fun whiteBalanceOrTintRedoesFromDemosaic() {
        assertEquals(RawRedo.DEMOSAIC, RawEditPlan.redo(RawOptions(), RawOptions(kelvin = 5200), 35))
        assertEquals(RawRedo.DEMOSAIC, RawEditPlan.redo(RawOptions(), RawOptions(tint = 8), 35))
        assertEquals(RawRedo.DEMOSAIC, RawEditPlan.redo(RawOptions(kelvin = 5200), RawOptions(), 35))
    }

    @Test fun denoiseRedoesOnlyDenoise() {
        assertEquals(RawRedo.DENOISE, RawEditPlan.redo(RawOptions(), RawOptions(denoise = 60), 35))
        assertEquals(RawRedo.DENOISE, RawEditPlan.redo(RawOptions(denoise = 60), RawOptions(), 35))
    }

    @Test fun sameResolvedValuesDoNothing() {
        assertEquals(RawRedo.NOTHING, RawEditPlan.redo(RawOptions(), RawOptions(denoise = 35), 35))
        assertEquals(RawRedo.NOTHING, RawEditPlan.redo(RawOptions(kelvin = 5200), RawOptions(kelvin = 5200), 35))
    }
}
