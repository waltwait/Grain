package tw.luma.camera.ui

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import tw.luma.camera.LutEntry
import tw.luma.camera.editor.AdjustTools
import tw.luma.camera.editor.FilterChoice
import tw.luma.camera.editor.PhotoEditorUiState
import tw.luma.camera.editor.PhotoEditorViewModel
import tw.luma.camera.editor.PhotoPreviewView
import tw.luma.camera.lut.FilterGroup
import kotlin.math.roundToInt

internal object EditorHorizontalScroll : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) = Offset(available.x, 0f)
    override suspend fun onPostFling(consumed: Velocity, available: Velocity) = Velocity(available.x, 0f)
}

@Composable
internal fun PhotoEditorBody(state: PhotoEditorUiState, model: PhotoEditorViewModel, entries: List<LutEntry>,
    retryPhoto: () -> Unit, onSaved: (Uri) -> Unit, modifier: Modifier) {
    BoxWithConstraints(modifier) {
        val panelHeight = minOf(280.dp, maxHeight * .42f)
        if (maxWidth >= 700.dp && maxWidth > maxHeight) {
            Row(Modifier.fillMaxSize()) {
                EditorPreview(state, model, retryPhoto, onSaved, Modifier.weight(1f).fillMaxHeight())
                EditorPanel(state, entries, model, Modifier.width(320.dp).fillMaxHeight())
            }
        } else Column(Modifier.fillMaxSize()) {
            EditorPreview(state, model, retryPhoto, onSaved, Modifier.weight(1f).fillMaxWidth())
            EditorPanel(state, entries, model, Modifier.fillMaxWidth().heightIn(max = panelHeight))
        }
    }
}

@Composable
private fun EditorPreview(state: PhotoEditorUiState, model: PhotoEditorViewModel,
    retryPhoto: () -> Unit, onSaved: (Uri) -> Unit, modifier: Modifier) {
    var retry by rememberSaveable { mutableIntStateOf(0) }
    Box(modifier, contentAlignment = Alignment.Center) {
        val bitmap = state.bitmap
        if (bitmap != null) {
            key(retry) { PhotoPreview(state, model, Modifier.fillMaxSize()) }
            if (state.rawShot != null) Box(Modifier.align(Alignment.TopStart).padding(8.dp)
                .background(Color.Black.copy(alpha = PHOTO_OVERLAY_SCRIM_ALPHA), RoundedCornerShape(12.dp))
                .padding(horizontal = 10.dp, vertical = 8.dp).testTag("editor-raw")) { RawTag() }
            Row(Modifier.align(Alignment.TopEnd).padding(8.dp).background(Color.Black.copy(alpha = PHOTO_OVERLAY_SCRIM_ALPHA), RoundedCornerShape(12.dp))) {
                TextButton(onClick = model::compare, enabled = state.canEdit,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("editor-compare").semantics { selected = state.selection.comparing }) {
                    Text(if (state.selection.comparing) "濾鏡" else "原圖")
                }
            }
            state.message?.let { message ->
                Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = .7f)).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(message, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = {
                        when {
                            state.retriesDevelop -> model.retryDevelop()
                            state.canSave -> model.save(onSaved)
                            else -> retry++
                        }
                    }, enabled = !state.saving, modifier = Modifier.testTag("editor-message-retry")) { Text("重試") }
                }
            }
        } else if (state.loading) CircularProgressIndicator(Modifier.size(28.dp))
        else Column(horizontalAlignment = Alignment.CenterHorizontally) {
            state.error?.let { Text(it, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium) }
            FilledTonalButton(onClick = retryPhoto, modifier = Modifier.testTag("editor-preview-retry")) {
                Text("重試")
            }
        }
    }
}

@Composable
private fun PhotoPreview(state: PhotoEditorUiState, model: PhotoEditorViewModel, modifier: Modifier) {
    val lifecycle = LocalLifecycleOwner.current
    var view by remember { mutableStateOf<PhotoPreviewView?>(null) }
    AndroidView(factory = { context -> PhotoPreviewView(context, model::presented,
        { revision -> model.previewError(revision, "預覽暫時無法顯示") }).also { view = it } },
        modifier = modifier.testTag("photo-editor-preview").semantics {
            contentDescription = "照片濾鏡預覽"
            stateDescription = if (state.selection.comparing) "原圖" else "濾鏡預覽"
        }, onRelease = { it.releasePreview() }, update = {
            state.bitmap?.let { bitmap -> it.submit(bitmap, state.selection.previewSettings, state.selection.revision, state.previewLinear) }
        })
    DisposableEffect(view, lifecycle) {
        val surface = view
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) surface?.onResume()
            if (event == Lifecycle.Event.ON_PAUSE) surface?.onPause()
        }
        lifecycle.lifecycle.addObserver(observer)
        if (lifecycle.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) surface?.onResume()
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }
}

private enum class EditorTab { FILTER, ADJUST }

/** The bottom panel: 「濾鏡」 and, for one photo, 「調整」, with the film's name in gold on the right. */
@Composable
private fun EditorPanel(state: PhotoEditorUiState, entries: List<LutEntry>, model: PhotoEditorViewModel, modifier: Modifier) {
    val selection = state.selection
    val active = remember(entries, selection.selectedId) { entries.find { it.id == selection.selectedId } }
    val adjustable = AdjustTools.visible(state.sources.size)
    var tab by rememberSaveable { mutableStateOf(EditorTab.FILTER) }
    val shown = if (adjustable) tab else EditorTab.FILTER
    // Kept here, not in each tab's body, so going to the other tab and back keeps them.
    var adjustTool by rememberSaveable { mutableStateOf<String?>(null) }
    var group by rememberSaveable { mutableStateOf(FilterGroup.initial(entries, selection.selectedId)) }
    // Only when the picker opens: following every change would pull the group away while the user browses another one.
    LaunchedEffect(selection.chosen.isEmpty()) { active?.let { group = FilterGroup.of(it) } }
    // Keep horizontal filter gestures inside this panel, even at the carousel's ends.
    Surface(modifier.nestedScroll(EditorHorizontalScroll), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 4.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = if (shown == EditorTab.FILTER) 8.dp else 16.dp),
                verticalAlignment = Alignment.CenterVertically) {
                EditorTabButton("濾鏡", shown == EditorTab.FILTER, "editor-tab-filter") { tab = EditorTab.FILTER }
                if (adjustable) EditorTabButton("調整", shown == EditorTab.ADJUST, "editor-tab-adjust") { tab = EditorTab.ADJUST }
                Text(FilterChoice.summary(selection.chosen.size, state.sources.size, active?.let(FilterGroup::title), NO_FILTER_LABEL),
                    Modifier.weight(1f).padding(start = 8.dp).testTag("editor-filter-summary"), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.End,
                    color = if (FilterChoice.atLimit(selection.chosen.size, state.sources.size)) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.titleSmall)
                if (shown == EditorTab.FILTER) TextButton(onClick = { model.selectLut(null) }, enabled = state.canEdit,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("editor-original").semantics { selected = selection.chosen.isEmpty() }) { Text(NO_FILTER_LABEL) }
            }
            if (shown == EditorTab.FILTER) EditorFilters(state, entries, model, active, group) { group = it }
            else EditorAdjust(state, model, adjustTool) { adjustTool = it }
        }
    }
}

/** A tab in the panel's title row: gold with a short gold underline when chosen. */
@Composable
private fun EditorTabButton(text: String, chosen: Boolean, tag: String, onClick: () -> Unit) {
    val gold = MaterialTheme.colorScheme.primary
    Surface(onClick = onClick, shape = RoundedCornerShape(10.dp), color = Color.Transparent,
        modifier = Modifier.heightIn(min = 48.dp).testTag(tag).semantics { selected = chosen }) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            Text(text, style = MaterialTheme.typography.titleSmall,
                color = if (chosen) gold else MaterialTheme.colorScheme.onSurface.copy(alpha = .62f))
            Box(Modifier.padding(top = 3.dp).width(14.dp).height(2.dp).background(if (chosen) gold else Color.Transparent, CircleShape))
        }
    }
}

@Composable
private fun EditorAdjust(state: PhotoEditorUiState, model: PhotoEditorViewModel, chosenName: String?, onChoose: (String) -> Unit) {
    val shot = state.rawShot
    val tools = AdjustTools.tools(shot)
    // Another photo may not have the tool chosen last: start from its first.
    val tool = tools.firstOrNull { it.name == chosenName } ?: tools.first()
    val adjustment = state.selection.adjustment
    PhotoAdjustPanel(tools, tool, AdjustTools.value(tool, adjustment, shot), { AdjustTools.label(it, AdjustTools.value(it, adjustment, shot)) },
        { AdjustTools.shortLabel(it, AdjustTools.value(it, adjustment, shot)) },
        AdjustTools.range(tool, shot), AdjustTools.isDefault(tool, adjustment, shot), state.canEdit,
        { onChoose(it.name) }, { model.adjust(tool, it) }, { model.resetTool(tool) })
}

@Composable
private fun EditorFilters(state: PhotoEditorUiState, entries: List<LutEntry>, model: PhotoEditorViewModel, active: LutEntry?,
    group: FilterGroup, onGroup: (FilterGroup) -> Unit) {
    val selection = state.selection
    val visible = remember(entries, group) { group.entries(entries) }
    LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        items(FilterGroup.entries) { item ->
            FilterChip(item == group, { onGroup(item) }, { Text(item.label) }, enabled = state.canEdit, colors = grainChipColors(),
                modifier = Modifier.heightIn(min = 48.dp).testTag("editor-group-${item.name}"))
        }
    }
    if (visible.isEmpty()) Box(Modifier.fillMaxWidth().heightIn(min = 72.dp), contentAlignment = Alignment.Center) {
        Text("尚無濾鏡", style = MaterialTheme.typography.bodyMedium)
    } else key(group, visible.map { it.id }) {
        FilmPicker(visible, selection.selectedId, state.canEdit, true, { id -> if (id != null) model.toggleLut(id) }, chosen = selection.chosen.toSet())
    }
    if (active != null) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("強度", style = MaterialTheme.typography.labelMedium)
        HorizontalControlSlider(selection.filter.strength, model::strength, 0f..1f, 0, state.canEdit,
            Modifier.weight(1f).padding(horizontal = 8.dp).testTag("editor-strength").semantics { contentDescription = "濾鏡強度" })
        Text("${(selection.filter.strength * 100).roundToInt()}%", style = MaterialTheme.typography.labelMedium)
    }
}
