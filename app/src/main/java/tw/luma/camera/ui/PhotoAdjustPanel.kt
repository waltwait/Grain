package tw.luma.camera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import tw.luma.camera.editor.AdjustRange
import tw.luma.camera.editor.AdjustTool

/**
 * The 調整 tab: the chosen tool's name, gold value and 重設 over the camera's dial, and below it every tool in the
 * camera control strip's style. [label] gives each tool's current value as shown, and [shortLabel] as the strip's
 * narrow cells show it.
 */
@Composable
internal fun PhotoAdjustPanel(
    tools: List<AdjustTool>,
    selected: AdjustTool,
    value: Float,
    label: (AdjustTool) -> String,
    shortLabel: (AdjustTool) -> String,
    range: AdjustRange,
    isDefault: Boolean,
    enabled: Boolean,
    onSelect: (AdjustTool) -> Unit,
    onChange: (Float) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val gold = MaterialTheme.colorScheme.primary
    Column(modifier) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(selected.title, style = MaterialTheme.typography.labelMedium)
            Text(label(selected), Modifier.padding(start = 8.dp), color = gold, style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium, maxLines = 1)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onReset, enabled = enabled && !isDefault, modifier = Modifier.heightIn(min = 48.dp).testTag("adjust-reset")) {
                Text("重設")
            }
        }
        HorizontalControlSlider(value, onChange, range.range, range.steps, enabled,
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("adjust-slider").semantics { contentDescription = selected.title })
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp).testTag("adjust-tools"), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            tools.forEach { tool ->
                val chosen = tool == selected
                val shown = shortLabel(tool)
                Surface(onClick = { onSelect(tool) }, enabled = enabled, shape = RoundedCornerShape(10.dp), color = Color.Transparent,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("adjust-tool-${tool.name.lowercase()}").semantics {
                        this.selected = chosen
                        contentDescription = "${tool.title} ${label(tool)}"
                    }) {
                    Column(Modifier.padding(horizontal = 2.dp, vertical = 3.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center) {
                        Text(tool.title, style = MaterialTheme.typography.labelSmall, maxLines = 1,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) .62f else .4f))
                        Text(shown, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            fontWeight = FontWeight.Medium,
                            color = if (chosen && enabled) gold else MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) .95f else .5f))
                        Box(Modifier.padding(top = 3.dp).width(14.dp).height(2.dp)
                            .background(if (chosen && enabled) gold else Color.Transparent, CircleShape))
                    }
                }
            }
        }
    }
}
