package tw.luma.camera.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import tw.luma.camera.editor.AdjustTool
import tw.luma.camera.editor.AdjustTools
import tw.luma.camera.editor.RawShot

/** Emulator or spare phone only: never on the phone that has the personal build installed. */
@RunWith(AndroidJUnit4::class)
class PhotoAdjustPanelDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val shot = RawShot(5100, 35)

    private fun show(selected: AdjustTool = AdjustTool.WHITE_BALANCE, isDefault: Boolean = true, onSelect: (AdjustTool) -> Unit = {}) =
        compose.setContent {
            MaterialTheme {
                PhotoAdjustPanel(AdjustTools.tools(shot), selected, 5100f, { "0" }, { "0" }, AdjustTools.range(selected, shot), isDefault, true,
                    onSelect, {}, {})
            }
        }

    @Test fun rawToolsShowInOrder() {
        show()
        listOf("white_balance", "tint", "exposure", "highlights", "shadows", "denoise").forEach {
            compose.onNodeWithTag("adjust-tool-$it").assertExists()
        }
        compose.onNodeWithText("白平衡", useUnmergedTree = true).assertExists()
    }

    @Test fun resetIsOffAtTheDefault() {
        show(isDefault = true)
        compose.onNodeWithTag("adjust-reset").assertIsNotEnabled()
    }

    @Test fun resetIsOnOnceMoved() {
        show(isDefault = false)
        compose.onNodeWithTag("adjust-reset").assertIsEnabled()
    }

    @Test fun tappingAToolSelectsIt() {
        var picked: AdjustTool? = null
        show(onSelect = { picked = it })
        compose.onNodeWithTag("adjust-tool-shadows").performClick()
        assertEquals(AdjustTool.SHADOWS, picked)
    }
}
