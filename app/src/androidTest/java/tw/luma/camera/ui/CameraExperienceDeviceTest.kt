package tw.luma.camera.ui

import android.Manifest
import android.graphics.Bitmap
import android.graphics.Color
import android.content.ContentValues
import android.provider.MediaStore
import android.media.MediaMetadataRetriever
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import tw.luma.camera.CameraViewModel
import tw.luma.camera.CaptureMode
import tw.luma.camera.MainActivity
import tw.luma.camera.RecordingStatus
import tw.luma.camera.camera.FrameAspect
import tw.luma.camera.camera.OriginalMode
import tw.luma.camera.camera.ZoomControls
import java.io.File
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class CameraExperienceDeviceTest {
    private val ui = createAndroidComposeRule<MainActivity>()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(GrantPermissionRule.grant(Manifest.permission.CAMERA)).around(ui)

    private fun model() = ViewModelProvider(ui.activity)[CameraViewModel::class.java]
    private fun ready() { ui.waitUntil(30_000) { model().state.value.ready } }

    @Test fun updateScreenPausesCameraAndReturnsWithoutChangingTheSelectedFilm() {
        ready()
        val before = model().state.value
        ui.onNodeWithContentDescription("更多設定").performClick()
        ui.onNodeWithTag("open-updates").performScrollTo().performClick()
        ui.onNodeWithTag("app-update-screen").assertIsDisplayed()
        ui.onNodeWithTag("viewfinder").assertDoesNotExist()
        ui.onNodeWithTag("update-primary").assertIsDisplayed()
        ui.runOnIdle {
            assertFalse(model().state.value.ready)
            assertEquals(before.selectedLut, model().state.value.selectedLut)
            assertEquals(before.capture, model().state.value.capture)
        }
        ui.activityRule.scenario.recreate()
        ui.onNodeWithTag("app-update-screen").assertIsDisplayed()
        if (tw.luma.camera.BuildConfig.UPDATE_FEED_URL.isBlank()) {
            ui.onNodeWithTag("update-primary").assertTextEquals("檢查更新").assertIsEnabled()
            ui.onNodeWithTag("update-error").assertDoesNotExist()
        }
        ui.onNodeWithTag("update-back").performClick()
        ready()
        ui.onNodeWithTag("viewfinder").assertIsDisplayed()
        ui.runOnIdle { assertEquals(before.selectedLut, model().state.value.selectedLut) }
    }

    @Test fun phoneCameraKeepsPortraitWhileGalleryReleasesTheWindow() {
        ready()
        org.junit.Assume.assumeTrue(ui.activity.resources.configuration.smallestScreenWidthDp < 600 && !ui.activity.isInMultiWindowMode)
        ui.runOnIdle { assertEquals(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, ui.activity.requestedOrientation) }
        ui.onNodeWithTag("open-gallery").performClick()
        ui.onNodeWithTag("grain-gallery").assertIsDisplayed()
        ui.onNodeWithTag("viewfinder").assertDoesNotExist()
        ui.runOnIdle { assertEquals(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, ui.activity.requestedOrientation) }
        ui.onNodeWithTag("gallery-close").performClick()
        ready()
        ui.runOnIdle { assertEquals(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, ui.activity.requestedOrientation) }
        ui.onNodeWithTag("viewfinder").assertIsDisplayed()
        ui.onNodeWithTag("shutter").assertIsEnabled()
    }

    @Test fun photoSaveIsQuietAndKeepsTheViewfinderAndControlsInPlace() {
        ready()
        val model = model()
        val before = model.state.value
        var saved: android.net.Uri? = null
        try {
            ui.runOnIdle { model.mode(CaptureMode.PHOTO); model.originalMode(OriginalMode.OFF); model.clearMessage() }
            ui.waitUntil(30_000) { model.state.value.ready && model.state.value.mode == CaptureMode.PHOTO }
            val frame = ui.onNodeWithTag("viewfinder").fetchSemanticsNode().boundsInRoot
            val gallery = ui.onNodeWithTag("open-gallery").fetchSemanticsNode().boundsInRoot
            val shutter = ui.onNodeWithTag("shutter").fetchSemanticsNode().boundsInRoot
            val revision = model.state.value.captureFeedback.savedRevision
            ui.onNodeWithTag("shutter").performClick()
            ui.waitUntil(30_000) {
                val current = model.state.value
                !current.busy && current.captureFeedback.savedRevision == revision + 1 &&
                    current.savedMime == "image/jpeg" && current.savedUri != null
            }
            saved = model.state.value.savedUri
            ui.runOnIdle {
                val current = model.state.value
                assertEquals(tw.luma.camera.camera.PhotoPhase.IDLE, current.captureFeedback.phase)
                assertEquals(current.captureFeedback.requestId, current.captureFeedback.capturedPhotoId)
                assertNull(current.message)
            }
            assertEquals(frame, ui.onNodeWithTag("viewfinder").fetchSemanticsNode().boundsInRoot)
            assertEquals(gallery, ui.onNodeWithTag("open-gallery").fetchSemanticsNode().boundsInRoot)
            assertEquals(shutter, ui.onNodeWithTag("shutter").fetchSemanticsNode().boundsInRoot)
            ui.onNodeWithTag("camera-status").assertTextEquals("")
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            ui.activity.contentResolver.openInputStream(requireNotNull(saved)).use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
            assertTrue(bounds.outWidth > 0 && bounds.outHeight > 0)
            screenshot("grain-quiet-photo-save.png")
            ui.runOnIdle { model.message("照片未儲存") }
            ui.onNodeWithTag("camera-status").assertTextEquals("照片未儲存")
            ui.onAllNodesWithText("照片未儲存").assertCountEquals(1)
            assertEquals(frame, ui.onNodeWithTag("viewfinder").fetchSemanticsNode().boundsInRoot)
        } finally {
            saved?.let { ui.activity.contentResolver.delete(it, null, null) }
            ui.runOnIdle { model.clearMessage(); model.originalMode(before.originalMode); model.mode(before.mode) }
        }
    }

    @Test fun threeBrandGroupsOnlyBrowseAndEachFilmKeepsItsStrength() {
        ready()
        val model = model()
        ui.waitUntil(10_000) { model.state.value.luts.any { it.id == "kodak-portra-800" } }
        val before = model.state.value
        try {
            ui.runOnIdle {
                model.selectLut("kodak-portra-160"); model.changeFilter { it.copy(strength = .7f) }; model.saveFilterStrength()
                model.selectLut("kodak-portra-800"); model.changeFilter { it.copy(strength = .25f) }; model.saveFilterStrength()
                model.selectLut("grain-daylight"); model.changeFilter { it.copy(strength = .4f) }; model.saveFilterStrength()
            }
            val frame = ui.onNodeWithTag("viewfinder").fetchSemanticsNode().boundsInRoot
            ui.onNodeWithTag("filter-picker").performClick()
            ui.onNodeWithTag("filter-group-FUJI").assertTextContains("FUJIFILM")
            ui.onNodeWithTag("filter-group-KODAK").assertTextContains("KODAK")
            ui.onNodeWithTag("filter-group-GRAIN").assertTextContains("GRAIN")
            ui.onNodeWithTag("filter-group-ALL").assertDoesNotExist()
            ui.onNodeWithTag("filter-group-IMPORTED").assertDoesNotExist()
            ui.onNodeWithTag("filter-variants").assertDoesNotExist()
            ui.onNodeWithTag("filter-group-KODAK").performClick()
            ui.runOnIdle { assertEquals("grain-daylight", model.state.value.selectedLut) }
            ui.onNodeWithTag("filter-kodak-portra-160").performClick().assertIsSelected()
            ui.runOnIdle { assertEquals(.7f, model.state.value.filter.strength) }
            ui.onNodeWithTag("filter-pager").performScrollToIndex(2)
            ui.runOnIdle { assertEquals("kodak-portra-160", model.state.value.selectedLut) }
            ui.onNodeWithTag("filter-kodak-portra-800").performClick()
            ui.waitUntil(5_000) { model.state.value.selectedLut == "kodak-portra-800" }
            ui.runOnIdle { assertEquals(.25f, model.state.value.filter.strength) }
            ui.onNodeWithTag("filter-group-GRAIN").performClick()
            ui.runOnIdle { assertEquals("kodak-portra-800", model.state.value.selectedLut) }
            ui.onNodeWithTag("filter-grain-daylight").performClick()
            ui.waitUntil(5_000) { model.state.value.selectedLut == "grain-daylight" }
            ui.runOnIdle { assertEquals(.4f, model.state.value.filter.strength) }
            ui.onNodeWithTag("filter-group-KODAK").performClick()
            ui.onNodeWithTag("filter-kodak-portra-160").performClick()
            ui.runOnIdle {
                assertEquals("kodak-portra-160", model.state.value.selectedLut)
                assertEquals(.7f, model.state.value.filter.strength)
                assertEquals(before.capture, model.state.value.capture)
            }
            assertEquals(frame, ui.onNodeWithTag("viewfinder").fetchSemanticsNode().boundsInRoot)
            ui.onNodeWithTag("shutter").assertIsEnabled()
            ui.onNodeWithTag("filter-original").performClick().assertIsSelected()
            ui.runOnIdle { assertNull(model.state.value.filter.lut) }
            screenshot("grain-brand-filter-tray.png")
            ui.onNodeWithTag("filter-close").performClick()
            ui.onNodeWithTag("filter-tray").assertDoesNotExist()
        } finally {
            ui.runOnIdle { model.selectLut(before.selectedLut); model.changeFilter { before.filter } }
        }
    }

    @Test fun settledFilmSwipeSelectsTheIndividualFilm() {
        ready()
        val model = model()
        ui.waitUntil(10_000) { model.state.value.luts.any { it.id == "kodak-portra-800" } }
        val before = model.state.value
        try {
            ui.runOnIdle { model.selectLut("kodak-portra-800") }
            ui.onNodeWithTag("filter-picker").performClick()
            ui.onNodeWithTag("filter-group-KODAK").performClick()
            ui.onNodeWithTag("filter-pager").performTouchInput { swipeLeft(startX = width * .75f, endX = width * .25f) }
            ui.waitUntil(5_000) { model.state.value.selectedLut == "kodak-ektachrome-100-vs" }
            ui.onNodeWithTag("filter-pager").performTouchInput { swipeRight(startX = width * .25f, endX = width * .75f) }
            ui.waitUntil(5_000) { model.state.value.selectedLut == "kodak-portra-800" }
            ui.onNodeWithTag("filter-kodak-portra-800").assertIsSelected()
            ui.onNodeWithTag("filter-close").performClick()
        } finally {
            ui.runOnIdle { model.selectLut(before.selectedLut); model.changeFilter { before.filter } }
        }
    }

    @Test fun camera2TemperatureWithoutCctAppliesAndReturnsToAuto() {
        ready()
        val model = model()
        val before = model.state.value
        org.junit.Assume.assumeTrue(before.capabilities.whiteBalanceBackend == tw.luma.camera.camera.WhiteBalanceBackend.GAINS)
        try {
            ui.runOnIdle { model.resetWhiteBalance() }
            ui.waitUntil(10_000) { model.state.value.actual.manualWbReady }
            ui.onNodeWithTag("control-wb").performClick()
            ui.onNodeWithTag("wb-mode-camera").assertExists()
            for (kelvin in listOf(3000, 3050, 7500)) {
                ui.onNodeWithTag("live-slider-wb").performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(kelvin.toFloat()) }
                ui.waitUntil(10_000) {
                    val state = model.state.value
                    state.capture.kelvin == kelvin && state.actual.manualWbApplied == true &&
                        state.actual.manualWbTargetKelvin == kelvin && state.actual.awbMode == android.hardware.camera2.CaptureRequest.CONTROL_AWB_MODE_OFF
                }
                ui.runOnIdle {
                    assertEquals(before.capture.iso, model.state.value.capture.iso)
                    assertEquals(before.capture.shutterNs, model.state.value.capture.shutterNs)
                    assertEquals(before.selectedLut, model.state.value.selectedLut)
                }
            }
            ui.onNodeWithTag("live-reset-wb").performScrollTo().performClick()
            ui.waitUntil(10_000) {
                val state = model.state.value
                state.capture.kelvin == null && state.actual.awbMode == android.hardware.camera2.CaptureRequest.CONTROL_AWB_MODE_AUTO &&
                    state.actual.manualWbTargetKelvin == null
            }
            screenshot("grain-camera2-white-balance.png")
            ui.onNodeWithTag("control-wb").performClick()
        } finally {
            ui.runOnIdle { model.changeCapture { before.capture }; model.changeFilter { before.filter } }
        }
    }

    @Test fun whiteBalanceGradingAndResetKeepExposureAndSelectedFilm() {
        ready()
        val model = model()
        val before = model.state.value
        try {
            ui.runOnIdle { model.selectLut("builtin-1") }
            val selected = model.state.value
            val frame = ui.onNodeWithTag("viewfinder").fetchSemanticsNode().boundsInRoot
            adjustWhiteBalance(40f, -20f)
            ui.runOnIdle {
                assertEquals(40f, model.state.value.filter.warmth)
                assertEquals(-20f, model.state.value.filter.tint)
                assertEquals(selected.capture, model.state.value.capture)
                assertEquals(selected.selectedLut, model.state.value.selectedLut)
            }
            assertEquals(frame, ui.onNodeWithTag("viewfinder").fetchSemanticsNode().boundsInRoot)
            ui.onNodeWithTag("live-reset-wb").performScrollTo().performClick()
            ui.runOnIdle {
                assertEquals(0f, model.state.value.filter.warmth)
                assertEquals(0f, model.state.value.filter.tint)
                assertEquals(0, model.state.value.capture.tint)
                assertNull(model.state.value.capture.kelvin)
                assertEquals(selected.capture.iso, model.state.value.capture.iso)
                assertEquals(selected.capture.shutterNs, model.state.value.capture.shutterNs)
                assertSame(selected.filter.lut, model.state.value.filter.lut)
            }
            screenshot("grain-white-balance-ui.png")
            ui.onNodeWithTag("control-wb").performClick()
        } finally {
            ui.runOnIdle { model.selectLut(before.selectedLut); model.changeFilter { before.filter }; model.changeCapture { before.capture } }
        }
    }

    private fun adjustWhiteBalance(warmth: Float, tint: Float) {
        ui.onNodeWithTag("control-wb").assertIsEnabled().performClick()
        if (model().state.value.capabilities.kelvinRange != null) {
            ui.onNodeWithTag("wb-mode-grading").performScrollTo().performClick()
        }
        ui.onNodeWithTag("wb-warmth").performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(warmth) }
        ui.onNodeWithTag("wb-grading-tint").performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(tint) }
    }

    @Test fun portraitViewfinderIsLargeAndZoomControlsWork() {
        ready()
        val before = model().state.value
        // The zoom badge and the ISO row are placed against the 4:3 photo frame, so measure them there.
        ui.runOnIdle { model().mode(CaptureMode.PHOTO) }
        ui.waitUntil(30_000) { model().state.value.ready && model().state.value.mode == CaptureMode.PHOTO }
        ui.runOnIdle { model().aspect(FrameAspect.RATIO_4_3) }
        try {
            val state = model().state.value
            val frame = ui.onNodeWithTag("viewfinder-frame").fetchSemanticsNode().boundsInRoot
            val root = ui.onRoot().fetchSemanticsNode().boundsInRoot
            ui.onAllNodesWithTag("control-zoom").assertCountEquals(1)
            ui.onAllNodesWithTag("camera-control-strip").assertCountEquals(1)
            val zoom = ui.onNodeWithTag("control-zoom").fetchSemanticsNode().boundsInRoot
            val strip = ui.onNodeWithTag("camera-control-strip").fetchSemanticsNode().boundsInRoot
            assertTrue("Upright, the ISO row must sit in the dock under the 4:3 frame", strip.top >= frame.bottom - 1f)
            assertTrue("The 4:3 frame must occupy at least 55% of the portrait height", frame.height >= root.height * .55f)
            assertEquals("The 4:3 frame must use the whole width", root.width, frame.width, 2f)
            assertTrue("Zoom must stay on the viewfinder", zoom.bottom <= frame.bottom + 1f)
            assertEquals("Zoom must be centered above the control strip", frame.center.x, zoom.center.x, 2f)
            assertTrue("Zoom must remain separate from the control strip", zoom.bottom <= strip.top + 2f)
            if (state.maxZoom > state.minZoom) {
                openZoomSlider()
                val expandedFrame = ui.onNodeWithTag("viewfinder-frame").fetchSemanticsNode().boundsInRoot
                val expandedZoom = ui.onNodeWithTag(zoomAnchor()).fetchSemanticsNode().boundsInRoot
                val expandedStrip = ui.onNodeWithTag("camera-control-strip").fetchSemanticsNode().boundsInRoot
                assertEquals("Opening a slider must not resize the viewfinder", frame, expandedFrame)
                assertEquals("The zoom presets open where the zoom button was", zoom.center.x, expandedZoom.center.x, 2f)
                assertEquals("The zoom presets open where the zoom button was", zoom.center.y, expandedZoom.center.y, 2f)
                assertEquals("Opening a slider must not move the control strip", strip, expandedStrip)
                val slider = ui.onNodeWithTag("live-slider-zoom").fetchSemanticsNode().boundsInRoot
                assertTrue("The floating slider must not cover zoom", slider.bottom <= expandedZoom.top + 2f)
                assertTrue("Camera adjustments must use a horizontal slider", slider.width > slider.height * 3f)
                ui.onNodeWithTag("live-slider-zoom").performTouchInput { swipeRight(startX = width * .2f, endX = width * .8f) }
                ui.waitUntil(5_000) { abs(model().state.value.capture.zoom - state.capture.zoom) > .01f }
                val rightZoom = model().state.value.capture.zoom
                ui.onNodeWithTag("live-slider-zoom").performTouchInput { swipeLeft(startX = width * .8f, endX = width * .2f) }
                ui.waitUntil(5_000) { model().state.value.capture.zoom < rightZoom - .01f }
                closeZoomSlider()
                ui.runOnIdle { model().zoom(state.minZoom) }
                swipeViewfinder(right = true)
                ui.waitUntil(5_000) { model().state.value.capture.zoom > state.minZoom + .01f }
                val viewfinderZoom = model().state.value.capture.zoom
                assertEquals("Horizontal zoom must not adjust exposure", state.capture.evIndex, model().state.value.capture.evIndex)
                ui.onNodeWithTag("focus-indicator").assertDoesNotExist()
                swipeViewfinder(right = false)
                ui.waitUntil(5_000) { model().state.value.capture.zoom < viewfinderZoom - .01f }
                ui.runOnIdle { model().zoom(1f) }
            }
            screenshot("luma-photo-ui.png")
        } finally { ui.runOnIdle { model().aspect(before.photoAspect); model().mode(before.mode) } }
    }

    @Test fun zoomButtonUnfoldsIntoPresetsThatJumpThereAndFoldBack() {
        ready()
        val state = model().state.value
        val presets = ZoomControls.presets(state.minZoom, state.maxZoom)
        org.junit.Assume.assumeTrue("Needs a lens with more than one zoom stop", presets.size > 1)
        try {
            ui.onNodeWithTag("control-zoom").performClick()
            ui.onNodeWithTag("zoom-presets").assertIsDisplayed()
            presets.indices.forEach { ui.onNodeWithTag("zoom-preset-$it").assertIsDisplayed() }
            ui.onAllNodesWithTag("live-slider-zoom").assertCountEquals(0)
            val target = presets.last()
            ui.onNodeWithTag("zoom-preset-${presets.lastIndex}").performClick()
            ui.waitUntil(5_000) { abs(model().state.value.capture.zoom - target) < .01f }
            ui.onNodeWithTag("zoom-preset-${presets.lastIndex}").assertIsSelected()
            // A moment after the pick the presets fold back into one button that shows the new ratio.
            ui.waitUntil(6_000) { ui.onAllNodesWithTag("zoom-presets").fetchSemanticsNodes().isEmpty() }
            ui.onNodeWithTag("control-zoom").assertTextEquals(ZoomControls.short(target) + "×")
            // Tapping the picture folds them at once.
            ui.onNodeWithTag("control-zoom").performClick()
            ui.onNodeWithTag("zoom-presets").assertIsDisplayed()
            ui.onNodeWithTag("viewfinder-frame").performTouchInput { click(Offset(width / 2f, height * .3f)) }
            ui.waitUntil(3_000) { ui.onAllNodesWithTag("zoom-presets").fetchSemanticsNodes().isEmpty() }
        } finally { ui.runOnIdle { model().zoom(1f) } }
    }

    @Test fun filteredVideoRecordsDecodesAndStopsCleanly() {
        ready()
        val model = model()
        val before = model.state.value
        var saved: android.net.Uri? = null
        try {
            ui.runOnIdle { model.recordWithAudio(false); model.selectLut("builtin-2") }
            ui.onNodeWithTag("mode-video").performClick()
            ui.waitUntil(30_000) { model.state.value.ready && model.state.value.mode == CaptureMode.VIDEO }
            ui.onNodeWithTag("shutter").performClick()
            ui.waitUntil(20_000) { model.state.value.recordingStatus == RecordingStatus.RECORDING && model.state.value.recordingNs >= 2_000_000_000L }
            ui.onNodeWithTag("mode-photo").assertIsNotEnabled()
            if (model.state.value.maxZoom > model.state.value.minZoom) {
                val duration = model.state.value.recordingNs
                val initialZoom = model.state.value.capture.zoom
                ui.onNodeWithTag("control-zoom").assertIsEnabled()
                openZoomSlider()
                ui.onNodeWithTag("live-slider-zoom").performSemanticsAction(SemanticsActions.SetProgress) { it(.6f) }
                ui.waitUntil(5_000) { abs(model.state.value.capture.zoom - initialZoom) > .01f }
                closeZoomSlider()
                val sliderZoom = model.state.value.capture.zoom
                ui.onNodeWithTag("viewfinder").performTouchInput {
                    val center = Offset(width / 2f, height * .45f)
                    down(0, center - Offset(50f, 0f)); down(1, center + Offset(50f, 0f))
                    for (i in 1..10) {
                        advanceEventTime(16)
                        moveTo(0, center - Offset(50f + i * 3f, 0f), delayMillis = 0)
                        moveTo(1, center + Offset(50f + i * 3f, 0f))
                    }
                    up(0); up(1)
                }
                ui.waitUntil(5_000) { model.state.value.capture.zoom > sliderZoom && model.state.value.recordingNs > duration + 1_000_000_000L }
                ui.runOnIdle { model.zoom(model.state.value.minZoom) }
                val minimum = model.state.value.minZoom
                val exposure = model.state.value.capture.evIndex
                swipeViewfinder(right = true)
                ui.waitUntil(5_000) { model.state.value.capture.zoom > minimum + .01f }
                val horizontalZoom = model.state.value.capture.zoom
                swipeViewfinder(right = false)
                ui.waitUntil(5_000) { model.state.value.capture.zoom < horizontalZoom - .01f }
                assertEquals(exposure, model.state.value.capture.evIndex)
                assertEquals(RecordingStatus.RECORDING, model.state.value.recordingStatus)
            }
            val elapsed = model.state.value.recordingNs
            adjustWhiteBalance(30f, 20f)
            ui.waitUntil(5_000) { model.state.value.recordingNs > elapsed + 1_000_000_000L }
            ui.runOnIdle {
                assertEquals(RecordingStatus.RECORDING, model.state.value.recordingStatus)
                assertEquals(30f, model.state.value.filter.warmth)
                assertEquals(20f, model.state.value.filter.tint)
            }
            ui.onNodeWithTag("control-wb").performClick()
            screenshot("luma-video-ui.png")
            ui.onNodeWithTag("shutter").performClick()
            ui.waitUntil(20_000) { !model.state.value.recording && model.state.value.savedUri != before.savedUri && model.state.value.savedMime == "video/mp4" }
            saved = model.state.value.savedUri
            ui.onNodeWithTag("camera-status").assertTextEquals("")
            val uri = requireNotNull(saved)
            MediaMetadataRetriever().use { retriever ->
                retriever.setDataSource(ui.activity, uri)
                assertTrue(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong() >= 1500)
                assertTrue(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)!!.toInt() >= 640)
                assertNotEquals("yes", retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
                val frame = requireNotNull(retriever.getFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC))
                try {
                    for (y in 1..4) for (x in 1..4) {
                        val color = frame.getPixel(frame.width*x/5, frame.height*y/5)
                        assertTrue("The monochrome LUT must be in the recorded file", abs(Color.red(color)-Color.green(color)) <= 6 && abs(Color.green(color)-Color.blue(color)) <= 6)
                    }
                } finally { frame.recycle() }
            }
            ui.onNodeWithTag("mode-photo").performClick()
            ready()
        } finally {
            // This test owns only the clip it just created; never touch existing user media.
            saved?.let { ui.activity.contentResolver.delete(it, null, null) }
            ui.runOnIdle { model.recordWithAudio(before.recordWithAudio); model.selectLut(before.selectedLut); model.changeFilter { before.filter } }
        }
    }

    @Test fun dualRecordingFilmsBothPicturesInOneClip() {
        ready()
        val model = model()
        val before = model.state.value
        var saved: android.net.Uri? = null
        try {
            ui.runOnIdle { model.recordWithAudio(false); model.selectLut("builtin-2") }
            ui.onNodeWithTag("mode-video").performClick()
            ui.waitUntil(30_000) { model.state.value.ready && model.state.value.mode == CaptureMode.VIDEO }
            org.junit.Assume.assumeTrue("Needs a phone that lists a front and back camera pair", model.state.value.dualAvailable)
            ui.onNodeWithTag("controls-tray-toggle").performClick()
            if (!model.state.value.dual) ui.onNodeWithTag("dual-toggle").performClick()
            ui.onNodeWithTag("dual-toggle").assertIsSelected()
            // Softening the front camera's skin comes with recording together and starts on.
            if (!model.state.value.softSkin) ui.onNodeWithTag("soft-skin-toggle").performClick()
            ui.onNodeWithTag("soft-skin-toggle").assertIsSelected()
            ui.onNodeWithTag("controls-tray-close").performClick()
            ui.waitUntil(30_000) { model.state.value.ready }
            assertTrue("Together a phone only promises 1× and up", model.state.value.minZoom >= 1f)
            ui.onNodeWithTag("shutter").performClick()
            ui.waitUntil(20_000) { model.state.value.recordingStatus == RecordingStatus.RECORDING && model.state.value.recordingNs >= 2_000_000_000L }
            ui.onNodeWithTag("shutter").performClick()
            ui.waitUntil(20_000) { !model.state.value.recording && model.state.value.savedUri != before.savedUri && model.state.value.savedMime == "video/mp4" }
            saved = model.state.value.savedUri
            assertTrue("The second camera kept running", model.state.value.dual)
            MediaMetadataRetriever().use { retriever ->
                retriever.setDataSource(ui.activity, requireNotNull(saved))
                assertTrue(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong() >= 1500)
                val frame = requireNotNull(retriever.getFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC))
                try {
                    // The small picture spans 4.5–34.5% of the frame from one corner, so a corner point of this grid lands in it.
                    for (y in 1..4) for (x in 1..4) {
                        val color = frame.getPixel(frame.width*x/5, frame.height*y/5)
                        assertTrue("The monochrome LUT must cover both pictures", abs(Color.red(color)-Color.green(color)) <= 6 && abs(Color.green(color)-Color.blue(color)) <= 6)
                    }
                } finally { frame.recycle() }
            }
        } finally {
            saved?.let { ui.activity.contentResolver.delete(it, null, null) }
            ui.runOnIdle {
                model.dual(before.dual); model.softSkin(before.softSkin); model.recordWithAudio(before.recordWithAudio)
                model.selectLut(before.selectedLut); model.changeFilter { before.filter }
                model.mode(CaptureMode.PHOTO)
            }
            ready()
        }
    }

    @Test fun dualPhotoSavesTheComposedFrameFilmedOnce() {
        ready()
        val model = model()
        val before = model.state.value
        var saved: android.net.Uri? = null
        try {
            ui.runOnIdle { model.mode(CaptureMode.PHOTO); model.originalMode(OriginalMode.OFF); model.aspect(FrameAspect.RATIO_4_3); model.selectLut("builtin-2") }
            ui.waitUntil(30_000) { model.state.value.ready && model.state.value.mode == CaptureMode.PHOTO }
            org.junit.Assume.assumeTrue("Needs a phone that lists a front and back camera pair", model.state.value.dualAvailable)
            ui.onNodeWithTag("controls-tray-toggle").performClick()
            if (!model.state.value.dualPhoto) ui.onNodeWithTag("dual-toggle").performClick()
            ui.onNodeWithTag("dual-toggle").assertIsSelected()
            ui.onNodeWithTag("soft-skin-toggle").assertExists()
            ui.onNodeWithTag("controls-tray-close").performClick()
            ui.waitUntil(30_000) { model.state.value.ready }
            assertFalse("A composed frame has no flash to fire", model.state.value.hasFlash)
            val revision = model.state.value.captureFeedback.savedRevision
            ui.onNodeWithTag("shutter").performClick()
            ui.waitUntil(30_000) {
                val current = model.state.value
                !current.busy && current.captureFeedback.savedRevision == revision + 1 && current.savedMime == "image/jpeg" && current.savedUri != null
            }
            saved = model.state.value.savedUri
            assertNull(model.state.value.message)
            val photo = requireNotNull(ui.activity.contentResolver.openInputStream(requireNotNull(saved)).use { android.graphics.BitmapFactory.decodeStream(it) })
            try {
                // Upright 3:4 at the composed preview's detail, about 1080p or more on the short side.
                assertEquals(3f / 4, photo.width.toFloat() / photo.height, .01f)
                assertTrue(minOf(photo.width, photo.height) >= 1000)
                for (y in 1..4) for (x in 1..4) {
                    val color = photo.getPixel(photo.width*x/5, photo.height*y/5)
                    assertTrue("The monochrome film must cover both pictures", abs(Color.red(color)-Color.green(color)) <= 6 && abs(Color.green(color)-Color.blue(color)) <= 6)
                }
            } finally { photo.recycle() }
        } finally {
            saved?.let { ui.activity.contentResolver.delete(it, null, null) }
            ui.runOnIdle {
                model.dual(before.dualPhoto); model.originalMode(before.originalMode); model.aspect(before.photoAspect)
                model.selectLut(before.selectedLut); model.changeFilter { before.filter }; model.mode(before.mode)
            }
            ready()
        }
    }

    @Test fun galleryFiltersAndReturnsToLiveCamera() {
        ready()
        ui.onNodeWithTag("open-gallery").performClick()
        ui.onNodeWithTag("grain-gallery").assertIsDisplayed()
        ui.runOnIdle { assertFalse("Camera must be suspended in the gallery", model().state.value.ready) }
        ui.onNodeWithTag("gallery-photo-tab").assertIsSelected()
        ui.onNodeWithTag("gallery-title").assertTextEquals("Grain").assertIsDisplayed()
        ui.onAllNodesWithContentDescription("重新整理相簿").assertCountEquals(0)
        ui.onNodeWithTag("gallery-import-photo").assertDoesNotExist()
        ui.onNodeWithTag("gallery-filter-bar").assertDoesNotExist()
        ui.onNodeWithTag("gallery-search-toggle").performClick()
        ui.onNodeWithTag("gallery-filter-2").performClick().assertIsSelected()
        ui.onNodeWithTag("gallery-filter-1").performClick().assertIsSelected()
        ui.onNodeWithTag("gallery-edit-tab").performClick().assertIsSelected()
        ui.onNodeWithTag("editor-choose").assertIsDisplayed()
        ui.onNodeWithTag("editor-save").assertDoesNotExist()
        ui.onNodeWithTag("gallery-photo-tab").performClick().assertIsSelected()
        ui.onNodeWithTag("gallery-filter-1").assertIsSelected()
        ui.onNodeWithTag("gallery-tabs-pager").performTouchInput { swipeLeft() }
        ui.onNodeWithTag("gallery-edit-tab").assertIsSelected()
        ui.onNodeWithTag("editor-choose").assertIsDisplayed()
        ui.onNodeWithTag("gallery-tabs-pager").performTouchInput { swipeRight() }
        ui.onNodeWithTag("gallery-photo-tab").assertIsSelected()
        ui.onNodeWithTag("gallery-filter-1").assertIsSelected()
        ui.onNodeWithTag("gallery-close").performClick()
        ready()
        ui.onNodeWithTag("camera-ready").assertExists()
    }

    @Test fun ownPhotosSwipeAfterZoomAndReset() {
        ready()
        val names = List(2) { "GRAIN_TEST_${System.nanoTime()}_$it.jpg" }
        val resolver = ui.activity.contentResolver
        val uris = mutableListOf<android.net.Uri>()
        val bitmap = Bitmap.createBitmap(160, 120, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(80, 120, 170)) }
        try {
            names.forEach { name ->
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Grain")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
                uris += uri
                requireNotNull(resolver.openOutputStream(uri)).use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
                resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            }
            ui.onNodeWithTag("open-gallery").performClick()
            ui.onNodeWithTag("gallery-search-toggle").performClick()
            ui.onNodeWithTag("gallery-filter-1").performClick()
            ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription("照片 ${names.last()}").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithContentDescription("照片 ${names.last()}").performClick()
            ui.waitUntil(10_000) { ui.onAllNodesWithTag("gallery-photo").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithTag("gallery-photo").performTouchInput { pinch(start0 = center - Offset(30f, 0f), start1 = center + Offset(30f, 0f), end0 = center - Offset(90f, 0f), end1 = center + Offset(90f, 0f)) }
            ui.onNodeWithTag("gallery-photo").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已放大"))
            ui.onNodeWithTag("viewer-edit").performClick().assertIsSelected()
            ui.onNodeWithTag("photo-editor").assertIsDisplayed()
            ui.onNodeWithTag("editor-replace").assertDoesNotExist()
            ui.onNodeWithTag("viewer-photo-tab").performClick().assertIsSelected()
            ui.waitUntil(10_000) { ui.onAllNodesWithTag("gallery-photo").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithTag("gallery-photo").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已放大"))
            ui.onNodeWithTag("gallery-photo").performTouchInput { doubleClick(center) }
            ui.onNodeWithTag("gallery-photo").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "原始比例"))
            ui.onNodeWithTag("viewer-photo-tab").assertIsDisplayed()
            ui.onNodeWithTag("gallery-photo").performTouchInput { click(center) }
            ui.waitUntil(5_000) { ui.onAllNodesWithTag("viewer-photo-tab").fetchSemanticsNodes().isEmpty() }
            ui.onNodeWithTag("viewer-photo-tab").assertDoesNotExist()
            ui.onNodeWithTag("gallery-photo").performTouchInput { click(center) }
            ui.waitUntil(5_000) { ui.onAllNodesWithTag("viewer-photo-tab").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithTag("viewer-photo-tab").assertIsDisplayed()
            ui.onNodeWithTag("gallery-pager").performTouchInput { swipeLeft() }
            ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription("照片 ${names.first()}").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithTag("gallery-photo").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "原始比例"))
            ui.onNodeWithTag("gallery-pager").performTouchInput { swipeRight() }
            ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription("照片 ${names.last()}").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithTag("viewer-back").performClick()
            ui.onNodeWithTag("gallery-close").performClick()
            ready()
        } finally { bitmap.recycle(); uris.forEach { resolver.delete(it, null, null) } }
    }

    @Test fun photoEditorPreviewsWithoutSavingAndExportsTheSelectedLookSeparately() {
        ready()
        val camera = model()
        ui.waitUntil(10_000) { camera.state.value.luts.any { it.id == "builtin-2" } }
        val before = camera.state.value
        val resolver = ui.activity.contentResolver
        val name = "GRAIN_EDITOR_TEST_${System.nanoTime()}.jpg"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Grain")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val source = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
        var output: android.net.Uri? = null
        val bitmap = Bitmap.createBitmap(2048, 1536, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(80, 120, 170)) }
        val editor = ViewModelProvider(ui.activity)[tw.luma.camera.editor.PhotoEditorViewModel::class.java]
        val importEditor = ViewModelProvider(ui.activity).get("gallery-import-editor", tw.luma.camera.editor.PhotoEditorViewModel::class.java)
        try {
            requireNotNull(resolver.openOutputStream(source)).use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
            requireNotNull(resolver.openFileDescriptor(source, "rw")).use { descriptor ->
                androidx.exifinterface.media.ExifInterface(descriptor.fileDescriptor).apply {
                    setAttribute(androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION,
                        androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_90.toString())
                    saveAttributes()
                }
            }
            resolver.update(source, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            val sourceBytes = requireNotNull(resolver.openInputStream(source)).use { it.readBytes() }
            val sourceCount = ownPhotoCount()
            val editCount = ownPhotoCount("Pictures/Grain Edits/")
            ui.onNodeWithTag("open-gallery").performClick()
            ui.onNodeWithTag("gallery-edit-tab").performClick()
            ui.runOnIdle { importEditor.open(source) }
            ui.waitUntil(10_000) { importEditor.state.value.canSave }
            val filmIndex = camera.state.value.luts.filter {
                tw.luma.camera.lut.FilterGroup.of(it) == tw.luma.camera.lut.FilterGroup.GRAIN
            }.indexOfFirst { it.id == "builtin-2" }
            ui.onNodeWithTag("editor-group-GRAIN").performClick()
            ui.onNodeWithTag("filter-pager").performScrollToIndex(filmIndex)
            ui.onNodeWithTag("filter-builtin-2").performClick()
            ui.onNodeWithTag("editor-strength").performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(.25f) }
            ui.waitUntil(10_000) { importEditor.state.value.canSave }
            val importBitmap = importEditor.state.value.bitmap
            val importFilter = importEditor.state.value.selection.filter
            ui.activityRule.scenario.recreate()
            ui.onNodeWithTag("gallery-edit-tab").assertIsSelected()
            ui.waitUntil(10_000) { importEditor.state.value.canSave }
            ui.onNodeWithTag("photo-editor-preview").performTouchInput { swipeRight() }
            ui.onNodeWithTag("gallery-photo-tab").assertIsSelected()
            ui.onNodeWithTag("gallery-tabs-pager").performTouchInput { swipeLeft() }
            ui.onNodeWithTag("gallery-edit-tab").assertIsSelected()
            ui.waitUntil(10_000) { importEditor.state.value.canSave }
            ui.runOnIdle {
                assertSame("Swiping tabs must preserve the import preview", importBitmap, importEditor.state.value.bitmap)
                assertEquals(importFilter, importEditor.state.value.selection.filter)
            }
            ui.onNodeWithTag("filter-pager").performScrollToIndex(0)
            ui.onNodeWithTag("filter-pager").performTouchInput { swipeRight() }
            ui.onNodeWithTag("gallery-edit-tab").assertIsSelected()
            ui.onNodeWithTag("filter-pager").performScrollToIndex(filmIndex)
            // Swiping only browses; the checked film stays checked (tapping it again would uncheck it).
            ui.runOnIdle { assertEquals(listOf("builtin-2"), importEditor.state.value.selection.chosen) }
            ui.onNodeWithTag("editor-strength").performScrollTo().performTouchInput { swipeRight() }
            ui.onNodeWithTag("gallery-edit-tab").assertIsSelected()
            ui.onNodeWithTag("editor-strength").performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(.25f) }
            ui.waitUntil(10_000) { importEditor.state.value.canSave }
            ui.onNodeWithTag("gallery-photo-tab").performClick()
            ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription("照片 $name").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithContentDescription("照片 $name").performClick()
            ui.onNodeWithTag("viewer-edit").performClick()
            ui.onNodeWithTag("photo-editor").assertIsDisplayed()
            ui.waitUntil(10_000) { editor.state.value.canSave }
            ui.runOnIdle {
                assertFalse(camera.state.value.ready)
                assertEquals(768, editor.state.value.bitmap!!.width)
                assertEquals(1024, editor.state.value.bitmap!!.height)
            }
            ui.onNodeWithTag("editor-group-GRAIN").performClick()
            ui.onNodeWithTag("filter-pager").performScrollToIndex(filmIndex)
            ui.onNodeWithTag("filter-builtin-2").performClick()
            ui.onNodeWithTag("editor-strength").performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(.5f) }
            ui.waitUntil(10_000) { editor.state.value.canSave }
            val selected = editor.state.value.selection.filter
            val previewBitmap = editor.state.value.bitmap
            ui.onNodeWithTag("viewer-photo-tab").performClick()
            ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription("照片 $name").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithContentDescription("照片 $name").assertIsDisplayed()
            ui.onNodeWithTag("viewer-edit").performClick()
            ui.waitUntil(10_000) { editor.state.value.canSave }
            ui.runOnIdle {
                assertSame("Tab switching must reuse the decoded source", previewBitmap, editor.state.value.bitmap)
                assertEquals(selected, editor.state.value.selection.filter)
                assertNull(editor.state.value.savedUri)
            }
            ui.onNodeWithTag("editor-compare").performClick()
            ui.onNodeWithTag("editor-save").assertIsNotEnabled()
            assertEquals(selected, editor.state.value.selection.filter)
            ui.onNodeWithTag("editor-compare").performClick()
            ui.waitUntil(10_000) { editor.state.value.canSave }
            ui.activityRule.scenario.recreate()
            ui.onNodeWithTag("photo-editor").assertIsDisplayed()
            ui.waitUntil(10_000) { editor.state.value.canSave }
            assertEquals(.5f, editor.state.value.selection.filter.strength, 0f)
            ui.runOnIdle {
                assertEquals(sourceCount, ownPhotoCount())
                assertNull(editor.state.value.savedUri)
                assertEquals(before.filter, camera.state.value.filter)
                assertEquals(before.selectedLut, camera.state.value.selectedLut)
            }
            ui.onNodeWithTag("editor-save").performClick()
            ui.waitUntil(30_000) { editor.state.value.savedUri != null && !editor.state.value.saving }
            output = editor.state.value.savedUri
            assertNotEquals(source, output)
            assertEquals("Edits stay out of the camera folder", sourceCount, ownPhotoCount())
            assertEquals("An edit is saved with a copy of its original", editCount + 2, ownPhotoCount("Pictures/Grain Edits/"))
            assertArrayEquals(sourceBytes, requireNotNull(resolver.openInputStream(requireNotNull(siblingOriginal(requireNotNull(output))))).use { it.readBytes() })
            assertArrayEquals(sourceBytes, requireNotNull(resolver.openInputStream(source)).use { it.readBytes() })
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(requireNotNull(output)).use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
            assertEquals(1536, bounds.outWidth)
            assertEquals(2048, bounds.outHeight)
            val sampleOptions = android.graphics.BitmapFactory.Options().apply { inSampleSize = 16 }
            val sourceSample = requireNotNull(resolver.openInputStream(source)).use {
                requireNotNull(android.graphics.BitmapFactory.decodeStream(it, null, sampleOptions))
            }
            val resultSample = requireNotNull(resolver.openInputStream(output!!)).use {
                requireNotNull(android.graphics.BitmapFactory.decodeStream(it, null, sampleOptions))
            }
            try {
                val original = sourceSample.getPixel(sourceSample.width / 2, sourceSample.height / 2)
                val result = resultSample.getPixel(resultSample.width / 2, resultSample.height / 2)
                val channels = floatArrayOf(Color.red(original) / 255f, Color.green(original) / 255f, Color.blue(original) / 255f)
                val mapped = requireNotNull(selected.lut).sample(channels[0], channels[1], channels[2])
                val actual = intArrayOf(Color.red(result), Color.green(result), Color.blue(result))
                for (channel in 0..2) assertEquals(((channels[channel] + mapped[channel]) * .5f * 255).toDouble(), actual[channel].toDouble(), 5.0)
            } finally { sourceSample.recycle(); resultSample.recycle() }
            requireNotNull(resolver.openInputStream(output!!)).use { input ->
                val exif = androidx.exifinterface.media.ExifInterface(input)
                assertEquals(androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL,
                    exif.getAttributeInt(androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION, -1))
                assertTrue(exif.getAttribute(androidx.exifinterface.media.ExifInterface.TAG_USER_COMMENT)!!.contains("strength=0.5"))
            }
            ui.onNodeWithTag("editor-save").assertIsNotEnabled()
            screenshot("grain-photo-editor.png")
            ui.onNodeWithTag("editor-back").performClick()
            ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription("照片 $name").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithTag("viewer-edit").performClick()
            ui.runOnIdle {
                assertEquals("Saving must keep editing the original source", selected, editor.state.value.selection.filter)
                assertEquals(output, editor.state.value.savedUri)
            }
            ui.onNodeWithTag("editor-back").performClick()
            ui.onNodeWithTag("viewer-back").performClick()
            ui.onNodeWithTag("gallery-edit-tab").performClick()
            ui.waitUntil(10_000) { importEditor.state.value.canSave }
            ui.runOnIdle {
                assertSame("Viewing and editing another photo must preserve the import draft", importBitmap, importEditor.state.value.bitmap)
                assertEquals(importFilter, importEditor.state.value.selection.filter)
                assertNull(importEditor.state.value.savedUri)
            }
            ui.onNodeWithTag("gallery-photo-tab").performClick()
            ui.onNodeWithTag("gallery-close").performClick()
            ready()
        } finally {
            ui.runOnIdle { editor.discard(); importEditor.discard() }
            bitmap.recycle()
            output?.let { deleteWithOriginal(it) }
            resolver.delete(source, null, null)
        }
    }

    @Test fun batchEditorPreviewsMultipleSourcesAndRetriesOnlyFailedPhotos() {
        ready()
        val resolver = ui.activity.contentResolver
        val editor = ViewModelProvider(ui.activity).get("gallery-import-editor", tw.luma.camera.editor.PhotoEditorViewModel::class.java)
        val sources = mutableListOf<android.net.Uri>()
        val originalBytes = mutableListOf<ByteArray>()
        val bitmap = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888)
        try {
            repeat(2) { index ->
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "GRAIN_BATCH_TEST_${System.nanoTime()}_$index.jpg")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Grain")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
                sources += uri
                bitmap.eraseColor(Color.rgb(80 + index * 20, 120, 170))
                requireNotNull(resolver.openOutputStream(uri)).use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
                resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
                originalBytes += requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
            }
            val before = ownPhotoCount()
            val editsBefore = ownPhotoCount("Pictures/Grain Edits/")
            ui.onNodeWithTag("open-gallery").performClick()
            ui.onNodeWithTag("gallery-edit-tab").performClick()
            val missing = android.net.Uri.parse("content://tw.luma.camera.missing/batch-test")
            ui.runOnIdle { editor.openBatch(listOf(sources[0], missing, sources[1])) }
            ui.waitUntil(10_000) { editor.state.value.canSave }
            ui.onNodeWithTag("editor-group-GRAIN").performClick()
            val filmIndex = model().state.value.luts.filter { tw.luma.camera.lut.FilterGroup.of(it) == tw.luma.camera.lut.FilterGroup.GRAIN }
                .indexOfFirst { it.id == "builtin-2" }
            ui.onNodeWithTag("filter-pager").performScrollToIndex(filmIndex)
            ui.onNodeWithTag("filter-builtin-2").performClick()
            ui.onNodeWithTag("editor-strength").performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(.4f) }
            ui.waitUntil(10_000) { editor.state.value.canSave }
            val filter = editor.state.value.selection.filter
            ui.onNodeWithTag("editor-source-2").performClick().assertIsSelected()
            ui.waitUntil(10_000) { editor.state.value.canSave && editor.state.value.previewIndex == 2 }
            ui.runOnIdle { assertEquals(filter, editor.state.value.selection.filter) }
            ui.activityRule.scenario.recreate()
            ui.onNodeWithTag("gallery-edit-tab").assertIsSelected()
            ui.onNodeWithTag("editor-source-2").assertIsSelected()
            ui.waitUntil(10_000) { editor.state.value.canSave }
            ui.onNodeWithTag("editor-save").performClick()
            ui.waitUntil(30_000) { !editor.state.value.saving && editor.state.value.batch?.savedCount == 2 && editor.state.value.batch?.failedCount == 1 }
            ui.onNodeWithTag("editor-batch-status").assertTextEquals("已儲存 2 張 · 失敗 1 張")
            assertEquals(before, ownPhotoCount())
            assertEquals("Two saved photos, each with an original", editsBefore + 4, ownPhotoCount("Pictures/Grain Edits/"))
            val outputs = editor.state.value.batch!!.items.mapNotNull { it.output }.toSet()
            assertEquals(2, outputs.size)
            sources.forEachIndexed { index, uri ->
                assertArrayEquals(originalBytes[index], requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
            }
            outputs.forEach { id ->
                requireNotNull(resolver.openInputStream(android.net.Uri.parse(id))).use { input ->
                    val exif = androidx.exifinterface.media.ExifInterface(input)
                    assertTrue(exif.getAttribute(androidx.exifinterface.media.ExifInterface.TAG_USER_COMMENT)!!.contains("strength=0.4"))
                }
            }
            ui.onNodeWithTag("editor-batch-retry").performClick()
            ui.waitUntil(30_000) { !editor.state.value.saving && editor.state.value.batch?.failedCount == 1 }
            assertEquals("A retry rewrites only the failed photo, which still fails", editsBefore + 4, ownPhotoCount("Pictures/Grain Edits/"))
            assertEquals(outputs, editor.state.value.batch!!.items.mapNotNull { it.output }.toSet())
            ui.onNodeWithTag("gallery-photo-tab").performClick()
            ui.onNodeWithTag("gallery-edit-tab").performClick()
            ui.onNodeWithTag("editor-batch-status").assertTextEquals("已儲存 2 張 · 失敗 1 張")
        } finally {
            val outputs = editor.state.value.batch?.items.orEmpty().mapNotNull { it.output }.map(android.net.Uri::parse)
            ui.runOnIdle { editor.discard() }
            outputs.forEach { deleteWithOriginal(it) }
            sources.forEach { resolver.delete(it, null, null) }
            bitmap.recycle()
        }
    }

    @Test fun finishedImportStartsFreshAfterLeavingTheEditorTab() {
        ready()
        val resolver = ui.activity.contentResolver
        val editor = ViewModelProvider(ui.activity).get("gallery-import-editor", tw.luma.camera.editor.PhotoEditorViewModel::class.java)
        val sources = mutableListOf<android.net.Uri>()
        val outputs = mutableListOf<android.net.Uri>()
        val bitmap = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888)
        try {
            repeat(2) { index ->
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "GRAIN_FRESH_TEST_${System.nanoTime()}_$index.jpg")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Grain")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
                sources += uri
                bitmap.eraseColor(Color.rgb(90 + index * 30, 110, 160))
                requireNotNull(resolver.openOutputStream(uri)).use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
                resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            }
            ui.onNodeWithTag("open-gallery").performClick()
            ui.onNodeWithTag("gallery-edit-tab").performClick()
            ui.runOnIdle { editor.openBatch(sources) }
            ui.waitUntil(10_000) { editor.state.value.canSave }
            ui.onNodeWithTag("editor-save").performClick()
            ui.waitUntil(30_000) { !editor.state.value.saving && editor.state.value.batch?.savedCount == 2 }
            outputs += editor.state.value.batch!!.items.mapNotNull { it.output }.map(android.net.Uri::parse)
            ui.runOnIdle { assertTrue(editor.state.value.finished) }
            ui.onNodeWithTag("editor-batch-status").assertTextEquals("已儲存 2 張")
            ui.onNodeWithTag("gallery-photo-tab").performClick()
            ui.waitUntil(10_000) { editor.state.value.sources.isEmpty() }
            ui.onNodeWithTag("gallery-edit-tab").performClick()
            ui.onNodeWithTag("editor-choose").assertIsDisplayed()
            ui.onNodeWithTag("editor-save").assertDoesNotExist()
        } finally {
            ui.runOnIdle { editor.discard() }
            outputs.forEach { deleteWithOriginal(it) }
            sources.forEach { resolver.delete(it, null, null) }
            bitmap.recycle()
        }
    }

    @Test fun controlsTrayChoosesEachPhotoFrameRatioAndEachPhotoMatchesIt() {
        ready()
        val model = model()
        val before = model.state.value
        val saved = mutableListOf<android.net.Uri>()
        try {
            ui.runOnIdle { model.mode(CaptureMode.PHOTO); model.originalMode(OriginalMode.OFF); model.clearMessage() }
            ui.waitUntil(30_000) { model.state.value.ready && model.state.value.mode == CaptureMode.PHOTO }
            for (label in FrameAspect.entries.map { it.label }) ui.onAllNodesWithText(label).assertCountEquals(0)
            val area = ui.onNodeWithTag("viewfinder").fetchSemanticsNode().boundsInRoot
            for (aspect in FrameAspect.entries) {
                chooseAspect(aspect, swipe = aspect.ordinal % 2 == 0)
                ui.waitUntil(30_000) { model.state.value.ready && model.state.value.photoAspect == aspect }
                assertEquals("Changing the ratio must not move the viewfinder area", area, ui.onNodeWithTag("viewfinder").fetchSemanticsNode().boundsInRoot)
                assertFrameMatches(aspect, area)
                val revision = model.state.value.captureFeedback.savedRevision
                ui.onNodeWithTag("shutter").performClick()
                ui.waitUntil(30_000) { !model.state.value.busy && model.state.value.captureFeedback.savedRevision == revision + 1 }
                val uri = requireNotNull(model.state.value.savedUri).also { saved += it }
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                ui.activity.contentResolver.openInputStream(uri).use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
                assertOutputRatio(aspect, bounds.outWidth, bounds.outHeight, .01f)
            }
            ui.runOnIdle { assertEquals("Photo ratio changes must leave the video ratio alone", before.videoAspect, model.state.value.videoAspect) }
        } finally {
            saved.forEach { ui.activity.contentResolver.delete(it, null, null) }
            ui.runOnIdle {
                model.clearMessage(); model.originalMode(before.originalMode)
                model.aspect(before.photoAspect)
                model.mode(before.mode)
            }
        }
    }

    @Test fun controlsTrayChoosesEachVideoFrameRatioAndEachClipMatchesIt() {
        ready()
        val model = model()
        val before = model.state.value
        val saved = mutableListOf<android.net.Uri>()
        try {
            ui.runOnIdle { model.recordWithAudio(false) }
            ui.onNodeWithTag("mode-video").performClick()
            ui.waitUntil(30_000) { model.state.value.ready && model.state.value.mode == CaptureMode.VIDEO }
            val area = ui.onNodeWithTag("viewfinder").fetchSemanticsNode().boundsInRoot
            for (aspect in FrameAspect.entries) {
                chooseAspect(aspect, swipe = false)
                ui.waitUntil(30_000) { model.state.value.ready && model.state.value.videoAspect == aspect }
                assertFrameMatches(aspect, area)
                val previous = model.state.value.savedUri
                ui.onNodeWithTag("shutter").performClick()
                ui.waitUntil(20_000) { model.state.value.recordingStatus == RecordingStatus.RECORDING && model.state.value.recordingNs >= 1_500_000_000L }
                ui.onNodeWithContentDescription("更多設定").assertIsNotEnabled()
                ui.onNodeWithTag("shutter").performClick()
                ui.waitUntil(20_000) { !model.state.value.recording && model.state.value.savedUri != previous && model.state.value.savedMime == "video/mp4" }
                val uri = requireNotNull(model.state.value.savedUri).also { saved += it }
                MediaMetadataRetriever().use { retriever ->
                    retriever.setDataSource(ui.activity, uri)
                    assertOutputRatio(aspect, retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)!!.toInt(),
                        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)!!.toInt(), .02f)
                }
            }
            ui.runOnIdle { assertEquals("Video ratio changes must leave the photo ratio alone", before.photoAspect, model.state.value.photoAspect) }
        } finally {
            // This test owns only the clips it just created; never touch existing user media.
            saved.forEach { ui.activity.contentResolver.delete(it, null, null) }
            ui.runOnIdle {
                model.recordWithAudio(before.recordWithAudio)
                if (model.state.value.mode == CaptureMode.VIDEO) model.aspect(before.videoAspect)
                model.mode(before.mode)
            }
        }
    }

    /** Like iOS: opens the controls panel by swiping up on the dock or tapping ⠿, picks [aspect] under 比例, then closes it the same way. */
    private fun chooseAspect(aspect: FrameAspect, swipe: Boolean) {
        val model = model()
        val video = model.state.value.mode == CaptureMode.VIDEO
        if (swipe) ui.onNodeWithTag("camera-dock").performTouchInput { swipeUp(startY = height * .25f, endY = 0f) }
        else ui.onNodeWithContentDescription("相機控制項").performClick()
        ui.onNodeWithTag("controls-tray").assertIsDisplayed()
        // The panel hides the ISO row and the mode capsule it covers.
        ui.onAllNodesWithTag("camera-control-strip").assertCountEquals(0)
        ui.onAllNodesWithTag("mode-photo").assertCountEquals(0)
        ui.onAllNodesWithTag("frame-aspect-${aspect.name}").assertCountEquals(0)
        ui.onNodeWithTag("frame-aspect").performClick()
        for (each in FrameAspect.entries) ui.onNodeWithTag("frame-aspect-${each.name}").assertTextEquals(each.label)
        ui.onNodeWithTag("frame-aspect-${aspect.name}").performClick().assertIsSelected()
        if (video) ui.waitUntil(30_000) { model.state.value.ready && model.state.value.frameAspect == aspect }
        else ui.runOnIdle { assertTrue("A photo ratio must not restart the camera", model.state.value.ready) }
        ui.onNodeWithTag("frame-aspect").assertTextContains(aspect.label)
        if (swipe) ui.onNodeWithTag("camera-dock").performTouchInput { swipeDown(startY = height * .75f, endY = height.toFloat()) }
        else ui.onNodeWithContentDescription("收起相機控制項").performClick()
        ui.onNodeWithTag("controls-tray").assertDoesNotExist()
        ui.onNodeWithTag("controls-tray-toggle").assertIsDisplayed()
    }

    private fun assertFrameMatches(aspect: FrameAspect, area: androidx.compose.ui.geometry.Rect) {
        val frame = ui.onNodeWithTag("viewfinder-frame").fetchSemanticsNode().boundsInRoot
        val (width, height) = aspect.screenShape(landscape = area.width > area.height)
        assertEquals("${aspect.label} frame shape", width.toFloat() / height, frame.width / frame.height, .02f)
        assertTrue("The ${aspect.label} frame must fill the viewfinder on one side",
            abs(frame.width - area.width) < 2f || abs(frame.height - area.height) < 2f)
        assertEquals(area.center.x, frame.center.x, 2f)
        assertTrue("The ${aspect.label} frame must stay inside the viewfinder", frame.top >= area.top - 1f && frame.bottom <= area.bottom + 1f)
        // Each row sits wholly on black or wholly on the picture; a frame edge never runs through its text.
        val toolbar = ui.onNodeWithTag("camera-toolbar").fetchSemanticsNode().boundsInRoot
        assertTrue("The toolbar must clear the ${aspect.label} frame or lie over it",
            frame.top >= toolbar.bottom - 1f || frame.top <= toolbar.top + 1f)
        val strip = ui.onNodeWithTag("camera-control-strip").fetchSemanticsNode().boundsInRoot
        assertTrue("The ISO row must sit below the ${aspect.label} frame or on it",
            strip.top >= frame.bottom - 1f || strip.bottom <= frame.bottom + 1f)
        if (aspect == FrameAspect.RATIO_4_3 || aspect == FrameAspect.RATIO_1_1) {
            // Like iOS, frames no taller than 4:3 stay on black between the toolbar and the ISO row; taller ones run behind it.
            assertTrue("The ${aspect.label} frame must start under the toolbar", frame.top >= toolbar.bottom - 1f)
            assertTrue("The ISO row must sit under the ${aspect.label} frame", strip.top >= frame.bottom - 1f)
        }
    }

    private fun assertOutputRatio(aspect: FrameAspect, width: Int, height: Int, tolerance: Float) {
        assertTrue(width > 0 && height > 0)
        assertEquals("${aspect.label} output was ${width}×$height", aspect.long.toFloat() / aspect.short,
            maxOf(width, height).toFloat() / minOf(width, height), tolerance)
    }

    @Test fun flashIconCyclesOffAutoOnWithoutOpeningSettings() {
        ready()
        org.junit.Assume.assumeTrue("Needs a camera with a flash unit and automatic exposure",
            model().state.value.hasFlash && !model().state.value.capture.manual)
        val start = model().state.value.capture.flash
        val label = { mode: tw.luma.camera.camera.FlashMode -> when (mode) {
            tw.luma.camera.camera.FlashMode.AUTO -> "閃光燈自動"
            tw.luma.camera.camera.FlashMode.ON -> "閃光燈已開啟"
            tw.luma.camera.camera.FlashMode.OFF -> "閃光燈已關閉"
        } }
        try {
            var mode = start
            repeat(3) {
                ui.onNodeWithContentDescription(label(mode)).performClick()
                mode = mode.next()
                ui.runOnIdle { assertEquals(mode, model().state.value.capture.flash) }
                ui.onAllNodesWithTag("open-updates").assertCountEquals(0)
            }
            assertEquals("Three taps return to where it started", start, mode)
        } finally { ui.runOnIdle { model().changeCapture { it.copy(flash = start) } } }
    }

    @Test fun originalTileCyclesOffJpgRaw() {
        ready()
        val model = model()
        val before = model.state.value.originalMode
        try {
            ui.runOnIdle { model.mode(CaptureMode.PHOTO); model.originalMode(OriginalMode.OFF) }
            ui.waitUntil(30_000) { model.state.value.ready && model.state.value.mode == CaptureMode.PHOTO }
            ui.onNodeWithContentDescription("相機控制項").performClick()
            ui.onNodeWithTag("controls-tray").assertIsDisplayed()
            for (expected in listOf("JPG", "RAW", "關")) {
                ui.onNodeWithTag("original-mode").performClick()
                ui.onNodeWithTag("original-mode").assert(hasText(expected))
                ui.runOnIdle { assertEquals(expected, model.state.value.originalMode.label) }
            }
        } finally { ui.runOnIdle { model.originalMode(before) } }
    }

    @Test fun galleryTitleStaysPutWhenSwitchingTabs() {
        ready()
        ui.onNodeWithTag("open-gallery").performClick()
        ui.onNodeWithTag("gallery-title").assertIsDisplayed()
        val titleTop = { ui.onNodeWithTag("gallery-title").fetchSemanticsNode().boundsInRoot.top }
        val photosTop = titleTop()
        ui.onNodeWithTag("gallery-edit-tab").performClick()
        ui.waitForIdle()
        assertEquals("The title must not move when the second line appears or disappears", photosTop, titleTop(), 0.5f)
        ui.onNodeWithTag("gallery-photo-tab").performClick()
        ui.waitForIdle()
        assertEquals(photosTop, titleTop(), 0.5f)
    }

    @Test fun severalFiltersOnOnePhotoExportOneOutputEachAndShareTheOriginal() {
        ready()
        val resolver = ui.activity.contentResolver
        val importEditor = ViewModelProvider(ui.activity).get("gallery-import-editor", tw.luma.camera.editor.PhotoEditorViewModel::class.java)
        val bitmap = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(90, 130, 170)) }
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "GRAIN_MULTI_TEST_${System.nanoTime()}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Grain")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val source = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
        var outputs: List<android.net.Uri> = emptyList()
        try {
            requireNotNull(resolver.openOutputStream(source)).use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
            resolver.update(source, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            val before = ownPhotoCount("Pictures/Grain Edits/")
            val ids = model().state.value.luts.filter { tw.luma.camera.lut.FilterGroup.of(it) == tw.luma.camera.lut.FilterGroup.GRAIN }.take(2).map { it.id }
            assertEquals(2, ids.size)
            ui.onNodeWithTag("open-gallery").performClick()
            ui.onNodeWithTag("gallery-edit-tab").performClick()
            ui.runOnIdle { importEditor.open(source) }
            ui.waitUntil(10_000) { importEditor.state.value.bitmap != null }
            ui.onNodeWithTag("editor-group-GRAIN").performClick()
            ids.forEach { id ->
                ui.onNodeWithTag("filter-$id").performClick()
                ui.waitForIdle()
            }
            ui.runOnIdle { assertEquals(ids, importEditor.state.value.selection.chosen) }
            ui.onNodeWithTag("editor-filter-summary").assertTextEquals("已選 2 個濾鏡 · 將輸出 2 張")
            ui.waitUntil(10_000) { importEditor.state.value.canSave }
            ui.onNodeWithTag("editor-save").performClick()
            ui.waitUntil(30_000) { !importEditor.state.value.saving && importEditor.state.value.batch?.savedCount == 2 }
            outputs = importEditor.state.value.batch!!.items.mapNotNull { it.output }.map(android.net.Uri::parse)
            assertEquals("Two outputs and one shared original", before + 3, ownPhotoCount("Pictures/Grain Edits/"))
            val names = outputs.map { uri ->
                requireNotNull(resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)).use { it.moveToFirst(); it.getString(0) }
            }
            assertEquals(1, names.count { it.endsWith("-2.jpg") })
            assertEquals("Both outputs point at the same original", 1, names.map { tw.luma.camera.storage.PhotoNames.originalBase(it) }.toSet().size)
        } finally {
            ui.runOnIdle { importEditor.discard() }
            outputs.forEach { deleteWithOriginal(it) }
            resolver.delete(source, null, null)
            bitmap.recycle()
        }
    }

    @Test fun emptyVideoFilterOffersNoEditButton() {
        ready()
        ui.onNodeWithTag("open-gallery").performClick()
        ui.onNodeWithTag("gallery-search-toggle").performClick()
        ui.onNodeWithTag("gallery-filter-2").performClick()
        ui.waitForIdle()
        ui.onAllNodesWithText("編輯照片").assertCountEquals(0)
    }

    @Test fun searchNarrowsTheGalleryAndMarksTheIcon() {
        ready()
        val resolver = ui.activity.contentResolver
        val name = "GRAIN_SEARCH_${System.nanoTime()}.jpg"
        val bitmap = Bitmap.createBitmap(160, 120, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(90, 130, 170)) }
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Grain")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
        try {
            requireNotNull(resolver.openOutputStream(uri)).use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            ui.onNodeWithTag("open-gallery").performClick()
            ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription("照片 $name").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithTag("gallery-filter-badge").assertDoesNotExist()
            ui.onNodeWithTag("gallery-search-toggle").performClick()
            ui.onNodeWithTag("gallery-search").performTextInput(name)
            ui.waitUntil(10_000) { ui.onAllNodesWithTag("gallery-item").fetchSemanticsNodes().size == 1 }
            ui.onNodeWithTag("gallery-filter-badge").assertIsDisplayed()
            ui.onNodeWithTag("gallery-search").performTextClearance()
            ui.waitUntil(10_000) { ui.onAllNodesWithTag("gallery-filter-badge").fetchSemanticsNodes().isEmpty() }
        } finally { resolver.delete(uri, null, null); bitmap.recycle() }
    }

    @Test fun editedPhotosAppearOnTheEditTabHome() {
        ready()
        val inserted = mutableListOf<android.net.Uri>()
        try {
            val existing = editedPhotoCount()
            ui.onNodeWithTag("open-gallery").performClick()
            ui.onNodeWithTag("gallery-edit-tab").performClick()
            ui.onNodeWithTag("editor-choose").assertIsDisplayed()
            if (existing == 0) ui.onNodeWithTag("edited-grid").assertDoesNotExist()
            ui.onNodeWithTag("gallery-photo-tab").performClick()
            ui.onNodeWithTag("gallery-close").performClick()
            ready()

            val base = "GRAIN_EDIT_TEST_${System.nanoTime()}"
            inserted += insertEditedPhoto("$base.jpg", Color.rgb(200, 120, 60))
            inserted += insertEditedPhoto("${base}_original.jpg", Color.rgb(60, 120, 200))
            ui.onNodeWithTag("open-gallery").performClick()
            ui.onNodeWithTag("gallery-edit-tab").performClick()
            ui.waitUntil(10_000) { ui.onAllNodesWithTag("edited-item").fetchSemanticsNodes().size == existing + 1 }
            ui.onNodeWithTag("edited-grid").assertIsDisplayed()
            ui.onAllNodesWithText("編輯成品").assertCountEquals(0)
            ui.onAllNodesWithContentDescription("照片 ${base}_original.jpg").assertCountEquals(0)
            ui.onNodeWithContentDescription("照片 $base.jpg").performClick()
            ui.onNodeWithTag("gallery-pager").assertIsDisplayed()
            ui.onNodeWithTag("viewer-back").performClick()
            ui.onNodeWithTag("gallery-edit-tab").assertIsSelected()
            ui.onNodeWithTag("gallery-photo-tab").performClick()
            ui.onAllNodesWithContentDescription("照片 $base.jpg").assertCountEquals(0)
        } finally { inserted.forEach { ui.activity.contentResolver.delete(it, null, null) } }
    }

    @Test fun viewerTogglesBetweenEditedAndOriginal() {
        ready()
        val inserted = mutableListOf<android.net.Uri>()
        try {
            val base = "GRAIN_EDIT_TEST_${System.nanoTime()}"
            val lone = "GRAIN_EDIT_TEST_LONE_${System.nanoTime()}"
            inserted += insertEditedPhoto("$base.jpg", Color.rgb(200, 120, 60))
            inserted += insertEditedPhoto("${base}_original.jpg", Color.rgb(60, 120, 200))
            inserted += insertEditedPhoto("$lone.jpg", Color.rgb(120, 200, 60))
            ui.onNodeWithTag("open-gallery").performClick()
            ui.onNodeWithTag("gallery-edit-tab").performClick()
            ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription("照片 $base.jpg").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithContentDescription("照片 $base.jpg").performClick()
            ui.onNodeWithTag("viewer-original-toggle").assertIsDisplayed().assertTextEquals("看原圖")
            ui.onNodeWithTag("viewer-original-toggle").performClick().assertTextEquals("看改完")
            ui.onNodeWithTag("viewer-original-toggle").performClick().assertTextEquals("看原圖")
            ui.onNodeWithTag("viewer-original-toggle").performClick().assertTextEquals("看改完")
            // Paging away shows the neighbor's edit (it has no original here), and coming back starts on the edit again.
            ui.onNodeWithTag("gallery-pager").performTouchInput { swipeRight() }
            ui.waitUntil(10_000) { ui.onAllNodesWithTag("viewer-original-toggle").fetchSemanticsNodes().isEmpty() }
            ui.onNodeWithTag("gallery-pager").performTouchInput { swipeLeft() }
            ui.waitUntil(10_000) { ui.onAllNodesWithTag("viewer-original-toggle").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithTag("viewer-original-toggle").assertTextEquals("看原圖")
            ui.onNodeWithTag("viewer-back").performClick()
            ui.onNodeWithContentDescription("照片 $base.jpg").performClick()
            ui.onNodeWithTag("viewer-original-toggle").assertTextEquals("看原圖")
            ui.onNodeWithTag("viewer-back").performClick()
            ui.onNodeWithContentDescription("照片 $lone.jpg").performClick()
            ui.onNodeWithTag("gallery-pager").assertIsDisplayed()
            ui.onNodeWithTag("viewer-original-toggle").assertDoesNotExist()
        } finally { inserted.forEach { ui.activity.contentResolver.delete(it, null, null) } }
    }

    private fun siblingOriginal(edited: android.net.Uri): android.net.Uri? {
        val resolver = ui.activity.contentResolver
        val name = resolver.query(edited, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: return null
        val originalBase = tw.luma.camera.storage.PhotoNames.originalBase(name) ?: return null
        return resolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
            "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ?",
            arrayOf("Pictures/Grain Edits/", ui.activity.packageName), null)?.use {
            var found: android.net.Uri? = null
            while (found == null && it.moveToNext()) {
                if (it.getString(1).substringBeforeLast('.') == originalBase)
                    found = android.content.ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, it.getLong(0))
            }
            found
        }
    }

    private fun deleteWithOriginal(edited: android.net.Uri) {
        siblingOriginal(edited)?.let { ui.activity.contentResolver.delete(it, null, null) }
        ui.activity.contentResolver.delete(edited, null, null)
    }

    /** Edited photos only: the edit grid does not list the `_original` copies. */
    private fun editedPhotoCount(): Int = ui.activity.contentResolver.query(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Images.Media.DISPLAY_NAME),
        "${MediaStore.Images.Media.RELATIVE_PATH} = ? AND ${MediaStore.Images.Media.OWNER_PACKAGE_NAME} = ? AND ${MediaStore.Images.Media.IS_PENDING} = 0",
        arrayOf("Pictures/Grain Edits/", ui.activity.packageName), null,
    )?.use { cursor ->
        var count = 0
        while (cursor.moveToNext()) if (!cursor.getString(0).endsWith("_original.jpg")) count++
        count
    } ?: 0

    private fun insertEditedPhoto(name: String, color: Int): android.net.Uri {
        val resolver = ui.activity.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Grain Edits")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
        val bitmap = Bitmap.createBitmap(160, 120, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        try { requireNotNull(resolver.openOutputStream(uri)).use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) } }
        finally { bitmap.recycle() }
        resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        return uri
    }

    private fun ownPhotoCount(path: String = "Pictures/Grain/"): Int = ui.activity.contentResolver.query(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Images.Media._ID),
        "${MediaStore.Images.Media.RELATIVE_PATH} = ? AND ${MediaStore.Images.Media.OWNER_PACKAGE_NAME} = ? AND ${MediaStore.Images.Media.IS_PENDING} = 0",
        arrayOf(path, ui.activity.packageName), null,
    )?.use { it.count } ?: 0

    /** Opens the zoom slider: straight from the zoom button, or from the chosen preset once the button has unfolded. */
    private fun openZoomSlider() {
        ui.onNodeWithTag("control-zoom").performClick()
        if (zoomAnchor() == "zoom-presets") chosenZoomPreset().performClick()
        ui.onNodeWithTag("live-slider-zoom").assertIsDisplayed()
    }

    private fun closeZoomSlider() {
        if (zoomAnchor() == "zoom-presets") chosenZoomPreset().performClick() else ui.onNodeWithTag("control-zoom").performClick()
    }

    private fun zoomAnchor() = if (ui.onAllNodesWithTag("zoom-presets").fetchSemanticsNodes().isEmpty()) "control-zoom" else "zoom-presets"

    private fun chosenZoomPreset() = ui.onNode(isSelected() and hasAnyAncestor(hasTestTag("zoom-presets")))

    private fun swipeViewfinder(right: Boolean) {
        ui.onNodeWithTag("viewfinder").performTouchInput {
            val leftPoint = Offset(width * .25f, height * .45f)
            val rightPoint = Offset(width * .75f, height * .45f)
            swipe(if (right) leftPoint else rightPoint, if (right) rightPoint else leftPoint)
        }
    }

    private fun screenshot(name: String) {
        ui.waitForIdle()
        val image = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        try { File(ui.activity.cacheDir, name).outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        finally { image.recycle() }
    }
}
