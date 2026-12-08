package tw.luma.camera.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.view.MotionEvent
import android.view.GestureDetector
import android.view.ScaleGestureDetector
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateRectAsState
import androidx.compose.ui.unit.roundToIntRect
import androidx.compose.ui.unit.toRect
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.activity.compose.BackHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.sp
import tw.luma.camera.camera.OriginalMode
import tw.luma.camera.camera.FlashControl
import tw.luma.camera.camera.FlashMode
import tw.luma.camera.CaptureMode
import tw.luma.camera.RecordingStatus
import tw.luma.camera.camera.ZoomControls
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import tw.luma.camera.gallery.GalleryViewModel
import tw.luma.camera.editor.PhotoEditorViewModel
import tw.luma.camera.CameraUiState
import tw.luma.camera.CameraViewModel
import tw.luma.camera.camera.CameraEngine
import tw.luma.camera.camera.CameraOrientation
import tw.luma.camera.camera.FocusOutcome
import tw.luma.camera.camera.FrameAspect
import tw.luma.camera.camera.HorizonTracker
import kotlinx.coroutines.delay
import tw.luma.camera.camera.shutterLabel
import tw.luma.camera.gl.LutSurfaceProcessor
import tw.luma.camera.lut.LutEncoding
import java.util.Locale
import tw.luma.camera.camera.LiveControlMath
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun CameraScreen(model: CameraViewModel, orientation: CameraOrientation = CameraOrientation.UPRIGHT, onCameraActive: (Boolean) -> Unit = {}) {
    val state by model.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val galleryModel: GalleryViewModel = viewModel()
    val editorModel: PhotoEditorViewModel = viewModel()
    val updateModel: tw.luma.camera.update.AppUpdateViewModel = viewModel()
    val updateState by updateModel.state.collectAsStateWithLifecycle()
    val newVersion = updateState.info?.versionName?.takeIf { updateState.available }
    LaunchedEffect(Unit) { updateModel.checkOnLaunch() }
    val destinations = rememberSaveableStateHolder()
    var galleryOpen by rememberSaveable { mutableStateOf(false) }
    var updatesOpen by rememberSaveable { mutableStateOf(false) }
    val horizonTracker = remember(context) { HorizonTracker(context) }
    LaunchedEffect(orientation) { horizonTracker.orientation = orientation }
    val lifecycle = LocalLifecycleOwner.current
    val cameraActive = !galleryOpen && !updatesOpen
    DisposableEffect(horizonTracker, lifecycle, cameraActive) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && cameraActive) horizonTracker.enable()
            if (event == Lifecycle.Event.ON_PAUSE) horizonTracker.disable()
        }
        lifecycle.lifecycle.addObserver(observer)
        if (cameraActive && lifecycle.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            horizonTracker.enable()
        }
        onDispose {
            lifecycle.lifecycle.removeObserver(observer)
            horizonTracker.disable()
        }
    }
    var permitted by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var permissionRequested by rememberSaveable { mutableStateOf(false) }
    var panel by rememberSaveable { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var engine by remember { mutableStateOf<CameraEngine?>(null) }
    var focusFeedback by remember { mutableStateOf<FocusFeedback?>(null) }
    var focusRequest by remember { mutableIntStateOf(0) }
    var activeControl by remember { mutableStateOf<LiveControl?>(null) }
    var exposureAnchor by remember { mutableStateOf<Offset?>(null) }
    var exposureFeedback by remember { mutableStateOf<ExposureFeedback?>(null) }
    var exposureDragging by remember { mutableStateOf(false) }
    var viewfinderLandscape by remember { mutableStateOf<Boolean?>(null) }
    // Measured toolbar, dock and shutter heights; the defaults match them so nothing jumps on first layout.
    var toolbarHeight by remember { mutableStateOf<Int?>(null) }
    var dockHeight by remember { mutableStateOf<Int?>(null) }
    var shutterHeight by remember { mutableStateOf<Int?>(null) }
    var trayOpen by rememberSaveable { mutableStateOf(false) }
    var zoomPresetsOpen by remember { mutableStateOf(false) }
    // Photos are always taken 4:3 and cut to their ratio when saved, so a photo ratio never rebinds the camera; taken
    // back and front, a photo is the composed frame, which is composed in its ratio so the inset stays inside it.
    val bindAspect = when {
        state.mode == CaptureMode.VIDEO -> state.videoAspect
        state.dualPhoto -> state.photoAspect
        else -> FrameAspect.RATIO_4_3
    }
    val currentEngine by rememberUpdatedState(engine)
    val currentRotation by rememberUpdatedState(orientation.targetRotation)
    val currentDensity by rememberUpdatedState(LocalDensity.current.density)
    SideEffect { onCameraActive(!galleryOpen && !updatesOpen); engine?.setCaptureRotation(orientation.targetRotation) }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { permitted = it }
    val audioPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        currentEngine?.let { model.startVideo(it, granted) }
        if (!granted) model.message("未授權麥克風，改為無聲錄影")
    }
    val lutImport = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(model::importLut) }
    val view = remember(context) { PreviewView(context).apply {
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        scaleType = PreviewView.ScaleType.FILL_CENTER
    } }
    val openLut = { lutImport.launch(arrayOf("*/*")) }
    if (updatesOpen) {
        destinations.SaveableStateProvider("updates") {
            Box(Modifier.fillMaxSize().background(Color.Black).openIn()) { AppUpdateScreen(updateModel) { updatesOpen = false } }
        }
        return
    }
    if (galleryOpen) {
        destinations.SaveableStateProvider("gallery") {
            Box(Modifier.fillMaxSize().background(Color.Black).openIn()) {
                GalleryScreen(galleryModel, { galleryOpen = false }, editorModel, state.luts,
                    { galleryModel.refresh() })
            }
        }
        return
    }
    val openGallery = { model.pausePreview(); galleryOpen = true }
    // A control picked from the dock closes the filter tray so its slider can open over the viewfinder.
    val selectControl: (LiveControl?) -> Unit = { activeControl = it; if (it != null && panel == "filters") panel = null }
    val tray: (Boolean) -> Unit = { open ->
        trayOpen = open
        if (open) { activeControl = null; if (panel == "filters") panel = null }
    }
    val shutter = {
        activeControl = null
        if (panel == "filters") panel = null
        val active = engine
        if (active != null) {
            when {
                state.recording -> model.stopVideo(active)
                state.mode == CaptureMode.PHOTO -> model.takePhoto(active)
                state.recordWithAudio && ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED -> audioPermission.launch(Manifest.permission.RECORD_AUDIO)
                else -> model.startVideo(active, state.recordWithAudio)
            }
        }
    }
    LaunchedEffect(Unit) { if (!permitted && !permissionRequested) { permissionRequested = true; cameraPermission.launch(Manifest.permission.CAMERA) } }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) permitted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
            if (event == Lifecycle.Event.ON_STOP) model.stopVideo(currentEngine)
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }
    // Only RAW changes what the camera binds; switching between off and JPG does not.
    val rawWanted = state.originalMode == OriginalMode.RAW
    DisposableEffect(view, lifecycle, permitted, state.front, state.mode, bindAspect, viewfinderLandscape, state.dualWanted, rawWanted, retry) {
        focusFeedback = null
        exposureAnchor = null
        exposureFeedback = null
        exposureDragging = false
        activeControl = null
        zoomPresetsOpen = false
        var owned: CameraEngine? = null
        val landscapeFrame = viewfinderLandscape
        if (permitted && landscapeFrame != null) {
            val processor = LutSurfaceProcessor { error -> ContextCompat.getMainExecutor(context).execute { model.cameraError(error.message ?: "GPU 預覽失敗") } }
            val next = CameraEngine(context, lifecycle, view, processor, model::ready, model::actual, model::cameraError,
                model::videoQuality, model::message, model::dualLenses, model::dualFailed, onRawSupport = model::rawSupport)
            next.setCaptureRotation(currentRotation)
            owned = next; engine = next; processor.settings = state.filter
            var multiTouch = false
            var startExposure = 0
            var startZoom = 1f
            var dragHorizontal: Boolean? = null
            val scale = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    if (model.state.value.liveControlsEnabled) model.zoom(model.state.value.capture.zoom * detector.scaleFactor)
                    return true
                }
            })
            val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(event: MotionEvent) = true
                override fun onSingleTapUp(event: MotionEvent): Boolean {
                    trayOpen = false
                    zoomPresetsOpen = false
                    if (multiTouch || !model.state.value.liveControlsEnabled) return false
                    val request = ++focusRequest
                    activeControl = null
                    if (panel == "filters") panel = null
                    exposureAnchor = null
                    exposureFeedback = null
                    focusFeedback = FocusFeedback(request, Offset(event.x, event.y))
                    next.focus(event.x, event.y) { outcome ->
                        focusFeedback?.takeIf { it.request == request }?.let {
                            focusFeedback = it.copy(outcome = outcome)
                            if (outcome == FocusOutcome.FOCUSED || outcome == FocusOutcome.METERED) exposureAnchor = it.point
                        }
                    }
                    view.performClick()
                    return true
                }
                override fun onScroll(first: MotionEvent?, event: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
                    val start = first ?: return false
                    val snapshot = model.state.value
                    if (multiTouch || !snapshot.liveControlsEnabled) return false
                    val dx = event.x - start.x
                    val dy = event.y - start.y
                    // Lock the first scroll direction so diagonal movement cannot change controls mid-drag.
                    val horizontal = dragHorizontal ?: (abs(dx) > abs(dy)).also { dragHorizontal = it }
                    if (horizontal) {
                        if (snapshot.maxZoom <= snapshot.minZoom) return false
                        activeControl = null
                        exposureDragging = false
                        exposureAnchor = null
                        exposureFeedback = null
                        focusFeedback = null
                        model.zoom(ZoomControls.dragRatio(startZoom, dx, currentDensity,
                            snapshot.minZoom, snapshot.maxZoom))
                        return true
                    }
                    val anchor = exposureAnchor ?: return false
                    if (snapshot.capture.manual) {
                        return true
                    }
                    val caps = snapshot.capabilities
                    if (!caps.hasEv) return false
                    val index = LiveControlMath.exposureIndex(startExposure, dy, currentDensity,
                        caps.exposureStep, caps.exposureRange.lower, caps.exposureRange.upper)
                    activeControl = null
                    exposureDragging = true
                    model.changeCapture { it.copy(evIndex = index) }
                    exposureFeedback = ExposureFeedback(anchor, index)
                    return true
                }
            })
            view.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    multiTouch = false
                    startExposure = model.state.value.capture.evIndex
                    startZoom = model.state.value.capture.zoom
                    dragHorizontal = null
                }
                if (event.pointerCount > 1) {
                    multiTouch = true
                    exposureDragging = false
                    exposureAnchor = null
                    exposureFeedback = null
                    focusFeedback = null
                }
                scale.onTouchEvent(event)
                taps.onTouchEvent(event)
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) exposureDragging = false
                true
            }
            view.post { model.state.value.let { next.bind(it.front, it.mode == CaptureMode.VIDEO, bindAspect, landscapeFrame, it.dualWanted,
                raw = it.originalMode == OriginalMode.RAW) } }
        }
        onDispose { owned?.close(); view.setOnTouchListener(null); view.keepScreenOn = false; engine = null; focusFeedback = null }
    }
    LaunchedEffect(focusFeedback) {
        val feedback = focusFeedback ?: return@LaunchedEffect
        if (feedback.outcome == null) {
            delay(7000L)
            focusFeedback = feedback.copy(outcome = FocusOutcome.NOT_FOCUSED)
        }
    }
    LaunchedEffect(exposureFeedback, exposureDragging) { if (exposureFeedback != null && !exposureDragging) { delay(1200L); exposureFeedback = null } }
    LaunchedEffect(state.capture.manual) { if (state.capture.manual) exposureFeedback = null }
    BackHandler(enabled = activeControl != null) { activeControl = null }
    BackHandler(enabled = panel == "filters") { panel = null }
    BackHandler(enabled = trayOpen) { trayOpen = false }
    LaunchedEffect(engine, state.capture, state.ready) { if (state.ready) engine?.apply(state.capture) }
    LaunchedEffect(engine, state.filter) { engine?.setFilter(state.filter) }
    LaunchedEffect(engine, state.softSkin) { engine?.setSoftSkin(state.softSkin) }
    SideEffect { view.keepScreenOn = state.recording }
    BackHandler(enabled = state.recording && activeControl == null && panel == null) { model.stopVideo(engine) }
    LaunchedEffect(state.message) { state.message?.let { delay(5000); model.clearMessage(it) } }

    Scaffold(containerColor = Color.Black, contentWindowInsets = WindowInsets(0, 0, 0, 0)) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding).safeDrawingPadding()) {
            val landscape = maxWidth > maxHeight && maxWidth > 600.dp
            val density = LocalDensity.current
            // Upright, the dock floats over the bottom of the viewfinder so taller frames can run down behind it.
            val dock = if (landscape) 0 else dockHeight ?: with(density) { 212.dp.roundToPx() }
            val dockDp = with(density) { dock.toDp() }
            val preview: @Composable (Modifier) -> Unit = { modifier ->
                BoxWithConstraints(modifier) {
                    val landscapeArea = maxWidth > maxHeight
                    SideEffect { viewfinderLandscape = landscapeArea }
                    val (frameWidth, frameHeight) = state.frameAspect.screenShape(landscapeArea)
                    val layout = with(density) {
                        ViewfinderFrame.place(constraints.maxWidth, constraints.maxHeight, frameWidth.toFloat() / frameHeight,
                            toolbar = toolbarHeight ?: 56.dp.roundToPx(), dock = dock)
                    }
                    val animatedFrame by animateRectAsState(layout.frame.toRect(), tween(250), label = "viewfinder-frame")
                    val frame = animatedFrame.roundToIntRect()
                    val controlsLift by animateIntAsState(layout.controlsLift, tween(250), label = "controls-lift")
                    PreviewArea(state, model, view, permitted, frame, Modifier.fillMaxSize(),
                        { cameraPermission.launch(Manifest.permission.CAMERA) }, { model.retry(); retry++ },
                        { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${context.packageName}"))) })
                    ViewfinderCaptureFeedback(state.captureFeedback.capturedPhotoId, Modifier.viewfinderFrame(frame))
                    if (permitted && state.ready && state.cameraError == null) {
                        FujiLevelIndicator(horizonTracker.state, Modifier.viewfinderFrame(frame))
                    }
                    // Touch points come from the preview view, so the indicators share its frame.
                    if (permitted && state.ready && state.cameraError == null) focusFeedback?.let { feedback ->
                        key(feedback.request) {
                            Box(Modifier.viewfinderFrame(frame)) {
                                FocusIndicator(feedback) {
                                    if (focusFeedback?.request == feedback.request) focusFeedback = null
                                }
                            }
                        }
                    }
                    if (permitted && state.cameraError == null) {
                        CameraToolbar(state, model, newVersion, Modifier.align(Alignment.TopCenter).openIn(1f)
                            .onSizeChanged { toolbarHeight = it.height }.testTag("camera-toolbar")) {
                            activeControl = null
                            trayOpen = false
                            panel = if (it == "filters" && panel == "filters") null else it
                        }
                        exposureFeedback?.let { Box(Modifier.viewfinderFrame(frame)) { ExposureIndicator(it, state.capabilities.exposureStep) } }
                        // Upright, the ISO row lives in the dock so nothing but the zoom badge covers the picture.
                        if (panel != "filters") LiveCameraControls(state, model, engine, activeControl, selectControl,
                            Modifier.align(Alignment.BottomCenter).padding(bottom = with(density) { controlsLift.toDp() }), showStrip = landscape,
                            presetsOpen = zoomPresetsOpen, onPresetsOpen = { zoomPresetsOpen = it })
                    }
                    AnimatedVisibility(panel == "filters", Modifier.align(Alignment.BottomCenter).padding(bottom = dockDp),
                        enter = GrainMotion.riseIn(), exit = GrainMotion.sinkOut()) {
                        FilterTray(state.luts, state.selectedLut, state.filter.strength, !state.busy && !state.recording,
                            maxHeight = (maxHeight - 56.dp - dockDp).coerceAtLeast(48.dp), compact = maxHeight - dockDp < 360.dp,
                            onSelect = model::selectLut,
                            onStrength = { value -> model.changeFilter { it.copy(strength = value) } },
                            onStrengthFinished = model::saveFilterStrength, onImport = openLut,
                            onMore = { panel = "filter" }, onClose = { panel = null })
                    }
                    if (landscape) AnimatedVisibility(trayOpen, Modifier.align(Alignment.BottomCenter).padding(12.dp).widthIn(max = 420.dp),
                        enter = GrainMotion.riseIn(), exit = GrainMotion.sinkOut()) { ControlsPanel(state, model, { trayOpen = false }, Modifier) }
                }
            }
            if (landscape) Row(Modifier.fillMaxSize()) {
                preview(Modifier.weight(1f).fillMaxHeight())
                CameraDock(state, model, shutter, openGallery, Modifier.width(164.dp).fillMaxHeight(), true, trayOpen, tray)
            } else Box(Modifier.fillMaxSize()) {
                preview(Modifier.fillMaxSize())
                CameraDock(state, model, shutter, openGallery, Modifier.align(Alignment.BottomCenter).fillMaxWidth().onSizeChanged { dockHeight = it.height },
                    false, trayOpen, tray, { shutterHeight = it }) {
                    // The row keeps its place without a camera, so the viewfinder does not resize when one appears.
                    LiveControlStrip(state, model, engine, activeControl, selectControl,
                        Modifier.graphicsLayer { alpha = if (permitted && state.cameraError == null) 1f else 0f })
                }
                // Like iOS, the panel rises from just above the shutter over the ISO row and mode capsule it hides.
                AnimatedVisibility(trayOpen, Modifier.align(Alignment.BottomCenter)
                    .padding(bottom = with(density) { (shutterHeight ?: 112.dp.roundToPx()).toDp() }).padding(horizontal = 12.dp),
                    enter = GrainMotion.riseIn(), exit = GrainMotion.sinkOut()) { ControlsPanel(state, model, { trayOpen = false }, Modifier) }
            }
        }
    }
    panel?.takeUnless { it == "filters" }?.let {
        ControlsSheet(it, state, model, newVersion, openLut, {
            panel = null; activeControl = null; model.pausePreview()
            if (tw.luma.camera.BuildConfig.UPDATE_FEED_URL.isNotBlank()) updateModel.check()
            updatesOpen = true
        }) { panel = if (it == "filter") "filters" else null }
    }
}

/** Fills the viewfinder and lays its content out in [frame], the part the photo or video keeps; the rest stays black. */
private fun Modifier.viewfinderFrame(frame: IntRect) = layout { measurable, constraints ->
    val placeable = measurable.measure(Constraints.fixed(frame.width, frame.height))
    layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(frame.left, frame.top) }
}

private data class FocusFeedback(val request: Int, val point: Offset, val outcome: FocusOutcome? = null)
private data class ExposureFeedback(val point: Offset, val index: Int)

@Composable
private fun ExposureIndicator(feedback: ExposureFeedback, step: Float) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val width = with(density) { 110.dp.toPx() }
        val height = with(density) { 48.dp.toPx() }
        val x = (feedback.point.x + with(density) { 40.dp.toPx() }).coerceIn(0f, (with(density) { maxWidth.toPx() } - width).coerceAtLeast(0f))
        val y = (feedback.point.y - height / 2).coerceIn(0f, (with(density) { maxHeight.toPx() } - height).coerceAtLeast(0f))
        Text("☀ %+.1f EV".format(Locale.US, feedback.index * step),
            Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }.testTag("exposure-feedback")
                .background(Color.Black.copy(alpha = .65f), CircleShape).padding(horizontal = 10.dp, vertical = 8.dp),
            color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun FocusIndicator(feedback: FocusFeedback, onFinished: () -> Unit) {
    val label = when (feedback.outcome) {
        null -> "對焦中"
        FocusOutcome.FOCUSED -> "已對焦"
        FocusOutcome.NOT_FOCUSED -> "請再點一次"
        FocusOutcome.METERED -> "已測光"
        FocusOutcome.UNAVAILABLE -> "此鏡頭不支援"
    }
    val color = if (feedback.outcome == FocusOutcome.NOT_FOCUSED || feedback.outcome == FocusOutcome.UNAVAILABLE) Color.White else MaterialTheme.colorScheme.primary
    val scale = remember { Animatable(1.16f) }
    val opacity = remember { Animatable(1f) }
    val finish by rememberUpdatedState(onFinished)
    LaunchedEffect(feedback.outcome) {
        if (feedback.outcome == null) {
            scale.animateTo(1f, tween(150, easing = FastOutSlowInEasing))
        } else {
            val succeeded = feedback.outcome == FocusOutcome.FOCUSED || feedback.outcome == FocusOutcome.METERED
            scale.animateTo(if (succeeded) .9f else 1.08f, tween(140, easing = FastOutSlowInEasing))
            delay(250L)
            opacity.animateTo(0f, tween(160))
            finish()
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val extent = with(density) { 80.dp.toPx() }
        val maxX = (with(density) { maxWidth.toPx() } - extent).coerceAtLeast(0f)
        val maxY = (with(density) { maxHeight.toPx() } - extent).coerceAtLeast(0f)
        Box(Modifier.offset { IntOffset((feedback.point.x - extent / 2).coerceIn(0f, maxX).roundToInt(), (feedback.point.y - extent / 2).coerceIn(0f, maxY).roundToInt()) }
            .size(80.dp).testTag("focus-indicator").semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
            Box(Modifier.size(64.dp).graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
                alpha = opacity.value
            }.border(1.5.dp, color, RoundedCornerShape(8.dp)))
        }
    }
}

@Composable
private fun PreviewArea(state: CameraUiState, model: CameraViewModel, view: PreviewView, granted: Boolean, frame: IntRect, modifier: Modifier, permission: () -> Unit, retry: () -> Unit, appSettings: () -> Unit) {
    Box(modifier.background(Color.Black).testTag("viewfinder"), contentAlignment = Alignment.Center) {
        if (granted) {
            // The picture fades up from black when the camera starts or restarts, instead of popping in.
            val veil by animateFloatAsState(if (state.ready) 0f else 1f, if (state.ready) GrainMotion.enter(360) else snap(), label = "preview-veil")
            Box(Modifier.viewfinderFrame(frame).testTag("viewfinder-frame")) {
                AndroidView(factory = { view }, modifier = Modifier.fillMaxSize().semantics { contentDescription = "相機即時預覽，可點擊對焦、左右滑動或雙指變焦" })
                if (veil > 0f) Box(Modifier.fillMaxSize().graphicsLayer { alpha = veil }.background(Color.Black))
                if (state.grid && state.ready) Canvas(Modifier.fillMaxSize()) {
                    for (i in 1..2) {
                        drawLine(Color.White.copy(alpha = .2f), Offset(size.width * i / 3, 0f), Offset(size.width * i / 3, size.height), 1.dp.toPx())
                        drawLine(Color.White.copy(alpha = .2f), Offset(0f, size.height * i / 3), Offset(size.width, size.height * i / 3), 1.dp.toPx())
                    }
                }
            }
            if (!state.ready && state.cameraError == null) CircularProgressIndicator(Modifier.size(28.dp), color = Color.White)
            state.cameraError?.let { error -> Column(Modifier.padding(24.dp).background(MaterialTheme.colorScheme.surface, RoundedCornerShape(20.dp)).padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("相機暫時無法使用", style = MaterialTheme.typography.titleMedium)
                Text(error, Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.bodySmall)
                Button(onClick = retry, enabled = !state.busy && !state.recording) { Text("重新啟動相機") }
            } }
        } else Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("允許相機，開始拍攝", style = MaterialTheme.typography.titleLarge)
            Text("照片與影片儲存在手機內。", Modifier.padding(vertical = 16.dp))
            Button(onClick = permission) { Text("允許使用相機") }
            TextButton(onClick = appSettings) { Text("開啟權限設定") }
        }
        if (state.ready) Box(Modifier.size(1.dp).testTag("camera-ready"))
        if (state.capture.manual && state.ready && !state.recording) ActualCaptureBadge(model, Modifier.align(Alignment.TopCenter).padding(top = 72.dp).background(Color.Black.copy(alpha = .55f), CircleShape).padding(horizontal = 12.dp, vertical = 6.dp))
    }
}

@Composable
private fun ActualCaptureBadge(model: CameraViewModel, modifier: Modifier) {
    val actual by model.actualCapture.collectAsStateWithLifecycle()
    Text("ISO ${actual.iso ?: "—"}  ·  ${shutterLabel(actual.shutterNs)}", modifier, color = Color.White, style = MaterialTheme.typography.labelSmall)
}

@Composable
private fun RecordingClock(model: CameraViewModel, status: RecordingStatus) {
    val time by model.recordingTime.collectAsStateWithLifecycle()
    Text(when (status) {
        RecordingStatus.STARTING -> "準備錄影"
        RecordingStatus.STOPPING -> "儲存中"
        else -> time
    }, color = Color.White, modifier = Modifier.testTag("recording-time"), fontWeight = FontWeight.SemiBold)
}

@Composable
private fun CameraToolbar(state: CameraUiState, model: CameraViewModel, newVersion: String?, modifier: Modifier, panel: (String) -> Unit) {
    NativeCameraToolbar(state, modifier, panel = panel, updateAvailable = newVersion != null,
        onFlash = { model.changeCapture { it.copy(flash = it.flash.next()) } }) { RecordingClock(model, state.recordingStatus) }
}

@Composable
internal fun NativeCameraToolbar(state: CameraUiState, modifier: Modifier = Modifier, panel: (String) -> Unit, updateAvailable: Boolean = false, onFlash: () -> Unit = {}, clock: @Composable () -> Unit) {
    // Like iOS: the film on the left and flash with settings in one glass capsule on the right, floating on black.
    Row(modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (state.recording) Surface(shape = CircleShape, color = Color(0xFFE43F45)) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(6.dp).background(Color.White, CircleShape)); Spacer(Modifier.width(7.dp))
                    clock()
                }
            } else Surface(onClick = { panel("filters") }, shape = CircleShape, color = GrainSurfaces.glass,
                border = BorderStroke(1.dp, GrainSurfaces.glassEdge), enabled = !state.busy,
                modifier = Modifier.height(48.dp).testTag("filter-picker").semantics {
                    contentDescription = "選擇底片 ${state.filter.lut?.title ?: NO_FILTER_LABEL}"
                }) {
                Row(Modifier.padding(start = 14.dp, end = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                    CameraGlyph("lut", Modifier.size(16.dp).cameraControlRotation()); Spacer(Modifier.width(7.dp))
                    Text(state.filter.lut?.title?.removePrefix("富士 ") ?: NO_FILTER_LABEL, Modifier.weight(1f, fill = false), color = Color.White,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
                    if (state.rawShot) RawTag(Modifier.padding(start = 6.dp))
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        Row(Modifier.background(GrainSurfaces.glass, CircleShape).border(1.dp, GrainSurfaces.glassEdge, CircleShape),
            verticalAlignment = Alignment.CenterVertically) {
            if (state.mode == CaptureMode.VIDEO) Surface(color = Color.Transparent, shape = CircleShape, modifier = Modifier.width(56.dp).height(48.dp),
                onClick = { panel("settings") }, enabled = !state.recording) {
                Box(contentAlignment = Alignment.Center) { Text(state.videoQuality, Modifier.cameraControlRotation(), color = Color.White, style = MaterialTheme.typography.labelMedium) }
            } else {
                val flashUsable = FlashControl.usable(state.hasFlash, state.capture.manual)
                val flashMode = FlashControl.shown(state.capture.flash, flashUsable)
                GlassIcon("flash", FlashControl.description(flashUsable, flashMode), FlashControl.enabled(flashUsable, state.busy, state.recording),
                    selected = flashMode == FlashMode.ON, mark = if (flashMode == FlashMode.AUTO) "A" else null) { onFlash() }
            }
            GlassIcon("tune", "更多設定", !state.busy && !state.recording, badge = updateAvailable) { panel("settings") }
        }
    }
}

@Composable
private fun CameraDock(state: CameraUiState, model: CameraViewModel, shutter: () -> Unit, openGallery: () -> Unit, modifier: Modifier, landscape: Boolean,
    trayOpen: Boolean, onTray: (Boolean) -> Unit, onShutterHeight: (Int) -> Unit = {}, controls: @Composable () -> Unit = {}) {
    val enabled = !state.busy && !state.recording
    val density = LocalDensity.current
    val currentOnTray by rememberUpdatedState(onTray)
    // Like iOS, swiping up on the dock opens the controls panel and swiping down closes it.
    val swipe = Modifier.pointerInput(density) {
        val threshold = with(density) { 24.dp.toPx() }
        var travel = 0f
        detectVerticalDragGestures(onDragStart = { travel = 0f }, onDragEnd = {
            if (travel < -threshold) currentOnTray(true) else if (travel > threshold) currentOnTray(false)
        }) { change, dy -> travel += dy; change.consume() }
    }
    val more: @Composable () -> Unit = {
        Surface(onClick = { onTray(!trayOpen) }, shape = CircleShape, color = GrainSurfaces.glass, border = BorderStroke(1.dp, GrainSurfaces.glassEdge),
            modifier = Modifier.size(44.dp).testTag("controls-tray-toggle").semantics { contentDescription = "相機控制項" }) {
            Box(contentAlignment = Alignment.Center) { CameraGlyph("dots", Modifier.size(18.dp)) }
        }
    }
    val capture: @Composable () -> Unit = {
        CameraCaptureButton(state, shutter)
    }
    val gallery: @Composable () -> Unit = {
        SavedMediaButton(state.thumbnail, state.captureFeedback.savedRevision,
            state.captureFeedback.phase == tw.luma.camera.camera.PhotoPhase.SAVING || state.recordingStatus == RecordingStatus.STOPPING,
            enabled, developing = state.rawPending, developingPreview = state.rawPreview, onClick = openGallery)
    }
    // Recording together, the same button swaps which camera fills the frame.
    val flip: @Composable () -> Unit = { GlassIcon("flip", if (state.dualWanted && state.dualAvailable) "互換大小畫面" else "切換前後鏡頭",
        enabled && state.ready, glass = true, click = model::toggleFront) }
    // The ISO row and mode capsule fade under the controls panel as it rises.
    val underPanel by animateFloatAsState(if (trayOpen) 0f else 1f, if (trayOpen) GrainMotion.exit(120) else GrainMotion.enter(240), label = "dock-under-panel")
    if (landscape) Column(modifier.openIn(1f).background(Color.Black).then(swipe).testTag("camera-dock").padding(horizontal = 22.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.SpaceEvenly) {
        ModeCapsule(state, model, enabled)
        more()
        capture()
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            gallery(); flip()
        }
        CameraStatusLine(state.message)
    } else Column(modifier.openIn(1f).then(swipe).testTag("camera-dock").padding(horizontal = 22.dp).padding(bottom = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        // The ISO row and mode capsule keep their place under the controls panel, so opening it never moves the viewfinder.
        Column(Modifier.graphicsLayer { alpha = underPanel }.then(if (trayOpen) Modifier.clearAndSetSemantics { } else Modifier)) {
            controls()
            Box(Modifier.fillMaxWidth().padding(top = 4.dp), contentAlignment = Alignment.Center) {
                ModeCapsule(state, model, enabled)
                Box(Modifier.align(Alignment.CenterEnd)) { more() }
            }
        }
        Column(Modifier.onSizeChanged { onShutterHeight(it.height + with(density) { 4.dp.roundToPx() }) }.padding(top = 8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                gallery(); capture(); flip()
            }
            CameraStatusLine(state.message)
        }
    }
}

/** Photo and video in one glass capsule, the chosen one lit gold like iOS. */
@Composable
private fun ModeCapsule(state: CameraUiState, model: CameraViewModel, enabled: Boolean) {
    Row(Modifier.background(GrainSurfaces.glass, CircleShape).border(1.dp, GrainSurfaces.glassEdge, CircleShape).padding(4.dp)) {
        CaptureMode.entries.forEach { mode ->
            val selected = state.mode == mode
            Surface(onClick = { model.mode(mode) }, enabled = enabled, shape = CircleShape,
                color = if (selected) Color.White.copy(alpha = .18f) else Color.Transparent,
                modifier = Modifier.height(40.dp).testTag(if (mode == CaptureMode.PHOTO) "mode-photo" else "mode-video")) {
                Box(Modifier.padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
                    Text(if (mode == CaptureMode.PHOTO) "照片" else "錄影", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge,
                        color = if (selected) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = if (enabled) .75f else .4f))
                }
            }
        }
    }
}

/** Like iOS 26 and 27, labelled tiles on glass; the ratios open under 比例. */
@Composable
private fun ControlsPanel(state: CameraUiState, model: CameraViewModel, close: () -> Unit, modifier: Modifier) {
    var ratios by rememberSaveable { mutableStateOf(false) }
    val enabled = !state.busy && !state.recording
    val photo = state.mode == CaptureMode.PHOTO
    Surface(modifier.fillMaxWidth().testTag("controls-tray"), shape = RoundedCornerShape(30.dp), color = GrainSurfaces.glass,
        border = BorderStroke(1.dp, GrainSurfaces.glassEdge)) {
        Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 14.dp)) {
            // No pressed highlight: the bar is only a handle, and a grey band across the panel's top looked like a fault.
            Box(Modifier.fillMaxWidth().height(24.dp).clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = close)
                .testTag("controls-tray-close")
                .semantics { contentDescription = "收起相機控制項" }, contentAlignment = Alignment.Center) {
                Box(Modifier.size(36.dp, 4.dp).background(Color.White.copy(alpha = .38f), CircleShape))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PanelTile("ratio", "比例", state.frameAspect.label, enabled, Modifier.weight(1f).testTag("frame-aspect"), selected = ratios) { ratios = !ratios }
                // Taken back and front, a photo is a composed frame with no flash to fire, so the tile makes room.
                val together = state.dualAvailable && state.dualWanted
                if (photo && !together) {
                    val usable = FlashControl.usable(state.hasFlash, state.capture.manual)
                    val flash = when (FlashControl.shown(state.capture.flash, usable)) { FlashMode.AUTO -> "自動"; FlashMode.ON -> "開"; FlashMode.OFF -> "關" }
                    PanelTile("flash", "閃光燈", flash, FlashControl.enabled(usable, state.busy, state.recording), Modifier.weight(1f)) {
                        model.changeCapture { it.copy(flash = it.flash.next()) }
                    }
                } else if (!photo) PanelTile("mic", "錄音", if (state.recordWithAudio) "開" else "關", !state.recording, Modifier.weight(1f)) {
                    model.recordWithAudio(!state.recordWithAudio)
                }
                // Only on phones that list a front and back pair; elsewhere there is nothing to switch. Photos and videos
                // each keep their own switch.
                if (state.dualAvailable) PanelTile("dual", if (photo) "前後同拍" else "前後同錄", if (state.dualWanted) "開" else "關", enabled,
                    Modifier.weight(1f).testTag("dual-toggle").semantics { selected = state.dualWanted }) { model.dual(!state.dualWanted) }
                // Softening touches only the front camera's picture, so it appears with both cameras on.
                if (together) PanelTile("skin", "柔膚", if (state.softSkin) "開" else "關", true,
                    Modifier.weight(1f).testTag("soft-skin-toggle").semantics { selected = state.softSkin }) { model.softSkin(!state.softSkin) }
                PanelTile("grid", "格線", if (state.grid) "開" else "關", true, Modifier.weight(1f)) { model.toggleGrid() }
                if (photo) PanelTile("original", "存原圖", state.originalMode.label, !state.busy, Modifier.weight(1f).testTag("original-mode"),
                    selected = state.originalMode == OriginalMode.RAW) { model.cycleOriginalMode() }
            }
            AnimatedVisibility(ratios, enter = GrainMotion.expandIn(), exit = GrainMotion.shrinkOut()) {
                Row(Modifier.padding(top = 10.dp).fillMaxWidth().background(Color.White.copy(alpha = .1f), CircleShape).padding(4.dp)) {
                    FrameAspect.entries.forEach { aspect ->
                        val chosen = state.frameAspect == aspect
                        Surface(onClick = { model.aspect(aspect) }, enabled = enabled, shape = CircleShape,
                            color = if (chosen) Color.White.copy(alpha = .2f) else Color.Transparent,
                            modifier = Modifier.weight(1f).height(40.dp).testTag("frame-aspect-${aspect.name}").semantics { selected = chosen }) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(aspect.label, Modifier.cameraControlRotation(), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge,
                                    color = if (chosen) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = if (enabled) 1f else .4f))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PanelTile(icon: String, title: String, value: String, enabled: Boolean, modifier: Modifier, selected: Boolean = false, click: () -> Unit) {
    val tint = when {
        selected -> MaterialTheme.colorScheme.primary
        enabled -> Color.White
        else -> Color.White.copy(alpha = .4f)
    }
    Surface(onClick = click, enabled = enabled, shape = RoundedCornerShape(18.dp),
        color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = .2f) else Color.White.copy(alpha = .1f),
        modifier = modifier.height(78.dp)) {
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            CameraGlyph(icon, Modifier.size(22.dp).cameraControlRotation(), tint)
            Text(title, Modifier.padding(top = 2.dp), color = tint.copy(alpha = tint.alpha * .75f), maxLines = 1, style = MaterialTheme.typography.labelSmall)
            Text(value, color = tint, fontWeight = FontWeight.Bold, maxLines = 1, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun GlassIcon(icon: String, description: String, enabled: Boolean = true, selected: Boolean = false, badge: Boolean = false, mark: String? = null,
    glass: Boolean = false, click: () -> Unit) {
    Surface(onClick = click, enabled = enabled, shape = CircleShape,
        color = if (selected) Color.Black.copy(alpha = .22f) else if (glass) GrainSurfaces.glass else Color.Transparent,
        border = if (glass) BorderStroke(1.dp, GrainSurfaces.glassEdge) else null,
        modifier = Modifier.size(48.dp).semantics { contentDescription = description; if (badge) stateDescription = "有新版" }) {
        Box(contentAlignment = Alignment.Center) {
            CameraGlyph(icon, Modifier.size(25.dp).cameraControlRotation(), if (selected) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = if (enabled) 1f else .35f))
            if (badge) Box(Modifier.align(Alignment.TopEnd).padding(top = 9.dp, end = 9.dp).size(8.dp)
                .background(MaterialTheme.colorScheme.primary, CircleShape).testTag("update-badge"))
            if (mark != null) Text(mark, Modifier.align(Alignment.BottomEnd).padding(bottom = 7.dp, end = 8.dp),
                color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
internal fun CameraGlyph(name: String, modifier: Modifier, tint: Color = Color.White) {
    Canvas(modifier) {
        val w = size.width; val h = size.height; val stroke = Stroke(width = 1.6.dp.toPx())
        fun line(x: Float, y: Float, x2: Float, y2: Float) = drawLine(tint, Offset(w*x,h*y), Offset(w*x2,h*y2), stroke.width)
        when (name) {
            "add" -> { line(.5f,.15f,.5f,.85f); line(.15f,.5f,.85f,.5f) }
            "search" -> { drawCircle(tint, w*.28f, Offset(w*.43f,h*.43f), style = stroke); line(.65f,.65f,.88f,.88f) }
            "close" -> { line(.23f,.23f,.77f,.77f); line(.77f,.23f,.23f,.77f) }
            "play" -> drawPath(Path().apply { moveTo(w*.3f,h*.18f); lineTo(w*.8f,h*.5f); lineTo(w*.3f,h*.82f); close() }, tint)
            "pause" -> {
                drawRoundRect(tint, Offset(w*.25f,h*.2f), androidx.compose.ui.geometry.Size(w*.16f,h*.6f), androidx.compose.ui.geometry.CornerRadius(w*.025f))
                drawRoundRect(tint, Offset(w*.59f,h*.2f), androidx.compose.ui.geometry.Size(w*.16f,h*.6f), androidx.compose.ui.geometry.CornerRadius(w*.025f))
            }
            "back" -> { line(.66f,.2f,.34f,.5f); line(.34f,.5f,.66f,.8f) }
            "dots" -> for (x in listOf(.36f, .64f)) for (y in listOf(.2f, .5f, .8f)) drawCircle(tint, w*.09f, Offset(w*x,h*y))
            "ratio" -> drawRoundRect(tint, Offset(w*.25f,h*.14f), androidx.compose.ui.geometry.Size(w*.5f,h*.72f), androidx.compose.ui.geometry.CornerRadius(w*.1f), style=stroke)
            "skin" -> {
                drawCircle(tint, w*.3f, Offset(w*.44f,h*.56f), style = stroke)
                line(.8f,.1f,.8f,.38f); line(.66f,.24f,.94f,.24f)
            }
            "dual" -> {
                drawRoundRect(tint, Offset(w*.22f,h*.1f), androidx.compose.ui.geometry.Size(w*.56f,h*.8f), androidx.compose.ui.geometry.CornerRadius(w*.1f), style=stroke)
                drawRoundRect(tint, Offset(w*.31f,h*.2f), androidx.compose.ui.geometry.Size(w*.2f,h*.27f), androidx.compose.ui.geometry.CornerRadius(w*.05f))
            }
            "grid" -> {
                drawRoundRect(tint, Offset(w*.12f,h*.12f), androidx.compose.ui.geometry.Size(w*.76f,h*.76f), androidx.compose.ui.geometry.CornerRadius(w*.1f), style=stroke)
                line(.37f,.12f,.37f,.88f); line(.63f,.12f,.63f,.88f); line(.12f,.37f,.88f,.37f); line(.12f,.63f,.88f,.63f)
            }
            "original" -> {
                drawRoundRect(tint, Offset(w*.3f,h*.3f), androidx.compose.ui.geometry.Size(w*.56f,h*.56f), androidx.compose.ui.geometry.CornerRadius(w*.1f), style=stroke)
                drawPath(Path().apply { moveTo(w*.7f,h*.14f); lineTo(w*.24f,h*.14f); quadraticTo(w*.14f,h*.14f,w*.14f,h*.24f); lineTo(w*.14f,h*.7f) }, tint, style = stroke)
            }
            "mic" -> {
                drawRoundRect(tint, Offset(w*.37f,h*.1f), androidx.compose.ui.geometry.Size(w*.26f,h*.46f), androidx.compose.ui.geometry.CornerRadius(w*.13f), style=stroke)
                drawArc(tint, 0f, 180f, false, Offset(w*.24f,h*.28f), androidx.compose.ui.geometry.Size(w*.52f,h*.44f), style=stroke)
                line(.5f,.72f,.5f,.88f); line(.36f,.88f,.64f,.88f)
            }
            "check" -> { line(.18f,.51f,.4f,.73f); line(.4f,.73f,.82f,.27f) }
            "edit" -> {
                drawPath(Path().apply { moveTo(w*.18f,h*.7f); lineTo(w*.68f,h*.2f); lineTo(w*.8f,h*.32f); lineTo(w*.3f,h*.82f); lineTo(w*.18f,h*.82f); close() }, tint, style = stroke)
                line(.6f,.28f,.72f,.4f)
            }
            "flash" -> drawPath(Path().apply { moveTo(w*.6f,h*.07f); lineTo(w*.22f,h*.55f); lineTo(w*.48f,h*.55f); lineTo(w*.4f,h*.93f); lineTo(w*.8f,h*.42f); lineTo(w*.55f,h*.42f); close() }, tint, style = stroke)
            "tune" -> { for ((y,x) in listOf(.24f to .32f,.5f to .68f,.76f to .4f)) { line(.1f,y,.9f,y); drawCircle(Color.Black, w*.09f, Offset(w*x,h*y)); drawCircle(tint, w*.09f, Offset(w*x,h*y), style = stroke) } }
            "lut" -> { drawCircle(tint,w*.24f,Offset(w*.36f,h*.36f),style=stroke); drawCircle(tint,w*.24f,Offset(w*.64f,h*.36f),style=stroke); drawCircle(tint,w*.24f,Offset(w*.5f,h*.65f),style=stroke) }
            "flip" -> { drawRoundRect(tint, Offset(w*.12f,h*.22f), androidx.compose.ui.geometry.Size(w*.76f,h*.59f), androidx.compose.ui.geometry.CornerRadius(w*.13f), style=stroke); drawArc(tint,35f,270f,false,Offset(w*.32f,h*.35f),androidx.compose.ui.geometry.Size(w*.36f,h*.36f),style=stroke); line(.67f,.48f,.67f,.35f); line(.67f,.48f,.54f,.48f) }
            else -> { drawRoundRect(tint,Offset(w*.1f,h*.15f),androidx.compose.ui.geometry.Size(w*.8f,h*.7f),androidx.compose.ui.geometry.CornerRadius(w*.1f),style=stroke); line(.13f,.7f,.38f,.46f); line(.38f,.46f,.57f,.65f); line(.57f,.65f,.72f,.5f); line(.72f,.5f,.87f,.68f); drawCircle(tint,w*.06f,Offset(w*.7f,h*.34f)) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ControlsSheet(panel: String, state: CameraUiState, model: CameraViewModel, newVersion: String?, importLut: () -> Unit, updates: () -> Unit, dismiss: () -> Unit) {
    val uriHandler = LocalUriHandler.current
    ModalBottomSheet(onDismissRequest = dismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 32.dp)) {
            val caps = state.capabilities
            Text(if (panel == "filter") "調色與濾鏡資訊" else "設定", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(16.dp))
            when (panel) {
                "filter" -> {
                    state.luts.find { it.id == state.selectedLut }?.let { entry ->
                        Text(entry.lut.title, style = MaterialTheme.typography.titleMedium)
                        entry.description?.let { Text(it, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp)) }
                        if (entry.sourceUrl != null || entry.licenseUrl != null) Row {
                            entry.sourceUrl?.let { url -> TextButton(onClick = {
                                runCatching { uriHandler.openUri(url) }.onFailure { model.message("無法開啟來源網頁") }
                            }) { Text("作者與來源") } }
                            entry.licenseUrl?.let { url -> TextButton(onClick = {
                                runCatching { uriHandler.openUri(url) }.onFailure { model.message("無法開啟授權網頁") }
                            }) { Text("授權說明") } }
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                    SoftwareWhiteBalanceSliders(state.filter, !state.busy, model::changeFilter)
                    TextButton(onClick = { model.changeFilter { tw.luma.camera.camera.WhiteBalanceControls.reset(it) } }) { Text("重設冷暖與色偏") }
                    Text("影像亮度：%+.1f EV".format(Locale.US, state.filter.brightnessEv))
                    Slider(state.filter.brightnessEv, { value -> model.changeFilter { it.copy(brightnessEv = value) } }, valueRange = -2f..2f)
                    if (state.filter.lut != null) {
                        Spacer(Modifier.height(16.dp)); Text("LUT 輸入色彩", style = MaterialTheme.typography.titleMedium)
                        LutEncoding.entries.forEach { encoding -> Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(state.filter.encoding == encoding, { model.changeFilter { it.copy(encoding = encoding) } })
                            TextButton(onClick = { model.changeFilter { it.copy(encoding = encoding) } }) { Text(encoding.label) }
                        } }
                        if (state.luts.any { it.id == state.selectedLut && it.imported }) TextButton(onClick = { model.deleteSelectedLut(); dismiss() }) { Text("移除這個匯入 LUT") }
                    }
                }
                else -> {
                    if (state.mode == CaptureMode.VIDEO) {
                        Text("${state.videoQuality} · SDR · 即時 LUT", style = MaterialTheme.typography.titleMedium)
                        ToggleRow("錄製聲音", state.recordWithAudio, !state.recording, model::recordWithAudio)
                    }
                    if (caps.awbLock && state.capture.kelvin == null && state.capture.wbMode == android.hardware.camera2.CaptureRequest.CONTROL_AWB_MODE_AUTO) {
                        ToggleRow("鎖定自動白平衡", state.capture.wbLocked, !state.capture.manual) { checked -> model.changeCapture { it.copy(wbLocked = checked) } }
                    }
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("存原圖", Modifier.weight(1f))
                        OriginalMode.entries.forEach { mode ->
                            FilterChip(state.originalMode == mode, { model.originalMode(mode) }, { Text(mode.label) }, enabled = !state.busy, colors = grainChipColors())
                        }
                    }
                    ToggleRow("顯示構圖格線", state.grid) { model.toggleGrid() }
                    OutlinedButton(onClick = importLut, enabled = !state.busy && !state.recording) { Text("匯入 LUT") }
                    OutlinedButton(onClick = updates, enabled = !state.busy && !state.recording, modifier = Modifier.testTag("open-updates")) { Text(tw.luma.camera.update.UpdatePrompt.entryLabel(newVersion)) }
                    Spacer(Modifier.height(16.dp))
                    var deviceInfo by remember { mutableStateOf(false) }
                    TextButton(onClick = { deviceInfo = !deviceInfo }, modifier = Modifier.testTag("device-info-toggle")) {
                        Text("裝置資訊 ${if (deviceInfo) "▴" else "▾"}")
                    }
                    AnimatedVisibility(deviceInfo, enter = GrainMotion.expandIn(), exit = GrainMotion.shrinkOut()) { Column {
                        Text("Grain ${tw.luma.camera.BuildConfig.VERSION_NAME} · ${android.os.Build.MODEL} · Android ${android.os.Build.VERSION.RELEASE}",
                            style = MaterialTheme.typography.bodySmall)
                        val wb = when (caps.whiteBalanceBackend) {
                            tw.luma.camera.camera.WhiteBalanceBackend.CCT -> "直接 CCT · ${caps.cctRange?.lower}–${caps.cctRange?.upper} K"
                            tw.luma.camera.camera.WhiteBalanceBackend.GAINS -> "Camera2 RGGB · 2000–10000 K（估算）"
                            tw.luma.camera.camera.WhiteBalanceBackend.GRADING -> "冷暖調色"
                        }
                        val wbResult = if (caps.whiteBalanceBackend != tw.luma.camera.camera.WhiteBalanceBackend.GAINS) "" else "\n白平衡回報：${when {
                            state.capture.kelvin == null -> if (state.actual.manualWbReady) "已就緒" else "等待鏡頭"
                            state.actual.manualWbApplied == true && state.actual.manualWbTargetKelvin == state.capture.kelvin -> "已套用"
                            state.actual.manualWbApplied == false -> "與設定不一致"
                            else -> "等待鏡頭"
                        }}"
                        Text("鏡頭 ID：${caps.id.ifBlank { "尚未連接" }}\n手動快門／ISO：${if (caps.manualSensor) "支援" else "未提供"}\n光圈：${if (caps.apertures.isEmpty()) "未回報" else if (caps.apertures.size == 1) "固定 f/${caps.apertures[0]}" else caps.apertures.joinToString { "f/$it" }}\n色溫控制：$wb$wbResult\n變焦範圍：${ZoomControls.short(state.minZoom)}×–${ZoomControls.short(state.maxZoom)}×\n前後同錄：${when (state.dualLenses) {
                            null -> "尚未檢查"
                            "" -> "不支援"
                            else -> "支援 · 鏡頭 ${state.dualLenses}"
                        }}",
                            Modifier.padding(vertical = 12.dp).testTag("device-info"), style = MaterialTheme.typography.bodyMedium)
                        Text("照片：Pictures/Grain\n編輯：Pictures/Grain Edits\n影片：Movies/Grain\n轉檔影片：Movies/Grain Edits", style = MaterialTheme.typography.bodySmall)
                    } }
                }
            }
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked, onChange, enabled = enabled)
    }
}
