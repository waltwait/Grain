# RAW 第一階段：S24 實機記錄

設計見 `docs/superpowers/specs/2026-12-07-raw-develop-design.md`，計畫見 `docs/superpowers/plans/2026-12-07-raw-phase1-camera.md`。以下是 2026-12-08 在 S24（SM-S9210）上用 0.8.4 personal 版驗到的部分；Task 10 的校正還沒做完。

## 已驗證

- 主鏡頭綁成 RAW_JPEG：同時開 1440×1080 預覽、4080×3060 JPEG 與 4080×3060 RAW16 串流，片名旁出現 RAW 標記。
- DNG 欄位（1×、自動白平衡）：ForwardMatrix1／2、ColorMatrix1／2（D65、標準光源 A）、CameraCalibration1／2、AsShotNeutral（0.484 1 0.656）、BlackLevel 256.59（RATIONAL，2×2）、WhiteLevel 4095、Orientation 6、OpcodeList2（GainMap ×4）、OpcodeList3（WarpRectilinear）、ActiveArea 0 0 3060 4080、DefaultCrop 8 8／4064×3044、未壓縮、每列一個 strip（3060 個）。DngReader 都能讀。
- `android.sensor.info.lensShadingApplied = TRUE`，與規格假設一致，所以不套 OpcodeList2 的 GainMap；四角亮度仍要用白牆確認。
- 拍 RAW 後成品 JPG 與 `_original.dng` 成對出現在 Pictures/Grain；相簿「看原圖」的 DNG 方向正確（直拿）。

## 實機找到並修正的問題

- 新裝後第一次拍 RAW 誤報「儲存空間不足」：`raw-queue` 資料夾還沒建立時 `File.usableSpace` 是 0。測試 `RawQueueTest.aFreshInstallWithNoQueueFolderYetAcceptsAPhoto`。
- RAW 照片沒有進相簿：CameraX 1.6.2 的 RAW_JPEG 拍攝每寫完一個檔案就呼叫一次 `onImageSaved`（`OutputFileResults.imageFormat` 分別是 32 與 256）。JPEG 先寫完時，DNG 還不在，佇列把工作當成沒有檔案而刪掉。改成等到要的格式寫完（`PairedCapture`）。測試 `PairedCaptureTest`。修正前拍的三張在下次開 App 時以未顯影的 DNG 存回相簿。
- 「看原圖」的 DNG 方向錯：系統 ImageDecoder（Skia SkRawCodec）只有在 DNG 內嵌 JPEG 預覽時才套用 Orientation，DngCreator 寫的 DNG 沒有預覽。改成 Grain 讀得懂的 DNG 由 Grain 自己顯影。測試 `ViewerDecodeTest`。

## 未驗證

- `BASE_EXPOSURE_EV` 與 `KNEE` 仍是預設值，沒有用灰卡對 JPG 校正；鎢絲燈中性灰、高反差亮部都沒拍。
- 手動 5000 K 時 AsShotNeutral 是否對應 5000 K。
- 0.6×、3×、前鏡頭的 RAW：0.8.7 起每個倍率都拍 RAW，數位放大寫進 DNG 的 DefaultCrop（依相機回報的 `LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID` 判斷是哪顆鏡頭，沒有回報時用各鏡頭焦距換算的倍率）。HAL 是否真的從當下那顆鏡頭出 RAW、DNG 用的是邏輯相機（主鏡頭）的色彩矩陣是否適用於廣角與長焦，都還沒在實機看過。
- 橫拿、前鏡頭與 3:4 以外比例的方向與裁切。
- 白牆四角亮度、變形校正後的邊緣直線。
- ISO 1600／3200／6400 噪點、每張顯影時間、連拍 10 張、連拍中途滑掉 App 後的接續。
- 編輯器從 DNG 換濾鏡存檔、關掉 RAW 時與 0.8.3 行為一致。
- 系統相簿與「我的檔案」裡 DNG 的縮圖方向（由系統產生，Grain 改不了）。
