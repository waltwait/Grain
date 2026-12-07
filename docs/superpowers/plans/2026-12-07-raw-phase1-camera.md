# RAW 第一階段：相機 RAW 拍攝與顯影 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 「存原圖」設成 RAW 時，相機改拍 DNG。按下快門後 DNG 立刻存好，在背景用 Grain 自己的 GPU 顯影套上濾鏡，存成 `GRAIN_<時間>.jpg`，DNG 原圖存成 `GRAIN_<時間>_original.dng`。編輯器打開這類照片時，也從 DNG 顯影。

**Architecture:** 新的 `tw.luma.camera.raw` 套件分三層：
- 純 Kotlin 部分（JVM 可測）：DNG 讀取、色彩數學、幾何、CPU 參考顯影、佇列。
- GPU 部分：`RawDeveloper`，用 GLES 3.00 做三段：去馬賽克＋白平衡、降噪、色彩＋變形＋轉正，輸出線性 sRGB 原色的 RGBA16F texture。
- 底片處理：沿用 `LutRenderer`，加一個「線性輸入」模式，FUJIFILM 從這裡直接拿到真 F-Log。

相機和編輯器都走 `PhotoStorage.processAndSave`。呼叫端傳入 `RawOptions` 時，它改走 RAW 分支。是不是 Grain 的 DNG 由檔名判斷（`PhotoNames.isGrainRaw`），所以別的 App 拍的 DNG 照舊當一般照片開。

**Tech Stack:** Kotlin 2.3.20、CameraX 1.6.2（`ImageCapture.OUTPUT_FORMAT_RAW`）、OpenGL ES 3.0（GLSL `#version 300 es`）、org.json、JUnit 4。

**Spec:** `docs/superpowers/specs/2026-12-07-raw-develop-design.md`（已核准）。這份計畫只涵蓋第一階段。第二階段（編輯器「調整」分頁）和第三階段各自另寫計畫。

## Global Constraints

- **環境**：JDK 17、minSdk 29、compile/target SDK 37、CameraX 1.6.2，一律透過 `bash tools/gradle.sh` 建置。不跑 `clean`，不清 Gradle 快取。
- **介面文字逐字照用**：控制面板格標題「存原圖」；值依序為「關」「JPG」「RAW」；標記「RAW」。品牌只有 FUJIFILM／KODAK／GRAIN。不加存檔成功通知，也不加操作教學。
- **檔名**：成品 `GRAIN_<時間>.jpg`；DNG 原圖 `GRAIN_<時間>_original.dng`；顯影一直失敗時留下 `GRAIN_<時間>.dng`。佇列目錄是 `filesDir/raw-queue/`。DNG 的 MIME 是 `image/x-adobe-dng`。成品是 JPEG 品質 95。
- **不能改變的行為**：`originalMode` 為 `OFF` 或 `JPG` 時，拍照、存原圖、編輯、相簿的行為與檔名和現在完全一樣。
- **手機驗證**：
  - 在使用者手機（S24，已裝 personal 正式簽章版）上只能用 `adb install -r` 安裝 personal 版。
  - **不准在這支手機上跑 `connectedDebugAndroidTest` 或安裝 debug 版**。兩者 applicationId 相同、簽章不同，而 AGP 跑完連線測試會解除安裝 App。
  - `androidTest` 只在模擬器或備用機跑；沒跑就寫「只編譯、未實機」。
- **Git**：開工前先從 `main` 開分支 `raw-develop`。每個 Task 的 Commit 步驟只有在使用者已授權 commit 時才做，而且逐檔 `git add`，不用 `-A`。commit 訊息結尾加 `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`。不 push、不發版。
- **語言**：回報用繁體中文。程式註解沿用 repo 的英文風格。

## Review Focus

1. **佇列中途 App 被殺掉**：DNG 已寫入但工作描述 JSON 還沒寫，或兩個都寫好了。下次啟動要接著顯影，或把 DNG 留在相簿，不能讓它消失。→ Task 7 `resumeTreatsADngWithoutJsonAsAnOrphan`、`resumeRunsOldestFirst`。
2. **過曝的白色亮部**：三個通道都飽和的像素，套白平衡增益後要是中性白，不能變粉紅。→ Task 4 `saturatedPixelsStayNeutralWhite`。
3. **方向 1–8 與前鏡頭鏡像**：DNG 的 Orientation 可能是任何一種。轉正後的四角要對。→ Task 3 `uprightCornersForEveryOrientation`。
4. **排隊中刪掉匯入的 LUT**：解析不到 LUT 時，用無濾鏡顯影，不要讓工作失敗。→ Task 7 `missingLutDevelopsWithoutFilm`。
5. **空間不足或佇列已滿時連拍**：不寫半截檔案，快門暫停。→ Task 7 `refusesWhenFullOrLowOnSpace`。

---

### Task 1: 「存原圖」三段模式與偏好移轉

**Files:**
- Create: `app/src/main/java/tw/luma/camera/camera/OriginalMode.kt`
- Modify: `app/src/main/java/tw/luma/camera/CameraViewModel.kt`（`CameraUiState.saveOriginal` 改為推導值；`saveOriginal(Boolean)` 換成 `cycleOriginalMode()`；init 讀取偏好）
- Modify: `app/src/main/java/tw/luma/camera/ui/CameraScreen.kt:697`（PanelTile）、`:853`（設定頁的 ToggleRow）
- Test: `app/src/test/java/tw/luma/camera/camera/OriginalModeTest.kt`

**Interfaces:**
- Produces:
  - `enum class OriginalMode(val label: String) { OFF("關"), JPG("JPG"), RAW("RAW"); fun next(): OriginalMode }`
  - `OriginalMode.restore(stored: String?, legacySaveOriginal: Boolean?): OriginalMode`
  - `fun rawShot(mode: OriginalMode, rawSupported: Boolean, together: Boolean, photo: Boolean): Boolean`
  - `CameraUiState` 新增：`originalMode: OriginalMode = OFF`、`rawSupported: Boolean = false`、`rawPending: Int = 0`、`rawPreview: Bitmap? = null`。
  - 推導值：`val saveOriginal get() = originalMode != OriginalMode.OFF`、`val rawShot get() = rawShot(originalMode, rawSupported, dualAvailable && dualWanted, mode == CaptureMode.PHOTO)`。
  - `CameraViewModel.cycleOriginalMode()`。

- [ ] **Step 0: 開分支**：`git switch -c raw-develop`（從 `main`，先 `git status` 確認乾淨）。
- [ ] **Step 1: Write the failing test**

```kotlin
class OriginalModeTest {
    @Test fun legacyBooleanMapsToOffOrJpg() {
        assertEquals(OriginalMode.JPG, OriginalMode.restore(null, true))
        assertEquals(OriginalMode.OFF, OriginalMode.restore(null, false))
        assertEquals(OriginalMode.OFF, OriginalMode.restore(null, null))
    }
    @Test fun storedNameWinsAndBadNamesFallBackToLegacy() {
        assertEquals(OriginalMode.RAW, OriginalMode.restore("RAW", false))
        assertEquals(OriginalMode.JPG, OriginalMode.restore("bogus", true))
    }
    @Test fun tapsCycleOffJpgRaw() {
        assertEquals(listOf(OriginalMode.JPG, OriginalMode.RAW, OriginalMode.OFF), OriginalMode.entries.map { it.next() })
        assertEquals(listOf("關", "JPG", "RAW"), OriginalMode.entries.map { it.label })
    }
    @Test fun rawOnlyForSupportedSingleCameraPhotos() {
        assertTrue(rawShot(OriginalMode.RAW, rawSupported = true, together = false, photo = true))
        assertFalse(rawShot(OriginalMode.RAW, rawSupported = false, together = false, photo = true))
        assertFalse(rawShot(OriginalMode.RAW, rawSupported = true, together = true, photo = true))
        assertFalse(rawShot(OriginalMode.RAW, rawSupported = true, together = false, photo = false))
        assertFalse(rawShot(OriginalMode.JPG, rawSupported = true, together = false, photo = true))
    }
}
```

- [ ] **Step 2: Run test to verify it fails**：`bash tools/gradle.sh :app:testDebugUnitTest --tests 'tw.luma.camera.camera.OriginalModeTest'`。Expected：編譯失敗，找不到 `OriginalMode`。
- [ ] **Step 3: Implement**：
  - 寫 `OriginalMode.kt`。
  - ViewModel init 用 `OriginalMode.restore(prefs.getString("originalMode", null), if (prefs.contains("saveOriginal")) prefs.getBoolean("saveOriginal", false) else null)`。
  - `cycleOriginalMode()` 寫入 `originalMode`（name），同時寫 `saveOriginal = mode != OFF`，讓舊版降級時仍可讀。
  - 控制面板格：`PanelTile("original", "存原圖", state.originalMode.label, !state.busy, Modifier.weight(1f).testTag("original-mode"), selected = state.originalMode == OriginalMode.RAW) { model.cycleOriginalMode() }`。
  - 設定頁的 `ToggleRow("同時儲存原圖", …)` 換成一列：標題「存原圖」，加三個 `FilterChip`（`grainChipColors()`），依序是「關」「JPG」「RAW」。為此在 ViewModel 加 `fun originalMode(mode: OriginalMode)`，`cycleOriginalMode()` 改成呼叫它。
  - `takePhoto` 照舊讀 `snapshot.saveOriginal`。
- [ ] **Step 4: Run test to verify it passes**：同上指令，Expected：PASS。再跑 `bash tools/gradle.sh :app:compileDebugKotlin`，Expected：BUILD SUCCESSFUL。
- [ ] **Step 5: Commit**：`git add` 上面列出的四個檔案，`git commit -m "Add off/JPG/RAW original mode"`。

---

### Task 2: DNG 讀取器與共用測試 DNG 寫入器

**Files:**
- Create: `app/src/main/java/tw/luma/camera/raw/DngReader.kt`（`DngRaw`、`DngColor`、`CfaPattern`、`WarpRectilinear`、`UnsupportedDngException`、`DngReader`）
- Create: `app/src/sharedTest/java/tw/luma/camera/raw/DngTestWriter.kt`
- Modify: `app/build.gradle.kts`：在 `android {}` 裡把 `sourceSets.getByName("test").java.directories.add("src/sharedTest/java")` 和 `sourceSets.getByName("androidTest").java.directories.add("src/sharedTest/java")` 加在現有 `sourceSets.getByName("personal")` 那行旁邊
- Test: `app/src/test/java/tw/luma/camera/raw/DngReaderTest.kt`

**Interfaces:**
- Produces:

```kotlin
enum class CfaPattern { RGGB, GRBG, GBRG, BGGR; /** 0 = R, 1 = G, 2 = B */ fun colorAt(x: Int, y: Int): Int }
class WarpRectilinear(val planes: List<DoubleArray> /* each: kr0, kr1, kr2, kr3, kt0, kt1 */, val centerX: Double, val centerY: Double)
class DngColor(val colorMatrix1: DoubleArray, val colorMatrix2: DoubleArray?, val cameraCalibration1: DoubleArray?,
    val cameraCalibration2: DoubleArray?, val forwardMatrix1: DoubleArray, val forwardMatrix2: DoubleArray?,
    val illuminant1: Int?, val illuminant2: Int?, val asShotNeutral: DoubleArray?)   // 3x3 row-major
class DngRaw(val width: Int, val height: Int, val cfa: CfaPattern, val blackLevel: FloatArray /* [y%2*2 + x%2] */,
    val whiteLevel: Int, val color: DngColor, val baselineExposure: Double, val noiseProfile: DoubleArray?,
    val orientation: Int, val iso: Int?, val warp: WarpRectilinear?,
    val pixels: java.nio.ShortBuffer /* direct, native order, row-major, unsigned 16-bit */)
class UnsupportedDngException(message: String) : java.io.IOException(message)
object DngReader {
    fun read(file: File): DngRaw
    /** Header and tags only: true for an uncompressed 16-bit CFA DNG with a ForwardMatrix1. */
    fun supports(file: File): Boolean
}
```

- `DngTestWriter.write(file: File, spec: DngSpec)`。`DngSpec` 是 data class，預設值如下：
  - `width = 8`、`height = 6`、`cfa = byteArrayOf(0, 1, 1, 2)`、`pixels: IntArray`（必填）
  - `black = intArrayOf(64)`、`white = 1023`
  - `colorMatrix1 = XYZ_D65_TO_SRGB`、`forwardMatrix1 = SRGB_TO_XYZ_D50`
  - `asShotNeutral = doubleArrayOf(1.0, 1.0, 1.0)`、`illuminant1 = 21`
  - `colorMatrix2 = null`、`forwardMatrix2 = null`、`illuminant2 = null`
  - `orientation = 1`、`bigEndian = true`、`thumbnailFirst = false`
  - `compression = 1`、`photometric = 32803`
  - `warp: DoubleArray? = null`（kr0..kt1, cx, cy）
  - `iso = 100`、`baselineExposure = 0.0`、`noiseProfile = null`
- 寫入器要提供兩個常數矩陣：
  - `XYZ_D65_TO_SRGB = [3.2404542, -1.5371385, -0.4985314, -0.9692660, 1.8760108, 0.0415560, 0.0556434, -0.2040259, 1.0572252]`
  - `SRGB_TO_XYZ_D50 = [0.4360747, 0.3850649, 0.1430804, 0.2225045, 0.7168786, 0.0606169, 0.0139322, 0.0971045, 0.7141733]`

**要讀的 TIFF/DNG 標籤：**
- 結構與影像格式：254 NewSubFileType、256/257 寬高、258 BitsPerSample = 16、259 Compression = 1、262 Photometric = 32803、273/279 Strip、274 Orientation（預設 1）、277 SamplesPerPixel = 1、330 SubIFDs。
- CFA 與位準：33421 CFARepeatPatternDim = 2,2；33422 CFAPattern；50713/50714 BlackLevel（SHORT、LONG 或 RATIONAL，1 或 4 個值）；50717 WhiteLevel。
- 色彩：50721/50722 ColorMatrix；50723/50724 CameraCalibration；50728 AsShotNeutral；50778/50779 CalibrationIlluminant；50964/50965 ForwardMatrix。
- 其他：50730 BaselineExposure（預設 0）；51041 NoiseProfile；51022 OpcodeList3（只解析 ID 1 = WarpRectilinear，其他 opcode 照長度跳過）；34855 ISO（IFD0 或 34665 Exif IFD）；50829 ActiveArea（有的話只讀這個範圍）。

**規則：**
- 大小端（`II`、`MM`）都要支援。
- RAW 影像是 IFD0 和 SubIFD 之中，NewSubFileType = 0 且 Photometric = 32803 的那一個。
- 遇到以下情況丟 `UnsupportedDngException`：壓縮、非 CFA、不是 16 bit、沒有 ForwardMatrix1。

- [ ] **Step 1: Write the failing tests**（`DngReaderTest`，每個測試用 `TemporaryFolder` 寫檔）：
  - `readsLittleAndBigEndianWithTheSameValues`：兩種大小端讀出的 `pixels`、`blackLevel`、`whiteLevel`、`color.forwardMatrix1` 都相同。
  - `findsTheRawImageInASubIfdBehindAThumbnail`：`thumbnailFirst = true` 時仍讀到 8×6 的 RAW。
  - `expandsASingleBlackLevelToAllFourSites`：`black = [64]` 讀成 `[64, 64, 64, 64]`；`black = [60, 61, 62, 63]` 原樣保留。
  - `mapsEveryCfaPattern`：`[0,1,1,2]` 對應 RGGB、`[1,0,2,1]` 對應 GRBG、`[1,2,0,1]` 對應 GBRG、`[2,1,1,0]` 對應 BGGR。另外 `CfaPattern.GBRG.colorAt(0, 0) == 1`、`colorAt(1, 0) == 2`、`colorAt(0, 1) == 0`。
  - `readsWarpRectilinearFromOpcodeList3`：寫入 `warp = [1.0, 0.01, 0.0, 0.0, 0.0, 0.0, 0.5, 0.5]`，讀回 `planes[0]`、`centerX`、`centerY` 一致。
  - `readsIsoOrientationBaselineAndNoise`：寫入 `iso = 800`、`orientation = 6`、`baselineExposure = 0.5`、`noiseProfile = [2e-4, 1e-6]`，讀回相同。
  - `rejectsUnsupportedFiles`：`compression = 7`、`photometric = 34892`、`forwardMatrix1 = null` 都丟 `UnsupportedDngException`，而且 `supports()` 回 false；標準檔案 `supports()` 回 true。
- [ ] **Step 2: Run tests to verify they fail**：`bash tools/gradle.sh :app:testDebugUnitTest --tests 'tw.luma.camera.raw.DngReaderTest'`。Expected：編譯失敗。
- [ ] **Step 3: Implement** 寫入器和讀取器。讀取用 `RandomAccessFile` 的 channel；像素依 strip 讀進 `ByteBuffer.allocateDirect(w * h * 2).order(nativeOrder())`，大端檔要逐個 short 交換位元組。
- [ ] **Step 4: Run tests to verify they pass**：同上，Expected：PASS。
- [ ] **Step 5: Commit**：`git add app/build.gradle.kts` 和上面三個新檔，`git commit -m "Read Grain DNG files"`。

---

### Task 3: 幾何：轉正、裁切、變形校正

**Files:**
- Create: `app/src/main/java/tw/luma/camera/raw/RawGeometry.kt`
- Test: `app/src/test/java/tw/luma/camera/raw/RawGeometryTest.kt`

**Interfaces:**
- Consumes: `WarpRectilinear`（Task 2）、`FrameAspect.centerCrop(width, height): PhotoCrop`（現有）。
- Produces:

```kotlin
object RawGeometry {
    fun uprightSize(orientation: Int, width: Int, height: Int): Pair<Int, Int>          // 5–8 swap
    /** Upright output UV (0..1) to stored-image UV; 3x3 row-major, last row 0,0,1. */
    fun uprightToStored(orientation: Int): FloatArray
    /** Stored pixel position read for stored output pixel (x, y) under WarpRectilinear plane [plane]. */
    fun warpSource(warp: WarpRectilinear, x: Double, y: Double, width: Int, height: Int, plane: Int = 0): DoubleArray
}
```

WarpRectilinear 依 DNG 規格，由輸出像素反算來源位置：

```
m  = 中心 (cx·W, cy·H) 到四個角落中最遠的距離
dx = (x − cx·W)/m, dy = (y − cy·H)/m, r² = dx² + dy²
f  = kr0 + kr1·r² + kr2·r⁴ + kr3·r⁶
sx = cx·W + m·(f·dx + kt0·2·dx·dy + kt1·(r² + 2·dx²))
sy = cy·H + m·(f·dy + kt1·2·dx·dy + kt0·(r² + 2·dy²))
```

- [ ] **Step 1: Write the failing tests**
  - `uprightCornersForEveryOrientation`：`uprightToStored(o)` 套到 (0,0) 和 (1,0) 的結果要符合下表：

```kotlin
val expected = mapOf(
    1 to listOf(0f to 0f, 1f to 0f), 2 to listOf(1f to 0f, 0f to 0f), 3 to listOf(1f to 1f, 0f to 1f), 4 to listOf(0f to 1f, 1f to 1f),
    5 to listOf(0f to 0f, 0f to 1f), 6 to listOf(0f to 1f, 0f to 0f), 7 to listOf(1f to 1f, 1f to 0f), 8 to listOf(1f to 0f, 1f to 1f))
```

  - `orientationsFiveToEightSwapSize`：`uprightSize(6, 4080, 3060) == 3060 to 4080`；`uprightSize(3, 4080, 3060) == 4080 to 3060`。
  - `identityWarpKeepsEveryPixel`：kr0 = 1、其他係數 0 時，`warpSource(…, 10.0, 20.0, 100, 80)` 等於 `[10.0, 20.0]`，誤差 1e-9。
  - `barrelWarpLeavesTheCenterAndPullsCorners`：kr1 = 0.05 時，中心點不動；角落 (0,0) 的來源要比 (0,0) 更往外（sx < 0 且 sy < 0）。
- [ ] **Step 2: Run to fail**：`bash tools/gradle.sh :app:testDebugUnitTest --tests 'tw.luma.camera.raw.RawGeometryTest'`。Expected：編譯失敗。
- [ ] **Step 3: Implement**（三個函式都是純數學）。
- [ ] **Step 4: Run to pass**：Expected：PASS。
- [ ] **Step 5: Commit**：`git commit -m "Add RAW orientation and warp math"`（逐檔 add 兩個檔）。

---

### Task 4: 色彩數學、色調、降噪參數與 CPU 參考顯影

**Files:**
- Create: `app/src/main/java/tw/luma/camera/camera/Illuminants.kt`，把 `CameraCapabilities.read()` 裡的 `illuminant()` 搬過來
- Modify: `app/src/main/java/tw/luma/camera/camera/CameraCapabilities.kt`（改用 `Illuminants.kelvin`）
- Create: `app/src/main/java/tw/luma/camera/raw/RawColor.kt`、`RawTone.kt`、`RawDenoise.kt`、`RawReference.kt`
- Test: `app/src/test/java/tw/luma/camera/raw/RawColorTest.kt`、`RawToneTest.kt`、`RawReferenceTest.kt`

**Interfaces:**
- Consumes: `DngColor`、`DngRaw`、`CfaPattern`（Task 2）；現有的 `SensorColorCalibration`、`WhitePoint.xyz`、`ColorMatrix`（`camera/ManualWhiteBalance.kt`）。
- Produces:

```kotlin
object Illuminants { fun kelvin(code: Int?): Int? }   // 1,20→5500; 3,24→3200; 17→2856; 18→4874; 19→6774; 21→6500; 22→7500; 23→5000
data class RawTransform(val gains: FloatArray /*3, min 1*/, val inverseCalibration: FloatArray /*9*/, val toLinearSrgb: FloatArray /*9 row-major*/, val kelvin: Int)
object RawColor {
    fun neutral(color: DngColor, kelvin: Int?, tint: Int): DoubleArray     // null kelvin → asShotNeutral
    fun kelvinOf(color: DngColor, neutral: DoubleArray): Int                // 2000..10000
    fun transform(color: DngColor, neutral: DoubleArray): RawTransform
}
object RawTone {
    const val KNEE = 0.8f                 // tuned in Task 10
    const val BASE_EXPOSURE_EV = 0f       // tuned in Task 10
    fun shoulder(x: Float): Float
    fun exposureScale(baselineExposure: Double): Float   // 2^(baselineExposure + BASE_EXPOSURE_EV)
}
object RawDenoise {
    data class Params(val lumaSigma: Float, val chromaRadius: Float)
    fun defaultStrength(iso: Int?): Int                  // 0..100
    fun params(strength: Int, scale: Int = 1): Params    // scale 2 = half-size preview
    fun noiseModel(profile: DoubleArray?): Pair<Float, Float>   // S, O
}
object RawReference {   // CPU, small images only: tests and device comparison
    fun demosaic(raw: DngRaw): FloatArray                                   // w*h*3 normalized camera RGB
    fun whiteBalance(rgb: FloatArray, t: RawTransform): FloatArray          // gains, then clip at 1
    fun denoise(rgb: FloatArray, width: Int, height: Int, p: RawDenoise.Params, noise: Pair<Float, Float>): FloatArray
    fun toLinearSrgb(rgb: FloatArray, t: RawTransform, exposure: Float): FloatArray
}
```

**色彩算法**（GLSL 在 Task 5 照抄同一套）：
- `XYZtoCamera(K) = CC(K)·CM(K)`，用 `SensorColorCalibration(CC1·CM1, Illuminants.kelvin(il1), CC2·CM2, Illuminants.kelvin(il2))` 在 1/K 上內插。FM 和 CC 用同樣的權重內插；只有一組時直接用那一組。CC 缺的時候當單位矩陣。
- `neutral(K, tint)`：
  1. `n = XYZtoCamera(K) · WhitePoint.xyz(K)`，正規化到 G = 1。
  2. 加上 tint：設 `s = tint/50`，則 `n_g *= 2^(0.36·s)`、`n_r, n_b *= 2^(−0.18·s)`。這和 `ManualWhiteBalance` 的增益方向一致。
- `kelvinOf`：在 1/K 上二分搜尋 2000–10000 K（64 次），找出 `neutral(K, 0)` 與給定 neutral（同樣正規化到 G = 1）r/b 比值最接近的 K。
- `transform`：
  - `ref = inv(CC)·neutral`
  - `gains_c = max(ref)/ref_c`
  - `toLinearSrgb = M_D50→sRGB · FM · (1/max(ref))`
  - 其中 `M_D50→sRGB = [3.1338561, -1.6168667, -0.4906146, -0.9787684, 1.9161415, 0.0334540, 0.0719453, -0.2289914, 1.4052427]`
  - FM、CC 用 `kelvinOf(neutral)` 的權重內插。
- 處理順序：`wb = min(gains ⊙ (invCal·cam), 1)` → `linear = toLinearSrgb · wb · exposure`。

**色調**：
- x ≤ KNEE（包括負值）時 `shoulder(x) = x`。
- 否則 `KNEE + (1 − KNEE)·(1 − exp(−(x − KNEE)/(1 − KNEE)))`。

**降噪**（`RawReference.denoise` 是規格本身，Task 5 的 GLSL 照它寫）：
- 轉成 `Y = (R + 2G + B)/4`、`Cr = R − G`、`Cb = B − G`。
- 亮度：5×5 雙邊濾波，空間 σ = 1.5 px，值域 σ = `lumaSigma·sqrt(S·Y₀ + O)`。
- 色度：可分離的高斯，σ = `chromaRadius` px，半徑 `ceil(2σ)`（最多 12）。
- 轉回去：`G = Y − (Cr + Cb)/4`、`R = Cr + G`、`B = Cb + G`。
- 參數：`params(s, scale) = Params(0.03f·s, 0.08f·s/scale)`。
- 雜訊模型：`noiseModel(null) = 2e-4f to 1e-6f`；有 NoiseProfile 時，取各通道 S、O 的平均。
- `defaultStrength`：ISO 100 → 15、800 → 45、6400 → 75，三點之間用 log2(ISO) 線性內插，超出範圍就夾住；ISO 是 null 時回 35。

**去馬賽克**：Malvar-He-Cutler，邊界用鏡射取值，係數都要除以 8：

```
G at R/B:            [0 0 -1 0 0; 0 0 2 0 0; -1 2 4 2 -1; 0 0 2 0 0; 0 0 -1 0 0]
R at G (R row):      [0 0 .5 0 0; 0 -1 0 -1 0; -1 4 5 4 -1; 0 -1 0 -1 0; 0 0 .5 0 0]
R at G (B row):      上面那個的轉置
R at B / B at R:     [0 0 -1.5 0 0; 0 2 0 2 0; -1.5 0 6 0 -1.5; 0 2 0 2 0; 0 0 -1.5 0 0]
B at G：照 R 的規則把行列角色對調
歸一化：v = max(0, (raw − black[site]) / (white − black[site]))，在去馬賽克之前做
```

- [ ] **Step 1: Write the failing tests**
  - `RawColorTest`：
    - `srgbLikeCameraIsIdentity`：用 Task 2 的兩個常數矩陣、neutral (1,1,1) 時，`toLinearSrgb` 是單位矩陣（誤差 1e-3），`gains == [1,1,1]`。
    - `greyStaysGreyUnderAnyNeutral`：neutral = (0.5, 1, 0.6) 時，相機值 `c·ref` 經過 `whiteBalance` 和 `toLinearSrgb` 後 r ≈ g ≈ b（誤差 1e-3）。
    - `gainsAreAtLeastOneAndTheSmallestIsOne`。
    - `kelvinRoundTrips`：在 3000、5500、8000 K 用一組合成的兩光源相機，`kelvinOf(neutral(K, 0))` 與 K 相差不到 2%。
    - `asShotIsUsedWithoutKelvin`。
    - `positiveTintRaisesGreenNeutral`。
    - `singleIlluminantIgnoresKelvin`：只有一組矩陣時，`transform` 在 3000 K 和 8000 K 給出一樣的矩陣。
  - `RawToneTest`：
    - `identityBelowKnee`（包含 −0.1、0、0.5、0.8）。
    - `continuousWithSlopeOneAtKnee`：在 KNEE ± 1e-4 的差分斜率是 1 ± 1e-2。
    - `monotonicAndBelowOne`：x = 0.9、2、10、100 都 < 1，而且遞增。
    - `exposureScaleUsesBaseline`：`exposureScale(1.0) == 2f·2^BASE_EXPOSURE_EV`。
  - `RawReferenceTest`：
    - `flatFieldStaysFlatForEveryCfa`：四種 CFA、raw = black + 0.5·(white − black)，去馬賽克後每個通道都是 0.5 ± 1e-4。
    - `nativeSamplesAreKept`。
    - `saturatedPixelsStayNeutralWhite`：raw = white、gains = (2, 1, 1.6) 時，`whiteBalance` 輸出 (1,1,1)。
    - `zeroStrengthDenoiseIsIdentity`。
    - `denoiseHalvesFlatNoise`：固定亂數種子、σ = 0.02 的雜訊，強度 50 時標準差降到不到原本一半。
    - `denoiseKeepsAStepEdge`：0.2 → 0.8 的階梯，強度 50 時距邊緣 2 px 處與原值差不到 0.05。
    - `defaultStrengthFollowsIso`：100 → 15、800 → 45、6400 → 75、null → 35、25600 → 75。
- [ ] **Step 2: Run to fail**：`bash tools/gradle.sh :app:testDebugUnitTest --tests 'tw.luma.camera.raw.*'`。Expected：新測試編譯失敗。
- [ ] **Step 3: Implement** 上面四個 object 和 `Illuminants`。`CameraCapabilities` 改呼叫 `Illuminants.kelvin`，不改它的行為。
- [ ] **Step 4: Run to pass**：`bash tools/gradle.sh :app:testDebugUnitTest`（整套）。Expected：全部 PASS，包括既有的 `ManualWhiteBalanceTest`。
- [ ] **Step 5: Commit**：逐檔 add，`git commit -m "Add RAW color, tone, denoise and CPU reference"`。

---

### Task 5: GPU 顯影與 LutRenderer 線性輸入

**Files:**
- Create: `app/src/main/java/tw/luma/camera/raw/RawDeveloper.kt`（GL 程式與三段運算）
- Create: `app/src/main/java/tw/luma/camera/raw/RawDevelop.kt`（`render`、`preview` 入口，自己建 `EglCore`）
- Modify: `app/src/main/java/tw/luma/camera/gl/LutRenderer.kt`：`draw(…)` 加參數 `linear: Boolean = false`；shader 加 `uLinear` 和 `shoulder()`；把 `apply()` 的分塊迴圈抽成 `renderTiles(…)`
- Test: `app/src/androidTest/java/tw/luma/camera/raw/RawDevelopDeviceTest.kt`

**Interfaces:**
- Consumes: Task 2–4 的全部介面；`EglCore`、`RgbaReadback`、`FilterSettings`、`FrameAspect.centerCrop`。
- Produces:

```kotlin
data class RawOptions(val kelvin: Int? = null, val tint: Int = 0, val denoise: Int? = null)
class LinearPixels(val width: Int, val height: Int, val rgba: java.nio.FloatBuffer)   // upright, linear sRGB primaries
class RawPreview(val base: Bitmap /* upright, no film, sRGB */, val linear: LinearPixels)
class RawDeveloped(val bitmap: Bitmap, val kelvin: Int, val denoise: Int)
object RawDevelop {
    /** Full resolution, upright, cropped to [aspect], filmed with [filter]. Blocks the calling (IO) thread. */
    fun render(dng: File, filter: FilterSettings, aspect: FrameAspect?, options: RawOptions): RawDeveloped
    fun preview(dng: File, maxPixels: Int): RawPreview
}
// LutRenderer
fun renderTiles(input: Int, inputWidth: Int, inputHeight: Int, crop: PhotoCrop, settings: FilterSettings, linear: Boolean): Bitmap
```

**GPU 三段**（GLSL `#version 300 es`，`highp`）：
- **A 去馬賽克＋白平衡**：輸入是 Bayer 的 `R16UI`（`usampler2D` 搭配 `texelFetch`），輸出 RGBA16F。
  - uniform：CFA、四個黑位、白位、`inverseCalibration`、`gains`，算法照 `RawReference` 的 MHC 和 `whiteBalance`。
  - `scale = 2`（預覽）時改用 2×2 合併：R、B 取原值，G 取兩個的平均。
- **B 降噪**：兩趟，照 `RawReference.denoise`。第一趟做亮度雙邊加水平色度，第二趟做垂直色度。強度 0 時整段跳過。
- **C 色彩＋變形＋轉正**：輸出 RGBA16F，尺寸是轉正後的大小（預覽再縮到 `maxPixels` 以內）。
  - 每個輸出像素：先用 `uprightToStored` 算出 stored 座標，再用 `warpSource` 算出來源位置，以雙線性取樣 B 的結果，最後算 `toLinearSrgb · rgb · exposureScale`。
  - 結果不截斷，負值也保留。
- 啟動前檢查：`GL_MAX_TEXTURE_SIZE ≥ max(w, h)`，而且有 `GL_EXT_color_buffer_float` 或 `GL_EXT_color_buffer_half_float`。不符合時丟 `IllegalStateException("此裝置 GPU 不支援 RAW 顯影")`。
- A–C 都整張處理、不分塊，所以不需要留邊；之後 `renderTiles` 從整張 texture 取樣，分塊之間也不會有接縫。
  - 記憶體：4080×3060 的一張 RGBA16F 約 100 MB。A 和 B 兩趟之間用兩張 texture 互相交換，用完就刪；C 開始前先刪掉不再用到的那張。同時存在的全尺寸 texture 不超過兩張，加上 Bayer 原始資料。
  - 任何一段之後 `glGetError()` 回 `GL_OUT_OF_MEMORY` 時丟例外。佇列把這當成一次失敗，照 Task 7 的重試規則處理。

**LutRenderer 線性模式**（`uLinear = 1`）：
- 讀進來的值就是線性值：`linear = tex.rgb * exp2(uBrightness)`，需要時再乘 `uWhiteBalance`。
- `adjusted = clamp(encodeSrgb(shoulder(linear)), 0, 1)`。
- 有 F-Log 類 encoding 時 `inputColor = encodeLog(uGamut * linear)`，否則 `inputColor = adjusted`。
- 其餘查表、強度混合都照舊。`uLinear = 0` 時輸出必須和現在逐位元一致。
- 輸入 texture 是 RGBA16F，取樣用 `GL_LINEAR`。

`render()` 的流程：
1. `DngReader.read` → `RawColor.neutral`、`RawColor.transform` → 降噪強度用 `options.denoise ?: RawDenoise.defaultStrength(iso)`。
2. 依序跑 A、B、C。
3. `renderTiles(...)`，crop 用 `aspect?.centerCrop(uprightW, uprightH)`，沒有 aspect 時用整張。
4. 回傳 `RawDeveloped`。

整段用現有的 `grainTrace("Grain.raw.<段名>") { … }`（`performance/GrainTrace.kt`）分段計時，並在 finally 裡刪掉所有 texture 和 FBO。

- [ ] **Step 1: Write the device test**（`RawDevelopDeviceTest`，只在模擬器或備用機跑）：
  - `gpuMatchesCpuReference`：用 `DngTestWriter` 寫一張 64×48 的隨機 RGGB DNG。用 `FilterSettings()` 和 `RawOptions(denoise = 0)` 跑 `render`，和 CPU 參考算出的 `encodeSrgb(shoulder(RawReference…))` 逐像素比較，8-bit 誤差 ≤ 2。
  - `orientationSixSwapsTheOutput`：64×48、orientation 6 → 輸出 48×64。
  - `linearModeOffMatchesTodayBitForBit`：拿現有 `LutRendererDeviceTest` 的輸入，`linear = false` 時與 `LutRenderer.apply` 的結果完全相同。
- [ ] **Step 2: Compile**：`bash tools/gradle.sh :app:compileDebugKotlin :app:compileDebugAndroidTestKotlin`。Expected：在實作前編譯失敗。
- [ ] **Step 3: Implement** `RawDeveloper`、`RawDevelop`，以及 `LutRenderer` 的 `linear` 參數和 `renderTiles`；`LutRenderer.apply` 改成呼叫 `renderTiles`。
- [ ] **Step 4: Verify**：
  - 編譯通過；`bash tools/gradle.sh :app:testDebugUnitTest` 全部 PASS。
  - 有模擬器時跑 `bash tools/gradle.sh :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=tw.luma.camera.raw.RawDevelopDeviceTest`，**而且只對模擬器**（先 `adb devices` 確認只連著模擬器）。沒有模擬器就記成「只編譯、未實機」。
- [ ] **Step 5: Commit**：`git commit -m "Develop RAW on the GPU and feed linear light to film LUTs"`。

---

### Task 6: 存檔：DNG 原圖、RAW 成品、失敗留檔、相簿配對

**Files:**
- Modify: `app/src/main/java/tw/luma/camera/storage/ImageFormat.kt`（`image/x-adobe-dng` 對應 `dng`）
- Modify: `app/src/main/java/tw/luma/camera/storage/PhotoNames.kt`（新增 `rawOnly(time: String): String`、`rawOriginalName(displayName: String): String?`、`isGrainRaw(displayName: String): Boolean`）
- Create: `app/src/main/java/tw/luma/camera/storage/PhotoComment.kt`（把現在組 UserComment 的那行字串搬進來，並加 RAW 版本）
- Modify: `app/src/main/java/tw/luma/camera/storage/PhotoStorage.kt`（`processAndSave` 加參數 `raw: RawOptions? = null`，不是 null 時走 RAW 分支；新增 `publishOrphanDng`）
- Modify: `app/src/main/java/tw/luma/camera/gallery/EditPairing.kt`（新增 `attachRawOriginals`）
- Modify: `app/src/main/java/tw/luma/camera/gallery/GalleryViewModel.kt`（`query(false)` 對 `Pictures/Grain/` 套用 `attachRawOriginals`）
- Test: `ImageFormatTest`、`PhotoNamesTest`、`EditPairingTest`（以上三個擴充），以及新的 `PhotoCommentTest`

**Interfaces:**
- Consumes: `RawDevelop.render`、`RawOptions`（Task 5）。
- Produces:

```kotlin
object PhotoComment {
    fun jpeg(filter: FilterSettings): String     // exactly today's "LUT=…; strength=…; input=…; imageEV=…"
    fun raw(filter: FilterSettings, kelvin: Int, tint: Int, denoise: Int): String
    // "LUT=<title>; strength=<s>; input=RAW; encoding=<ENC>; imageEV=<ev>; wb=<K>K; tint=<t>; exposure=0.0; highlights=0; shadows=0; denoise=<d>"
}
fun PhotoStorage.processAndSave(context, source, filter, target, saveOriginal, time, index, aspect, raw: RawOptions? = null): Uri
fun PhotoNames.isGrainRaw(displayName: String): Boolean   // "GRAIN_" prefix (GRAIN_EDIT_ included) and ".dng", any case
fun PhotoStorage.publishOrphanDng(context: Context, dng: File, time: String): Uri   // Pictures/Grain/GRAIN_<time>.dng
fun EditPairing.attachRawOriginals(rows: List<EditRow>): List<EditPair>   // drops *_original.dng rows, pairs them to their photo; *_original.jpg rows stay as they are
```

- RAW 分支（`raw != null` 時）：
  - 先 `RawDevelop.render`，再編碼 JPEG 95。`DngReader` 丟出的 `UnsupportedDngException` 照原樣往外丟，由呼叫端處理（佇列算一次失敗；編輯器顯示「照片無法解碼」）。
  - EXIF 從 `ExifInterface(source)`（DNG）複製現有 `exifTags`；UserComment 用 `PhotoComment.raw`。
  - 原圖：`PhotoNames.original(target, time, "dng")`，MIME `image/x-adobe-dng`。
  - 寫入沿用 pending → 一起公開 → 失敗全部刪掉。
  - 共用的部分抽成 private `publish(…)`，JPEG 分支也改用它。

- [ ] **Step 1: Write the failing tests**
  - `ImageFormatTest.dngKeepsItsTypeAndExtension`：`extension("image/x-adobe-dng") == "dng"`、`mimeType("image/x-adobe-dng") == "image/x-adobe-dng"`。
  - `PhotoNamesTest.rawNames`：
    - `rawOnly("20261207_101010_000") == "GRAIN_20261207_101010_000.dng"`
    - `rawOriginalName("GRAIN_x-2.jpg") == "GRAIN_x_original.dng"`
    - `rawOriginalName("GRAIN_x.dng") == null`
    - `isOriginal("GRAIN_x.dng") == false`
    - `isGrainRaw("GRAIN_x_original.dng")`、`isGrainRaw("GRAIN_x.DNG")`、`isGrainRaw("GRAIN_EDIT_x_original.dng")` 都是 true；`isGrainRaw("IMG_1234.dng")`、`isGrainRaw("GRAIN_x.jpg")` 都是 false
  - `EditPairingTest.rawOriginalsHangOnTheirPhotoAndJpgOriginalsStay`：輸入 `GRAIN_a.jpg`、`GRAIN_a_original.dng`、`GRAIN_b.jpg`、`GRAIN_b_original.jpg`，輸出三列，其中 a 帶著 dng 原圖，`GRAIN_b_original.jpg` 仍然是單獨一列。
  - `PhotoCommentTest`：
    - `jpegCommentIsUnchanged`：和改動前那行字串的輸出逐字相同（把舊字串複製進測試）。
    - `rawCommentStillIndexesTheFilm`：`FilmIndex` 從 RAW 版 comment 解析出的片名正確。
    - `rawCommentRecordsDevelopValues`：包含 `input=RAW`、`wb=5200K`、`denoise=45`。
- [ ] **Step 2: Run to fail**：`bash tools/gradle.sh :app:testDebugUnitTest --tests 'tw.luma.camera.storage.*' --tests 'tw.luma.camera.gallery.*'`。
- [ ] **Step 3: Implement**。`GalleryItem.original` 對有 DNG 原圖的相機照片要設好（給 Task 9 用）。
- [ ] **Step 4: Run to pass**：先跑同一組測試，再跑一次整套 `testDebugUnitTest`。
- [ ] **Step 5: Commit**：`git commit -m "Save RAW developed photos with their DNG original"`。

---

### Task 7: 顯影佇列

**Files:**
- Create: `app/src/main/java/tw/luma/camera/raw/RawJob.kt`、`app/src/main/java/tw/luma/camera/raw/RawQueue.kt`
- Test: `app/src/test/java/tw/luma/camera/raw/RawQueueTest.kt`、`RawJobTest.kt`

**Interfaces:**
- Consumes: `FilterSettings`、`LutEncoding`、`CubeLut`。
- Produces:

```kotlin
data class RawJob(val time: String, val lutId: String?, val strength: Float, val encoding: LutEncoding, val warmth: Float,
    val tint: Float, val brightnessEv: Float, val aspect: String, val kelvin: Int?, val wbTint: Int, val attempts: Int = 0) {
    fun toJson(): String
    fun filter(resolve: (String) -> CubeLut?): FilterSettings     // unresolved id → lut = null, other values kept
    companion object { fun fromJson(text: String): RawJob? }       // null on corrupt text; unknown keys ignored
}
class RawQueue(private val dir: File, private val scope: CoroutineScope,
    private val develop: suspend (RawJob, File) -> Uri, private val orphan: suspend (File, String) -> Uri,
    private val usableBytes: () -> Long = { dir.usableSpace }) {
    sealed interface Event { data class Saved(val uri: Uri) : Event; data class Kept(val uri: Uri) : Event }
    val pending: StateFlow<Int>
    val events: SharedFlow<Event>
    fun canAccept(): Boolean                 // pending < MAX_PENDING && usableBytes() >= MIN_FREE_BYTES
    fun dngFile(time: String): File          // dir/<time>.dng
    fun enqueue(job: RawJob)                 // writes <time>.json, then runs
    fun resume()                             // jobs with json+dng oldest first; dng without json → orphan
    companion object { const val MAX_PENDING = 8; const val MAX_ATTEMPTS = 3; const val MIN_FREE_BYTES = 200L shl 20 }
}
```

- 同一時間只跑一個工作。用 `scope` 和單一 `Mutex` 保證。
- 成功：刪掉 json 和 dng，送出 `Saved`。
- 失敗：`attempts + 1` 並寫回 json，不送事件（設計文件規定只在最後提示一次），這張留到下次 `resume()` 再試。
  - 失敗後 `attempts ≥ MAX_ATTEMPTS` 時：呼叫 `orphan(dng, time)`，送出 `Kept`，再刪掉兩個檔。
- 只有 DNG、沒有 json：直接呼叫 `orphan`。

- [ ] **Step 1: Write the failing tests**：用 `TemporaryFolder`、`StandardTestDispatcher` 和假的 develop／orphan。
  - `RawJobTest`：
    - `jsonRoundTripsEveryField`。
    - `corruptJsonIsNull`。
    - `missingLutDevelopsWithoutFilm`：`filter { null }.lut == null`，強度、冷暖等其他值保留。
  - `RawQueueTest`：
    - `successDeletesTheJobFiles`。
    - `failureKeepsFilesAndCountsAnAttempt`：json 的 attempts 變 1，沒有送出任何事件，同一次執行不會再呼叫 develop。
    - `thirdFailureKeepsTheDngInTheGallery`：orphan 被呼叫一次，參數是正確的 time，兩個檔都刪掉。
    - `resumeRunsOldestFirst`：建三個時間戳的工作，develop 被呼叫的順序要由舊到新。
    - `resumeTreatsADngWithoutJsonAsAnOrphan`。
    - `refusesWhenFullOrLowOnSpace`：塞到 `MAX_PENDING` 時 `canAccept() == false`；`usableBytes = { 100L shl 20 }` 時也是 false。
    - `pendingCountsQueuedAndRunningJobs`。
- 如果 `kotlinx-coroutines-test` 還沒加，先在 `app/build.gradle.kts` 加 `testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")`。
- [ ] **Step 2: Run to fail**：`bash tools/gradle.sh :app:testDebugUnitTest --tests 'tw.luma.camera.raw.RawQueueTest' --tests 'tw.luma.camera.raw.RawJobTest'`。
- [ ] **Step 3: Implement**。
- [ ] **Step 4: Run to pass**。
- [ ] **Step 5: Commit**：`git commit -m "Queue RAW development in the background"`。

---

### Task 8: 相機拍 RAW 並接上佇列

**Files:**
- Modify: `app/src/main/java/tw/luma/camera/camera/CameraEngine.kt`：
  - 建構子加 `onRawSupport: (Boolean) -> Unit = {}`。
  - `bind(…)` 加參數 `raw: Boolean = false`。
  - 新增 `fun previewFrame(deliver: (Bitmap?) -> Unit)`，內部用 `processor.capture` 取畫面，再縮成長邊 256 px。
- Create: `app/src/main/java/tw/luma/camera/raw/RawQueueHost.kt`（process 層級單例）
- Modify: `app/src/main/java/tw/luma/camera/CameraViewModel.kt`（`takePhoto` 的 RAW 分支、收佇列事件、LUT 載完後呼叫 resume）
- Modify: `app/src/main/java/tw/luma/camera/ui/CameraScreen.kt:213`（DisposableEffect 的 key 加 `state.originalMode`）、`:312`（呼叫 `bind` 時傳 `raw = it.originalMode == OriginalMode.RAW`）
- Test: `app/src/test/java/tw/luma/camera/raw/RawJobsTest.kt`

**Interfaces:**
- Consumes: `RawQueue`、`RawJob`（Task 7）、`PhotoStorage.processAndSave(…, raw)`、`publishOrphanDng`（Task 6）、`OriginalMode`、`rawShot`（Task 1）。
- Produces:

```kotlin
object RawQueueHost {
    fun queue(context: Context): RawQueue                 // dir = filesDir/raw-queue, scope = process SupervisorJob + Dispatchers.IO
    fun provideLuts(resolve: (String) -> CubeLut?)          // develop suspends until this has been called once
}
object RawJobs { fun snapshot(state: CameraUiState, time: String): RawJob }
```

- **`bind`**：在非錄影的那個分支裡，當 `raw && !dual` 時：
  - 取 `ImageCapture.getImageCaptureCapabilities(p.getCameraInfo(selector)).supportedOutputFormats`。名稱以 CameraX 1.6.2 的 API 為準，編譯不過就查該版 API 文件改正。
  - 包含 `ImageCapture.OUTPUT_FORMAT_RAW` 時，`ImageCapture.Builder().setOutputFormat(ImageCapture.OUTPUT_FORMAT_RAW)`，不設 ResolutionSelector。
  - 如果綁定時 CameraX 拒絕 `CAPTURE_MODE_MINIMIZE_LATENCY`，改用 `CAPTURE_MODE_MAXIMIZE_QUALITY`。
  - 最後呼叫 `onRawSupport(true)`；其他所有情況都呼叫 `onRawSupport(false)`。
  - 現有的 `capture(file, …)` 不用改：綁成 RAW 時，它寫出的就是 DNG。
- **worker**（`RawQueueHost` 內部）：
  - 等到 `provideLuts` 被呼叫過。
  - 呼叫 `PhotoStorage.processAndSave(ctx, dng, job.filter(resolve), SaveTarget.CAMERA, saveOriginal = true, time = job.time, aspect = FrameAspect.parse(job.aspect, FrameAspect.PHOTO_DEFAULT), raw = RawOptions(job.kelvin, job.wbTint))`。
  - orphan 用 `PhotoStorage.publishOrphanDng`。
- **`takePhoto`**，在 `state.rawShot` 時：
  1. `queue.canAccept()` 為 false 時：空間不足就 `message("儲存空間不足，無法拍 RAW")`；佇列已滿就什麼都不做直接 return。
  2. `time = PhotoStorage.timeStamp()`；`engine.capture(queue.dngFile(time), …)`。
  3. 成功後依序：`queue.enqueue(RawJobs.snapshot(snapshot, time))` → `engine.previewFrame { rawPreview = it }` → 把 `busy` 設回 false，`captureFeedback.savedPhoto(requestId)`。
  4. 失敗時刪掉 dng，走現有的錯誤訊息。
- **其他接線**：
  - 收集 `queue.pending` 寫進 `rawPending`。
  - `Event.Saved`／`Kept` 時：`savedUri = uri`、`thumbnail = loadMediaThumbnail(uri)`，`rawPending == 0` 時把 `rawPreview` 清成 null。
  - `Event.Kept` 另外呼叫 `message("這張 RAW 顯影失敗，已把 DNG 存進相簿")`。
  - LUT 庫載完後：`RawQueueHost.provideLuts { id -> state.luts.find { it.id == id }?.lut }`，接著 `queue.resume()`。
- **`RawJobs.snapshot`**：
  - `lutId = state.selectedLut`，強度、encoding、冷暖、色偏、亮度從 `state.filter` 取。
  - `aspect = state.photoAspect.name`。
  - `kelvin = state.capture.kelvin`，`wbTint = state.capture.tint`（只有相機設了手動 K 時才有值）。
  - 設計文件說工作描述要記「拍攝旋轉」。這份計畫不另存：CameraX 依 ImageCapture 的 targetRotation 寫進 DNG 的 Orientation，編輯器也只拿得到 DNG，所以兩邊都以 DNG 為準。Task 10 Step 5 如果發現 DNG 方向或前鏡頭鏡像和 JPEG 流程不同，再在 `RawJob` 加欄位補正。

- [ ] **Step 1: Write the failing test**：`RawJobsTest.snapshotTakesTheShutterMomentSettings`，給一個 `CameraUiState`（選了濾鏡、強度 0.7、FLOG2、3:4、手動 5200 K、tint 3），斷言 `RawJob` 每個欄位都對；沒設手動 K 時 `kelvin == null`。
- [ ] **Step 2: Run to fail**：`bash tools/gradle.sh :app:testDebugUnitTest --tests 'tw.luma.camera.raw.RawJobsTest'`。
- [ ] **Step 3: Implement** 上面全部。
- [ ] **Step 4: Verify**：
  - 跑 `bash tools/gradle.sh :app:testDebugUnitTest :app:compileDebugKotlin :app:compileDebugAndroidTestKotlin`，Expected：PASS 且 BUILD SUCCESSFUL。
  - 實拍留到 Task 10。
- [ ] **Step 5: Commit**：`git commit -m "Shoot RAW and develop it after the shutter"`。

---

### Task 9: 介面：RAW 標記、顯影中縮圖、編輯器開 DNG

**Files:**
- Modify: `app/src/main/java/tw/luma/camera/ui/CameraScreen.kt:558-562`：底片膠囊的 `Row` 在片名後面，於 `state.rawShot` 時顯示 `RawTag()`
- Modify: `app/src/main/java/tw/luma/camera/ui/CaptureControls.kt`：`SavedMediaButton` 加參數 `developing: Int = 0, developingPreview: Bitmap? = null`；新增 `RawTag()`
- Modify: `app/src/main/java/tw/luma/camera/editor/PhotoEditorSource.kt`：`preview(file, rawDng: Boolean)` 改回傳 `EditorPreview(bitmap: Bitmap, linear: LinearPixels?)`；`rawDng` 為 true 時走 `RawDevelop.preview(file, 1_500_000)`，否則照舊
- Modify: `app/src/main/java/tw/luma/camera/editor/PhotoEditorViewModel.kt`：
  - `PhotoEditorUiState` 加 `linear: LinearPixels? = null`。
  - `load` 從來源 Uri 查 `OpenableColumns.DISPLAY_NAME`，用 `PhotoNames.isGrainRaw` 決定 `rawDng`。別的 App 的 DNG 因此照一般照片開。
  - 單張存檔和 `saveBatch` 遇到 Grain DNG 來源時，把 `raw = RawOptions()` 傳給 `processAndSave`（第一階段一律用預設顯影值）。
  - `UnsupportedDngException` 和 GPU 錯誤都顯示現有的「照片無法解碼」，不當掉。
- Modify: `app/src/main/java/tw/luma/camera/editor/PhotoPreviewView.kt`：`submit(…, linear: LinearPixels? = null)`，有值時上傳 RGBA16F，並以 `linear = true` 繪製
- Modify: `app/src/main/java/tw/luma/camera/ui/GalleryScreen.kt`、`app/src/main/java/tw/luma/camera/gallery/GalleryViewModel.kt`：
  - 從檢視頁進編輯器時，有 `original` 而且名稱是 `.dng` 的照片，改開那個 DNG。
  - 「看原圖」解碼 DNG 失敗時，改用 `RawDevelop.preview(…).base`。
- Test: `app/src/test/java/tw/luma/camera/editor/PhotoEditorUiStateTest.kt`（擴充）；`app/src/androidTest/java/tw/luma/camera/ui/CameraExperienceDeviceTest.kt`（擴充，只編譯）

**Interfaces:**
- Consumes: `CameraUiState.rawShot`、`rawPending`、`rawPreview`（Task 1、8）；`RawDevelop.preview`、`LinearPixels`（Task 5）；`GalleryItem.original`（Task 6）。
- Produces: `@Composable internal fun RawTag(modifier: Modifier = Modifier)`。

**外觀**（對照已核准的草圖 B＋1）：
- `RawTag`：文字「RAW」，`labelSmall` 粗體，`MaterialTheme.colorScheme.primary`；1.2 dp 同色框，圓角 5 dp，左右 padding 4 dp；與片名間隔 6 dp。
- 顯影中（`developing > 0`）：
  - 縮圖先顯示 `developingPreview`（沒有就顯示現有縮圖），蓋一層黑色 45%。
  - 中間一個 22 dp 的金色圓弧轉圈；`motionEnabled() == false` 時改用現有的 `StaticBusyRing`。
  - `developing > 1` 時右上角放一個 16 dp 金色圓，用 `onPrimary` 顏色寫數字。
  - `stateDescription` 設成「顯影中」。
- 快門：`state.rawShot && state.rawPending >= RawQueue.MAX_PENDING` 時停用，條件加進 `CameraCaptureButton` 的 enabled。

- [ ] **Step 1: Write the failing tests**
  - `PhotoEditorUiStateTest.rawPreviewKeepsTheEditorUsable`：`bitmap` 和 `linear` 都有值時 `canEdit == true`。
  - `CameraExperienceDeviceTest.originalTileCyclesOffJpgRaw`：點三次 testTag 為 `original-mode` 的格子，值依序是「JPG」「RAW」「關」（只編譯）。
- [ ] **Step 2: Run to fail**：`bash tools/gradle.sh :app:testDebugUnitTest --tests 'tw.luma.camera.editor.PhotoEditorUiStateTest'`。
- [ ] **Step 3: Implement**。
- [ ] **Step 4: Verify**：跑 `bash tools/gradle.sh :app:testDebugUnitTest :app:lintDebug :app:assembleDebugAndroidTest`。Expected：PASS，lint 沒有新的 error。
- [ ] **Step 5: Commit**：`git commit -m "Show RAW state in the camera and open DNG originals in the editor"`。

---

### Task 10: S24 實機驗證與校正

**Files:**
- Modify: `app/src/main/java/tw/luma/camera/raw/RawTone.kt`（只改 `KNEE` 和 `BASE_EXPOSURE_EV` 兩個常數）
- Modify: `docs/device-validation.md`（新增「RAW」一節，寫下實測結果）
- Create: `docs/raw-develop-phase1.md`（記錄量測數據與校正值）

- [ ] **Step 1: 建 personal 版並安裝**：
  - `bash tools/gradle.sh :app:lintPersonal :app:assemblePersonal`
  - 確認 `adb devices` 只有 S24。
  - `adb install -r <personal apk>`，結果要是 `Success`。不准解除安裝，不准裝 debug 版。
- [ ] **Step 2: 核對 DNG**：
  - 開 RAW 在 1× 拍一張，`adb pull` 下 `GRAIN_*_original.dng`。
  - 用 Task 2 的讀取器（寫一個 JVM 臨時測試，或用 `exiftool`）列出所有欄位，確認：ForwardMatrix、AsShotNeutral、BlackLevel、WhiteLevel、Orientation、OpcodeList3 都在。
  - 缺任何一個欄位就停下來回報，不要猜。
  - 另外用手動 5000 K 拍一張，記下它的 AsShotNeutral 是否對應 5000 K。如果不對應，編輯器重開這張時白平衡會和相機成品不同；把結果寫進記錄，留給第二階段（撥盤預設「拍攝值」）處理。
- [ ] **Step 3: 鏡頭與倍率**：
  - 0.6×、1×、3×、前鏡頭各拍一張。顏色明顯錯（例如整張偏色）的倍率，加規則 `RawZoomRule.allows(zoom: Float): Boolean`，在 `CameraEngine` 讓那些倍率的 `onRawSupport` 回報 false，再補一個 JVM 測試。
  - 前後同拍時不能出現 RAW 標記。
- [ ] **Step 4: 曝光與色調校正**：
  - 日光下拍灰卡，RAW 開和關各一張，用同一款 KODAK 濾鏡、強度 100%。
  - 調 `BASE_EXPOSURE_EV`，讓兩張的中灰亮度相差在 ±1/3 EV 以內。
  - 拍高反差場景調 `KNEE`，讓亮部比 JPEG 流程保留得多，而且中灰不變。
  - 鎢絲燈下灰卡要是中性灰。
- [ ] **Step 5: 方向與構圖**：直拿、橫拿、前鏡頭各拍 3:4、9:16、1:1、2:3。成品方向、裁切要和關掉 RAW 時一致；看邊緣直線確認變形校正有效。
- [ ] **Step 6: 暗處、速度、穩定性**：
  - ISO 1600／3200／6400 各拍一張給使用者看噪點。
  - 用 `adb shell perfetto` 或 systrace 記 `Grain.raw.*`，量每張顯影時間（目標 ≤ 3 秒）和連拍 10 張多久消化完。
  - 連拍到一半把 App 滑掉，重開後佇列要做完，相簿不能少照片、不能有 pending 項目。
- [ ] **Step 7: 相簿與編輯器**：
  - 相機分頁每張 RAW 照片只出現一次。
  - 「看原圖」能顯示 DNG。
  - 從檢視頁進編輯器時開的是 DNG，換濾鏡後存檔，成品配一份 `_original.dng`。
  - 關掉 RAW 再拍，行為和 0.8.3 一樣。
- [ ] **Step 8: 記錄**：把量測數據、校正值、哪些項目沒驗到，寫進 `docs/raw-develop-phase1.md` 和 `docs/device-validation.md`。沒做的項目要明寫「未驗證」。
- [ ] **Step 9: Commit**：`git add` 上面三個檔，`git commit -m "Calibrate RAW development on S24"`。
  - 發版（改 `versionName`／`versionCode`、寫 `docs/releases/<versionName>.md`）只有在使用者要求時才照 CLAUDE.md 的流程做。
