# RAW 第二階段：編輯器「調整」分頁 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 只開一張照片時，編輯器底部面板多一個「調整」分頁。
- RAW（Grain 的 DNG）照片：白平衡、色偏、曝光、亮部、暗部、降噪。
- JPEG 照片：曝光、冷暖、色偏。
- 預覽跟著撥盤即時更新，存檔時用同樣的值做全解析度。

**Architecture:** 調整值分成兩組，各走最便宜的路：
- **曝光、亮部、暗部、冷暖、JPEG 色偏**放在 `FilterSettings`。`LutRenderer` 的線性路徑本來就套 `brightnessEv`；這次加上亮部／暗部的色調增益。預覽只換 uniform，不必重新顯影。存檔時 `RawDevelop.render` 經同一個 `renderTiles(linear = true)`，自動帶到這些值。
- **白平衡、RAW 色偏、降噪**放在 `RawOptions`。它們在去馬賽克或降噪就生效，所以改由新的 `RawEditSession` 處理：
  - 它在自己的 GL 執行緒上，保留 DNG、bayer texture、去馬賽克和降噪後的半尺寸影像；
  - 改白平衡從去馬賽克重做，改降噪只重做降噪；
  - 每次重做完讀回一份 `LinearPixels`，交給現有的 `PhotoPreviewView`。

**Tech Stack:** Kotlin 2.3.20、OpenGL ES 3.0（GLSL `#version 300 es`）、Compose、kotlinx.coroutines、JUnit 4。

**Spec:** `docs/superpowers/specs/2026-12-07-raw-develop-design.md` 第 6 節（已核准）。第一階段記錄見 `docs/raw-develop-phase1.md`。

## Global Constraints

- **環境**：JDK 17、minSdk 29、compile/target SDK 37。一律用 `bash tools/gradle.sh`，不跑 `clean`，不清 Gradle 快取，建置中途不改 app/test 原始碼。
- **介面文字逐字照用**：
  - 分頁「濾鏡」「調整」。
  - 工具「白平衡」「色偏」「曝光」「亮部」「暗部」「降噪」「冷暖」。
  - 按鈕「重設」；標記「RAW」。
  - 比較鍵維持「原圖」／「濾鏡」。
  - 不加操作教學、說明文字或存檔成功通知。品牌只有 FUJIFILM／KODAK／GRAIN。
- **工具順序**：
  - RAW：白平衡、色偏、曝光、亮部、暗部、降噪。
  - JPEG：曝光、冷暖、色偏。
- **重設**：白平衡回拍攝值，降噪回依 ISO 的預設，其他回 0。
- **批次**：`sources.size > 1` 時不顯示「調整」分頁，RAW 用預設顯影值。一張照片勾兩款濾鏡也算「批次」輸出，那時「調整」照樣顯示，而且每個輸出都帶調整值。
- **比較鍵**：顯示拍攝當下、不套濾鏡的樣子（RAW 用開啟時的 as-shot 影像，所有調整都不套），和 JPEG 現在不套曝光／冷暖／色偏的行為一致。
- **不能改變的行為**：
  - 相機拍照、RAW 背景佇列、相簿「看原圖」的輸出和現在一樣。
  - `FilterSettings` 的亮部／暗部只在線性路徑生效，預設 0。
- **手機驗證**：
  - S24 上只能用 `adb install -r` 裝 personal 正式簽章版。
  - **不准在這支手機上跑 `connectedDebugAndroidTest` 或裝 debug 版**。
  - `androidTest` 只編譯；沒在模擬器或備用機跑的，回報寫「只編譯、未實機」。
- **Git**：
  - 從最新的 `origin/main`（含 0.8.4 feed 更新 `d431fba`）開分支 `claude/raw-phase2-adjust`。
  - Commit 步驟只在使用者授權 commit 後做；逐檔 `git add`，不用 `-A`。
  - 訊息結尾加 `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`。
  - 不 push、不發版、不改版本號。
- **語言**：回報用繁體中文；程式註解沿用 repo 的英文風格。

## Review Focus

1. **一張照片勾兩款濾鏡**（程式走 `saveBatch`）：兩個輸出都要帶白平衡、降噪、曝光、亮部、暗部。→ Task 3 `singlePhotoBatchKeepsTheAdjustments`，Task 5 在 `saveBatch` 用 `rawFor`。
2. **快速拖白平衡**：顯影結果晚到，或比最新設定舊。畫面上的線性影像不是用目前 `selection.raw` 顯影的，就不能存檔。→ Task 3 `saveWaitsForTheDevelopedLight`。
3. **調到一半 App 被系統回收**：重開後滑桿值還在，RAW 依這些值重新顯影。→ Task 5 `draftSurvivesProcessDeath`。
4. **亮部／暗部推到極端**：亮暗不能反轉，不出現色帶或負值。→ Task 1 `toneNeverReversesBrightness`。
5. **白平衡重設**：要回到拍攝的 AsShotNeutral（`kelvin = null`），不是回到四捨五入後的 K 值。→ Task 2 `resetWhiteBalanceReturnsToTheShot`。

---

### Task 1: 亮部／暗部色調與線性路徑

**Files:**
- Modify: `app/src/main/java/tw/luma/camera/raw/RawTone.kt`
- Modify: `app/src/main/java/tw/luma/camera/gl/LutRenderer.kt`（`FilterSettings`、線性路徑 GLSL 與 uniform）
- Modify: `app/src/main/java/tw/luma/camera/storage/PhotoComment.kt`
- Test: `app/src/test/java/tw/luma/camera/raw/RawToneTest.kt`、`app/src/test/java/tw/luma/camera/storage/PhotoCommentTest.kt`、`app/src/test/java/tw/luma/camera/lut/FilterSwitchingTest.kt`、`app/src/androidTest/java/tw/luma/camera/gl/LutRendererDeviceTest.kt`（只編譯）

**Interfaces:**
- Produces:
  - `FilterSettings(..., highlights: Float = 0f, shadows: Float = 0f)`：範圍 −100..100，只在 `linear = true` 時生效。`isNoOp` 不變，因為它只用在非線性路徑。
  - `RawTone.toneGain(y: Float, highlights: Float, shadows: Float): Float`。
  - 常數 `RawTone.MID_GREY = 0.18f`、`TONE_EV = 1.5f`、`SHADOW_STOPS = 4f`、`HIGHLIGHT_STOPS = 2.5f`。

- [ ] **Step 1: 寫失敗的測試**

`RawToneTest`（`import kotlin.math.pow`）：
```kotlin
@Test fun toneLeavesMidGreyAndZeroSettingsAlone() {
    for (h in listOf(-100f, 0f, 100f)) for (s in listOf(-100f, 0f, 100f)) assertEquals(1f, RawTone.toneGain(.18f, h, s), 1e-6f)
    for (y in listOf(.001f, .05f, .18f, 1f, 8f)) assertEquals(1f, RawTone.toneGain(y, 0f, 0f), 1e-6f)
}
@Test fun shadowsMoveOnlyTheDarkEnd() {
    assertEquals(2.8284f, RawTone.toneGain(.18f / 16, 0f, 100f), 1e-3f)   // 4 stops under: the full 1.5 EV
    assertEquals(.3536f, RawTone.toneGain(.18f / 16, 0f, -100f), 1e-3f)
    assertEquals(1f, RawTone.toneGain(.18f * 4, 0f, 100f), 1e-6f)
}
@Test fun highlightsMoveOnlyTheBrightEnd() {
    assertEquals(.3536f, RawTone.toneGain(.18f * 2f.pow(2.5f), -100f, 0f), 1e-3f)
    assertEquals(1f, RawTone.toneGain(.18f / 4, -100f, 0f), 1e-6f)
}
@Test fun toneNeverReversesBrightness() {
    for (h in -100..100 step 50) for (s in -100..100 step 50) {
        var last = 0f
        for (i in 0..400) {
            val y = 1e-4f * 2f.pow(i * .05f)
            val out = y * RawTone.toneGain(y, h.toFloat(), s.toFloat())
            assertTrue("h=$h s=$s y=$y", out > last); last = out
        }
    }
}
```
`PhotoCommentTest.rawCommentRecordsTheEditorTone`：`PhotoComment.raw(FilterSettings(brightnessEv = .7f, highlights = -40f, shadows = 25f), 5200, 3, 40)` 包含 `"exposure=0.7; highlights=-40; shadows=25"`。現有的 `rawCommentRecordsDevelopValues` 不改，照樣通過。

`FilterSwitchingTest.switchingFilmKeepsTheAdjustments`：
- 起點 `FilterSettings(lut = a.lut, brightnessEv = .5f, warmth = 10f, tint = -5f, highlights = -40f, shadows = 30f)`；
- `select(..., a.id, b)` 之後這五個欄位不變。

- [ ] **Step 2: 執行，確認失敗**

Run: `bash tools/gradle.sh :app:testDebugUnitTest --tests 'tw.luma.camera.raw.RawToneTest' --tests 'tw.luma.camera.storage.PhotoCommentTest' --tests 'tw.luma.camera.lut.FilterSwitchingTest'`
Expected: 編譯失敗，`toneGain`、`highlights` 未定義。

- [ ] **Step 3: 實作 `RawTone.toneGain`、`FilterSettings` 新欄位、`PhotoComment.raw`**

色調增益（測試只釘住端點，曲線形狀在這裡定）：
```
stops = log2(max(y, 1e-6) / MID_GREY)
wS = smooth(clamp(-stops / SHADOW_STOPS, 0, 1)); wH = smooth(clamp(stops / HIGHLIGHT_STOPS, 0, 1)); smooth(t) = t·t·(3 − 2t)
gain = 2^(TONE_EV · (shadows/100 · wS + highlights/100 · wH))
```
`PhotoComment.raw`：`exposure=${filter.brightnessEv}; highlights=${filter.highlights.roundToInt()}; shadows=${filter.shadows.roundToInt()}`。拿掉「Phase 1 records 0」的註解。

- [ ] **Step 4: 執行，確認通過**

同 Step 2 的指令。Expected: PASS。

- [ ] **Step 5: `LutRenderer` 線性路徑加色調**

- GLSL 加 `uniform float uHighlights, uShadows;`，以及和 `RawTone.toneGain` 相同的 `float toneGain(float y)`。常數用 `${RawTone.MID_GREY}` 這類字串插值，跟 `KNEE` 一樣。
- `uLinear != 0` 分支的順序：
  1. `linearLight = original * exp2(uBrightness)`；
  2. `linearLight *= toneGain(dot(linearLight, vec3(0.2126, 0.7152, 0.0722)))`；
  3. 白平衡；
  4. `shoulder`。
- 設 uniform：`settings.highlights`、`settings.shadows` 原值傳入，shader 內除以 100。

`LutRendererDeviceTest.linearToneFollowsRawTone`（只編譯）：
- 用 `renderTiles(linear = true)` 渲染 1×9 的線性灰階 ramp，0.18·2^(−4..4)，設定 `highlights = -100f`；
- 輸出解回線性後，與 `y·toneGain` 再套 `shoulder` 比較，容差 2/255。

Run: `bash tools/gradle.sh :app:compileDebugKotlin :app:compileDebugAndroidTestKotlin :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL，全部 JVM 測試通過。

- [ ] **Step 6: Commit**

```bash
git add app/src/main/java/tw/luma/camera/raw/RawTone.kt app/src/main/java/tw/luma/camera/gl/LutRenderer.kt app/src/main/java/tw/luma/camera/storage/PhotoComment.kt app/src/test/java/tw/luma/camera/raw/RawToneTest.kt app/src/test/java/tw/luma/camera/storage/PhotoCommentTest.kt app/src/test/java/tw/luma/camera/lut/FilterSwitchingTest.kt app/src/androidTest/java/tw/luma/camera/gl/LutRendererDeviceTest.kt
git commit -m "Add highlight and shadow tone to the linear film path"
```

---

### Task 2: 調整工具表

**Files:**
- Create: `app/src/main/java/tw/luma/camera/editor/AdjustTools.kt`
- Test: `app/src/test/java/tw/luma/camera/editor/AdjustToolsTest.kt`

**Interfaces:**
- Consumes: `FilterSettings.highlights/shadows`（Task 1）；`RawOptions(kelvin: Int?, tint: Int, denoise: Int?)`（既有）。
- Produces（都在 `tw.luma.camera.editor`）：
  - `enum class AdjustTool(val title: String) { WHITE_BALANCE("白平衡"), TINT("色偏"), EXPOSURE("曝光"), HIGHLIGHTS("亮部"), SHADOWS("暗部"), DENOISE("降噪"), WARMTH("冷暖") }`
  - `data class RawShot(val kelvin: Int, val denoise: Int)`：RAW 照片重設時回到的拍攝值。JPEG 用 `null`。
  - `data class Adjustment(val filter: FilterSettings, val raw: RawOptions)`
  - `data class AdjustRange(val range: ClosedFloatingPointRange<Float>, val steps: Int)`：`steps` 照 Compose `Slider` 的意思，是兩端之間的格數。
  - `object AdjustTools`：
    - `visible(sourceCount: Int): Boolean`
    - `tools(shot: RawShot?): List<AdjustTool>`
    - `range(tool: AdjustTool, shot: RawShot?): AdjustRange`
    - `value(tool: AdjustTool, a: Adjustment, shot: RawShot?): Float`
    - `label(tool: AdjustTool, value: Float): String`
    - `set(tool: AdjustTool, value: Float, a: Adjustment, shot: RawShot?): Adjustment`（夾到範圍內並對齊步進）
    - `reset(tool: AdjustTool, a: Adjustment, shot: RawShot?): Adjustment`
    - `isDefault(tool: AdjustTool, a: Adjustment, shot: RawShot?): Boolean`

| 工具 | 寫入 | RAW 範圍／步進 | JPEG 範圍／步進 | 重設 |
|---|---|---|---|---|
| 白平衡 | `raw.kelvin` | 2000..10000 K／50 | — | `null` |
| 色偏 | RAW `raw.tint`；JPEG `filter.tint` | −50..50／1 | −100..100／1 | 0 |
| 曝光 | `filter.brightnessEv` | −3..3／0.1 | −2..2／0.1 | 0 |
| 亮部、暗部 | `filter.highlights`、`filter.shadows` | −100..100／1 | — | 0 |
| 降噪 | `raw.denoise` | 0..100／1 | — | `null` |
| 冷暖 | `filter.warmth` | — | −100..100／1 | 0 |

- [ ] **Step 1: 寫失敗的測試**

`shot = RawShot(5100, 35)`，`start = Adjustment(FilterSettings(), RawOptions())`：
- `rawPhotosGetSixToolsInOrder`：`tools(shot).map { it.title } == listOf("白平衡", "色偏", "曝光", "亮部", "暗部", "降噪")`
- `jpegPhotosGetExposureWarmthTint`：`tools(null).map { it.title } == listOf("曝光", "冷暖", "色偏")`
- `adjustTabOnlyForOnePhoto`：`visible(1)` true；`visible(0)`、`visible(2)` false。
- `rangesAndSteps`：上表每一格。例如白平衡 `AdjustRange(2000f..10000f, 159)`、RAW 曝光 `(-3f..3f, 59)`、JPEG 曝光 `(-2f..2f, 39)`、RAW 色偏 `(-50f..50f, 99)`、JPEG 色偏與冷暖 `(-100f..100f, 199)`、降噪 `(0f..100f, 99)`。
- `whiteBalanceShowsTheShotUntilMoved`：
  - `value(WHITE_BALANCE, start, shot) == 5100f`；
  - `set(WHITE_BALANCE, 5234f, start, shot).raw.kelvin == 5250`；
  - `label(WHITE_BALANCE, 5250f) == "5250K"`。
- `resetWhiteBalanceReturnsToTheShot`：
  - 從 `kelvin = 5250` `reset` 之後，`raw.kelvin == null`；
  - `isDefault(WHITE_BALANCE, ...)` 為 true；
  - `kelvin = 5100`（剛好等於拍攝值）時 `isDefault` 為 false。
- `denoiseDefaultsToTheIsoValue`：
  - `value(DENOISE, start, shot) == 35f`；
  - `set(DENOISE, 60f, ...).raw.denoise == 60`；
  - `reset` 後回到 `null`。
- `exposureSnapsToTenthsAndClamps`：
  - `set(EXPOSURE, .34f, start, shot).filter.brightnessEv` 為 0.3（容差 1e-6）；
  - 設 9f 時，RAW 得 3f、JPEG 得 2f。
- `toolsWriteOnlyTheirOwnField`：每個工具 `set` 之後，表上其他欄位都和 `start` 相同。特別是 RAW 色偏寫 `raw.tint = 12`、`filter.tint` 不動；JPEG 色偏寫 `filter.tint = 12f`、`raw` 不動。
- `labels`：
  - 曝光：`label(EXPOSURE, .3f) == "+0.3 EV"`、`label(EXPOSURE, 0f) == "+0.0 EV"`、`label(EXPOSURE, -1f) == "-1.0 EV"`。曝光用 `Locale.US` 的 `"%+.1f EV"`，和相機 EV 一樣。
  - 其他：`label(TINT, 12f) == "+12"`、`label(SHADOWS, 0f) == "0"`、`label(SHADOWS, -5f) == "-5"`、`label(DENOISE, 35f) == "35"`。

- [ ] **Step 2: 執行，確認失敗**

Run: `bash tools/gradle.sh :app:testDebugUnitTest --tests 'tw.luma.camera.editor.AdjustToolsTest'`
Expected: 編譯失敗，`AdjustTools` 未定義。

- [ ] **Step 3: 實作 `AdjustTools.kt`**

範圍與步進照上表。`steps = round((max − min) / step) − 1`。

- [ ] **Step 4: 執行，確認通過**

同 Step 2。Expected: PASS。

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/tw/luma/camera/editor/AdjustTools.kt app/src/test/java/tw/luma/camera/editor/AdjustToolsTest.kt
git commit -m "Add the editor adjustment tools and their ranges"
```

---

### Task 3: 編輯狀態：RAW 選項、比較、可存檔

**Files:**
- Modify: `app/src/main/java/tw/luma/camera/editor/PhotoEditSelection.kt`
- Modify: `app/src/main/java/tw/luma/camera/editor/PhotoEditorViewModel.kt`（只改 `PhotoEditorUiState`）
- Test: `app/src/test/java/tw/luma/camera/editor/PhotoEditSelectionTest.kt`、`app/src/test/java/tw/luma/camera/editor/PhotoEditorUiStateTest.kt`

**Interfaces:**
- Consumes: `Adjustment`、`RawShot`（Task 2）。
- Produces:
  - `PhotoEditSelection` 新增：
    - 欄位 `raw: RawOptions = RawOptions()`、`savedRaw: RawOptions? = null`；
    - `val adjustment: Adjustment`；
    - `fun edited(next: Adjustment): PhotoEditSelection`：值都相同而且不在比較時回傳 `this`；否則換值、`comparing = false`、`revision + 1`；
    - `fun relit(): PhotoEditSelection`：`revision + 1`，新的線性影像到了；
    - `fun rawFor(sourceCount: Int): RawOptions`：一張照片時是 `raw`，否則是 `RawOptions()`；
    - `val saved: Boolean`：`savedFilter != null && savedFilter == filter && savedRaw == raw`。
  - `canSave` 改成 `!comparing && renderedRevision == revision && (filter != savedFilter || raw != savedRaw)`。
  - `PhotoEditorUiState` 新增：
    - 欄位 `baseLinear: LinearPixels? = null`、`linearRaw: RawOptions? = null`（目前 `linear` 是用哪組選項顯影的）、`rawShot: RawShot? = null`；
    - `val previewLinear: LinearPixels?`：比較中是 `baseLinear`，否則是 `linear`。
  - `PhotoEditorUiState.canSave` 多一個條件 `(linear == null || linearRaw == selection.raw)`；單張的 `finished` 改用 `selection.saved`。

- [ ] **Step 1: 寫失敗的測試**

`PhotoEditSelectionTest`：
- `rawChangeNeedsANewFrame`：
  - `s = PhotoEditSelection(revision = 3, renderedRevision = 3)`；
  - `e = s.edited(Adjustment(s.filter, RawOptions(kelvin = 5200)))`；
  - `e.revision == 4`、`!e.canSave`、`e.presented(4).canSave`。
- `savedRawCannotBeSavedAgainUntilChanged`：
  - `savedFilter = filter`、`savedRaw = raw` 而且已呈現時，`!canSave`、`saved`；
  - 改 `raw.denoise` 之後，呈現了就 `canSave`。
- `editingTheSameValuesIsANoOp`：`s.edited(s.adjustment) === s`。
- `singlePhotoBatchKeepsTheAdjustments`：
  - `raw = RawOptions(kelvin = 4800, denoise = 60)`；
  - `rawFor(1) == raw`；
  - `rawFor(3) == RawOptions()`。

`PhotoEditorUiStateTest`（沿用檔內的 `placeholderBitmap()` 與 `LinearPixels` 寫法）：
- `saveWaitsForTheDevelopedLight`：
  - `selection.raw = RawOptions(kelvin = 5200)` 已呈現，`linearRaw = RawOptions()` 時 `!canSave`；
  - `linearRaw = RawOptions(kelvin = 5200)` 時 `canSave`。
- `comparingShowsTheShotAsTaken`：比較中 `previewLinear === baseLinear`，平常 `previewLinear === linear`。
- `finishedNeedsTheSavedRaw`：`savedFilter == filter`，但 `savedRaw != raw` 時不算 `finished`。

- [ ] **Step 2: 執行，確認失敗**

Run: `bash tools/gradle.sh :app:testDebugUnitTest --tests 'tw.luma.camera.editor.PhotoEditSelectionTest' --tests 'tw.luma.camera.editor.PhotoEditorUiStateTest'`
Expected: 編譯失敗，`edited`、`raw`、`previewLinear` 未定義。

- [ ] **Step 3: 實作上面的欄位與函式**

`adjusted(...)`、`compare`、`presented` 都不改。

- [ ] **Step 4: 執行，確認通過**

Run: `bash tools/gradle.sh :app:testDebugUnitTest`
Expected: 全部 PASS，舊的 selection／UI state 測試也照樣通過。

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/tw/luma/camera/editor/PhotoEditSelection.kt app/src/main/java/tw/luma/camera/editor/PhotoEditorViewModel.kt app/src/test/java/tw/luma/camera/editor/PhotoEditSelectionTest.kt app/src/test/java/tw/luma/camera/editor/PhotoEditorUiStateTest.kt
git commit -m "Track RAW development choices in the editor state"
```

---

### Task 4: GPU 分段顯影與編輯工作階段

**Files:**
- Modify: `app/src/main/java/tw/luma/camera/raw/RawDeveloper.kt`：拆成分段，`develop` 由分段組成，行為不變。
- Modify: `app/src/main/java/tw/luma/camera/raw/RawDevelop.kt`：`RawPreview` 加拍攝值。
- Create: `app/src/main/java/tw/luma/camera/raw/RawEditPlan.kt`
- Create: `app/src/main/java/tw/luma/camera/raw/RawEditSession.kt`
- Modify: `app/src/main/java/tw/luma/camera/editor/PhotoEditorSource.kt`：新增 `openRaw`。
- Test: `app/src/test/java/tw/luma/camera/raw/RawEditPlanTest.kt`、`app/src/androidTest/java/tw/luma/camera/raw/RawEditSessionDeviceTest.kt`（只編譯）

**Interfaces:**
- Produces:
  - `internal enum class RawRedo { NOTHING, DENOISE, DEMOSAIC }`
  - `internal object RawEditPlan { fun redo(previous: RawOptions?, next: RawOptions, defaultDenoise: Int): RawRedo }`：
    - `previous == null`、`kelvin` 不同或 `tint` 不同 → `DEMOSAIC`；
    - 解析後的降噪強度（`denoise ?: defaultDenoise`）不同 → `DENOISE`；
    - 其他 → `NOTHING`。
  - `RawDeveloper` 新增：
    - `class Stage(val texture: Int, val width: Int, val height: Int)`；
    - `fun upload(raw: DngRaw): Int`，包含 `checkSupport`；
    - `fun demosaic(bayer: Int, raw: DngRaw, t: RawTransform, binned: Boolean): Stage`；
    - `fun denoise(input: Stage, raw: DngRaw, strength: Int, binned: Boolean): Stage`：參數都是 0 時回傳 `input` 本身；否則回傳新 texture，`input` 不動；
    - `fun color(input: Stage, raw: DngRaw, t: RawTransform, maxPixels: Int?): Output`；
    - `fun delete(texture: Int)`。
  - `class RawPreview(val base: Bitmap, val linear: LinearPixels, val kelvin: Int, val denoise: Int)`：拍攝的 K 值與 ISO 預設降噪。`RawDevelop.preview` 填入；相簿只用 `base`，不受影響。
  - `internal class RawEditSession : AutoCloseable`：
    - `val preview: RawPreview`：開啟時的 as-shot 顯影；
    - `suspend fun develop(options: RawOptions): LinearPixels`；
    - `override fun close()`；
    - `companion object { suspend fun open(dng: File, maxPixels: Int, aspect: FrameAspect?): RawEditSession }`。
  - `PhotoEditorSource.openRaw(file: File, aspect: FrameAspect?): RawEditSession`（suspend）：
    - 用 `RAW_PREVIEW_PIXELS`；
    - 任何 `Exception` 或 `OutOfMemoryError` 都轉成 `error("照片無法解碼")`，跟現在的 `preview` 一樣。

- [ ] **Step 1: 寫失敗的測試**

`RawEditPlanTest`：
- `firstDevelopDoesEverything`：`redo(null, RawOptions(), 35) == DEMOSAIC`
- `whiteBalanceOrTintRedoesFromDemosaic`：`redo(RawOptions(), RawOptions(kelvin = 5200), 35)` 與 `redo(RawOptions(), RawOptions(tint = 8), 35)` 都是 `DEMOSAIC`
- `denoiseRedoesOnlyDenoise`：`redo(RawOptions(), RawOptions(denoise = 60), 35) == DENOISE`
- `sameResolvedValuesDoNothing`：`redo(RawOptions(), RawOptions(denoise = 35), 35)` 與 `redo(RawOptions(kelvin = 5200), RawOptions(kelvin = 5200), 35)` 都是 `NOTHING`

- [ ] **Step 2: 執行，確認失敗**

Run: `bash tools/gradle.sh :app:testDebugUnitTest --tests 'tw.luma.camera.raw.RawEditPlanTest'`
Expected: 編譯失敗，`RawEditPlan` 未定義。

- [ ] **Step 3: 實作 `RawEditPlan`，執行確認通過**

同 Step 2。Expected: PASS。

- [ ] **Step 4: 拆 `RawDeveloper`、補 `RawPreview`、寫 `RawEditSession` 與 `openRaw`**

- `develop()` 改成 `upload → demosaic → delete(bayer) → denoise → delete(前一張) → color`。
  - 同時存在的大 texture 數量不變。
  - 失敗時刪掉所有已建的 texture，跟現在一樣。
- `RawEditSession`：
  - 執行緒：`Executors.newSingleThreadExecutor { Thread(it, "Grain-raw-edit") }.asCoroutineDispatcher()`。`EglCore` 和 `RawDeveloper` 在這條執行緒上建立，一直留著。
  - 保留的資料：`DngRaw`、bayer、去馬賽克結果、降噪結果（強度 0 時就是去馬賽克那張），以及它們用的 `RawOptions`。
  - 一律 `binned = true`，`maxPixels` 與置中 `aspect` 裁切和 `RawDevelop.preview` 相同。這樣 `develop` 的輸出尺寸永遠等於 `preview.base`。
  - `develop` 的步驟：
    1. 用 `RawEditPlan.redo` 決定從哪段重做，`NOTHING` 時仍重跑 `color` 並讀回；
    2. 用 `RawColor.transform(raw.color, RawColor.neutral(raw.color, kelvin, tint))`；
    3. `color` → `readLinear(output, crop)` → 刪掉 output → 回傳 `LinearPixels`。
  - `close()`：
    - 把釋放 GL（textures、developer、EglCore）排進同一條執行緒，所以會在進行中的 `develop` 之後執行；然後關掉 dispatcher。
    - 之後再呼叫 `develop` 會丟 `IllegalStateException`。
- `RawDevelop.preview` 改成填 `RawPreview(base, linear, transform.kelvin, RawDenoise.defaultStrength(raw.iso))`。

`RawEditSessionDeviceTest`（只編譯；用 `DngTestWriter` 寫測試 DNG，寫法同 `RawDevelopDeviceTest.dng`）：
- `returningToTheShotMatchesTheFirstPreview`：先 `develop(RawOptions(kelvin = 3000))`，再 `develop(RawOptions())`，每個值與 `preview.linear` 相差 ≤ 1e-3。
- `denoiseChangeKeepsTheSize`：`develop(RawOptions(denoise = 90))` 的寬高等於 `preview.base`。
- `developAfterCloseFails`：`close()` 之後 `develop` 丟 `IllegalStateException`。

Run: `bash tools/gradle.sh :app:compileDebugKotlin :app:compileDebugAndroidTestKotlin :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL，全部 JVM 測試通過。GPU 部分只編譯、未實機。

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/tw/luma/camera/raw/RawDeveloper.kt app/src/main/java/tw/luma/camera/raw/RawDevelop.kt app/src/main/java/tw/luma/camera/raw/RawEditPlan.kt app/src/main/java/tw/luma/camera/raw/RawEditSession.kt app/src/main/java/tw/luma/camera/editor/PhotoEditorSource.kt app/src/test/java/tw/luma/camera/raw/RawEditPlanTest.kt app/src/androidTest/java/tw/luma/camera/raw/RawEditSessionDeviceTest.kt
git commit -m "Keep a RAW photo on the GPU while it is edited"
```

---

### Task 5: ViewModel：調整、即時顯影、存檔與還原

**Files:**
- Create: `app/src/main/java/tw/luma/camera/editor/AdjustDraft.kt`
- Modify: `app/src/main/java/tw/luma/camera/editor/PhotoEditorViewModel.kt`
- Test: `app/src/test/java/tw/luma/camera/editor/AdjustDraftTest.kt`

**Interfaces:**
- Consumes: Task 2 的 `AdjustTools`；Task 3 的 `edited`、`relit`、`rawFor`、UI state 欄位；Task 4 的 `PhotoEditorSource.openRaw`、`RawEditSession`。
- Produces:
  - `internal object AdjustDraft`：
    - `fun write(a: Adjustment, put: (String, Any?) -> Unit)`；
    - `fun read(get: (String) -> Any?, strength: Float): Adjustment`；
    - 鍵：`"exposure"`、`"warmth"`、`"tint"`、`"highlights"`、`"shadows"`（Float），`"raw-kelvin"`、`"raw-denoise"`（Int?），`"raw-tint"`（Int）；
    - `read` 回傳的 `filter` 只有這五個欄位和 `strength`，`lut` 由 `setLuts` 之後補上。
  - `PhotoEditorViewModel.adjust(tool: AdjustTool, value: Float)`、`resetTool(tool: AdjustTool)`。

- [ ] **Step 1: 寫失敗的測試**

`AdjustDraftTest`（用 `HashMap<String, Any?>` 代替 `SavedStateHandle`）：
- `draftSurvivesProcessDeath`：寫入 `Adjustment(FilterSettings(brightnessEv = .4f, warmth = 0f, tint = 0f, highlights = -30f, shadows = 20f), RawOptions(kelvin = 4800, tint = -6, denoise = 55))`，讀回相等（`strength` 傳 1f）。
- `missingOrBrokenValuesFallBackToDefaults`：
  - 空 map 讀回 `Adjustment(FilterSettings(strength = .6f), RawOptions())`；
  - `"exposure" to Float.NaN` 讀回 0。
- `shotValuesStayNull`：寫入 `RawOptions()` 後，讀回的 `kelvin` 與 `denoise` 仍是 `null`。

- [ ] **Step 2: 執行，確認失敗**

Run: `bash tools/gradle.sh :app:testDebugUnitTest --tests 'tw.luma.camera.editor.AdjustDraftTest'`
Expected: 編譯失敗，`AdjustDraft` 未定義。

- [ ] **Step 3: 實作 `AdjustDraft`，執行確認通過**

同 Step 2。Expected: PASS。

- [ ] **Step 4: 接上 ViewModel**

逐項：
1. **init**：初始 selection 的 `filter` 與 `raw` 來自 `AdjustDraft.read(savedState::get, restoredStrength)`。
2. **`load()`**：
   - 先關掉舊的 session。
   - RAW 照片：
     - `session = PhotoEditorSource.openRaw(file, aspect)`；
     - 狀態設 `bitmap = preview.base`，`linear = baseLinear = preview.linear`，`linearRaw = RawOptions()`，`rawShot = RawShot(preview.kelvin, preview.denoise)`；
     - `selection.raw != RawOptions()`（還原的草稿）時，馬上送一次顯影要求。
   - JPEG 照片：`rawShot`、`baseLinear`、`linearRaw` 都是 `null`。
   - 開啟失敗時關掉這個 session。
3. **顯影要求**：
   - 存在 `MutableStateFlow<Pair<RawEditSession, RawOptions>?>`。StateFlow 本身會合併，拖得快只做最新的。
   - init 裡 `viewModelScope.launch` 收集。
   - 結果回來時，若 session 仍是目前這個：更新 `linear`、`linearRaw = options`、`selection = selection.relit()`。
   - 非取消的失敗：狀態 `error = "預覽暫時無法顯示"`。
4. **`adjust(tool, value)`、`resetTool(tool)`**：
   - `canEdit` 才做。
   - 用 `AdjustTools.set` 或 `reset` 算出下一組值，交給私有的 `edit(next: Adjustment)`：
     - 有變動時 `clearBatch()` 並清掉 `batch`；
     - `selection.edited(next)`；
     - `AdjustDraft.write`；
     - `raw` 有變而且有 session 時送顯影要求。
5. **既有的 `adjust(filter, ...)`**：也寫 `AdjustDraft`。換濾鏡時曝光等值會跟著保留。
6. **`save`**：
   - `raw = if (sourceRaw) current.selection.raw else null`；
   - 成功後 `savedFilter = filter`、`savedRaw = 存檔用的 raw`。
7. **`saveBatch`**：
   - RAW 照片用 `current.selection.rawFor(current.sources.size)`；
   - 全部完成時 `savedRaw` 設為同一組值。
8. **`openBatch`、`discard`**：
   - `AdjustDraft.write(Adjustment(FilterSettings(), RawOptions()), ...)`；
   - 關掉 session；
   - 狀態回到沒有 `rawShot`。
9. **`onCleared`**：`session?.close()`。

Run: `bash tools/gradle.sh :app:compileDebugKotlin :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL，全部 JVM 測試通過。

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/tw/luma/camera/editor/AdjustDraft.kt app/src/main/java/tw/luma/camera/editor/PhotoEditorViewModel.kt app/src/test/java/tw/luma/camera/editor/AdjustDraftTest.kt
git commit -m "Develop RAW edits live and save them with the photo"
```

---

### Task 6: 介面：分頁、調整面板、RAW 標記

**Files:**
- Create: `app/src/main/java/tw/luma/camera/ui/PhotoAdjustPanel.kt`
- Modify: `app/src/main/java/tw/luma/camera/ui/PhotoEditorScreen.kt`
- Test: `app/src/androidTest/java/tw/luma/camera/ui/PhotoAdjustPanelDeviceTest.kt`（只編譯）

**Interfaces:**
- Consumes:
  - `AdjustTools`、`AdjustTool`、`AdjustRange`（Task 2）；
  - `PhotoEditorUiState.previewLinear`、`rawShot`、`selection.adjustment`（Task 3）；
  - `model.adjust`、`model.resetTool`（Task 5）；
  - `HorizontalControlSlider`、`RawTag`、`PHOTO_OVERLAY_SCRIM_ALPHA`（既有）。
- Produces: `@Composable internal fun PhotoAdjustPanel(tools: List<AdjustTool>, selected: AdjustTool, value: Float, label: (AdjustTool) -> String, range: AdjustRange, isDefault: Boolean, enabled: Boolean, onSelect: (AdjustTool) -> Unit, onChange: (Float) -> Unit, onReset: () -> Unit, modifier: Modifier = Modifier)`

- [ ] **Step 1: 寫 `PhotoAdjustPanelDeviceTest`（只編譯）**

用 `createComposeRule`，傳入 RAW 的工具：
- `rawToolsShowInOrder`：`adjust-tool-white_balance` … `adjust-tool-denoise` 六個都在，「白平衡」排第一。
- `resetIsOffAtTheDefault`：`isDefault = true` 時 `adjust-reset` 停用。
- `tappingAToolSelectsIt`：點 `adjust-tool-shadows`，`onSelect` 收到 `SHADOWS`。

- [ ] **Step 2: 實作 `PhotoAdjustPanel`**

由上而下三列：
1. **標題列**：
   - 工具名稱 `labelMedium`；
   - 金色數值 `labelMedium`、Medium 字重；
   - 右邊 `TextButton("重設")`，`!isDefault` 才可按，testTag `adjust-reset`。
2. **滑桿**：
   - `HorizontalControlSlider(value, onChange, range.range, range.steps, enabled, …)`；
   - testTag `adjust-slider`，contentDescription 是工具名稱。
3. **工具列**：
   - 每格 `Surface(onClick)` 權重 1，`heightIn(min = 48.dp)`，testTag `adjust-tool-${tool.name.lowercase()}`；
   - semantics 帶 `selected` 和 `"$title ${label(tool)}"`；
   - 格內和 `ControlStrip` 一樣：
     - 名稱 `labelSmall`，`onSurface` 0.62；
     - 數值 `labelMedium`，選中時是 `primary`；
     - 下方 14×2dp 的金色底線只在選中時出現。

- [ ] **Step 3: 編輯器接上分頁與標記**

- **底部面板**：`EditorFilters` 外面包一層分頁。
  - 標題列由左到右：
    - 「濾鏡」「調整」兩個分頁鍵，選中的金色加 14×2dp 底線，testTag `editor-tab-filter` 與 `editor-tab-adjust`；
    - 右邊金色的濾鏡摘要（原本的 `FilterChoice.summary`，testTag 仍是 `editor-filter-summary`，到上限時仍用錯誤色）；
    - 在「濾鏡」分頁時，最右邊放原本的 `NO_FILTER_LABEL` 按鈕（`editor-original`）。
  - 「濾鏡」分頁的內容和現在一樣。
- **「調整」分頁**：
  - 只在 `AdjustTools.visible(state.sources.size)` 時顯示；不顯示時固定回「濾鏡」分頁。
  - 選中的工具用 `rememberSaveable` 存名稱，預設 `tools.first()`；換照片後工具不在清單裡時改回第一個。
  - 內容是 `PhotoAdjustPanel`，數值、標籤、範圍都來自 `AdjustTools`，操作接到 `model::adjust` 與 `model::resetTool`。
- **預覽**：
  - `PhotoPreview` 送出 `state.previewLinear`，不再送 `state.linear`。
  - `state.rawShot != null` 時，左上角放一個遮罩底的小框（padding 8dp、`PHOTO_OVERLAY_SCRIM_ALPHA`、圓角 12dp），裡面是 `RawTag()`，testTag `editor-raw`。

Run: `bash tools/gradle.sh :app:compileDebugKotlin :app:compileDebugAndroidTestKotlin :app:testDebugUnitTest :app:lintDebug`
Expected: BUILD SUCCESSFUL，lint 沒有新錯誤。UI 只編譯、未實機。

- [ ] **Step 4: Commit**

```bash
git add app/src/main/java/tw/luma/camera/ui/PhotoAdjustPanel.kt app/src/main/java/tw/luma/camera/ui/PhotoEditorScreen.kt app/src/androidTest/java/tw/luma/camera/ui/PhotoAdjustPanelDeviceTest.kt
git commit -m "Add the 調整 tab to the photo editor"
```

---

### Task 7: 合併前檢查、文件與 S24 實機

**Files:**
- Modify: `docs/device-validation.md`（`## RAW` 下加「編輯器調整」清單）
- Create: `docs/raw-develop-phase2.md`（實機結果；格式照 `docs/raw-develop-phase1.md`：已驗證、實機修正、未驗證）

- [ ] **Step 1: 合併前檢查**

Run: `bash tools/gradle.sh :app:testDebugUnitTest :app:lintDebug :app:assembleDebugAndroidTest` 與 `python3 -m unittest discover -s scripts -p 'test_ci_*.py'`
Expected: 都通過。

- [ ] **Step 2: `docs/device-validation.md` 加實機清單**

1. RAW 照片有六個工具，順序正確；JPEG 照片有三個工具；開兩張以上時沒有「調整」分頁；一張照片勾兩款濾鏡時兩個輸出都帶調整。
2. 拖曝光、亮部、暗部時預覽即時跟手；拖白平衡、降噪時預覽不卡，放開後很快對上；各記錄大約的延遲。
3. 每個工具按「重設」：白平衡回拍攝值，降噪回 ISO 預設，其他回 0。
4. 比較鍵顯示拍攝原樣，所有調整都不套；再按一次回到調整後的樣子。
5. 存檔的成品和預覽一致；EXIF 備註記錄白平衡、色偏、曝光、亮部、暗部、降噪。
6. 調到一半切到別的 App 再回來，值還在、預覽正確。
7. 左上角有 RAW 標記，JPEG 照片沒有。
8. 連續開關 RAW 照片十次，沒有黑畫面，記憶體不持續上升。

- [ ] **Step 3: S24 實機（要使用者接手機）**

- 打包 personal：`bash tools/gradle.sh :app:lintPersonal :app:assemblePersonal`。
- 用 `adb install -r` 安裝，照 Step 2 清單逐項做。
- 結果寫進 `docs/raw-develop-phase2.md`。
- 手機沒接時，這一步標成未驗證並回報，不改用 debug 版。

- [ ] **Step 4: Commit**

```bash
git add docs/device-validation.md docs/raw-develop-phase2.md
git commit -m "Record the RAW adjustment checks"
```
