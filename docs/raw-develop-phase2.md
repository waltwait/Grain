# RAW 第二階段：編輯器「調整」分頁

設計見 `docs/superpowers/specs/2026-12-07-raw-develop-design.md` 第 6 節，計畫見 `docs/superpowers/plans/2026-12-08-raw-phase2-adjust.md`。實機清單在 `docs/device-validation.md` 的「編輯器『調整』」。

## 已驗證

- 2026-12-08：審查修正與小問題處理後，JVM 測試 439/439、`lintDebug`（0 錯誤）、`assembleDebugAndroidTest`、CI 腳本測試全部通過；`lintPersonal`、`assemblePersonal` 通過。
- personal 版（0.8.4／66，分支 `claude/raw-phase2-adjust`，含上述修正）用正式憑證 `e6c756c9…17c8` 簽章、不是 debuggable、含十款富士 LUT，23:12 用 `adb install -r` 裝到 S24（SM-S9210）。

## 審查找到並修正的問題

都有 JVM 測試，還沒在手機上看過。

- 亮部 −100 時，中灰以上一格的反差只剩原本的十分之一，天空會出現色階斷層。亮部的作用範圍從 2.5 格放寬到 3.75 格，反差最少保留 0.4。
- 綠色或洋紅偏移的 RAW（例如螢光燈下）一碰白平衡就跳色：選了色溫後從色溫曲線算起，丟了拍攝時的色偏。現在選色溫時會加回拍攝時的色偏，編輯器的「色偏」仍以拍攝值為 0。
- 重新顯影時記憶體不足會讓 App 閃退，現在改顯示「預覽暫時無法顯示」。
- 顯影失敗後，下一張畫面就把訊息清掉，「重試」也只會重畫舊的預覽，要動滑桿才能存檔。現在訊息會留著，「重試」會用同樣的數值重新顯影。
- 審查的小問題也一併處理：
  - 切換「濾鏡」「調整」分頁不再重置選中的工具和分組。
  - RAW 編輯在上傳 GPU 後放掉約 24 MB 的感光值；同時開多張時不再開編輯工作階段。
  - 相機拍的 RAW 在 EXIF 的 `exposure` 回到 0.0。
  - 工具列的曝光只顯示「+0.3」。
  - 裝置測試補上暗部，並新增編輯預覽和一般預覽相同的測試。

## 未驗證

手機上沒有 DNG，而且安裝時手機鎖著，以下全部還沒在 S24 上看過：

- 「調整」分頁的工具與順序、只開一張照片時才出現、一張照片勾兩款濾鏡的兩張成品。
- 拖曝光、亮部、暗部是否跟手；拖白平衡、降噪的延遲；亮部 −100 的天空有沒有斷層；螢光燈下的 RAW 碰白平衡會不會跳色。
- 顯影失敗時的「重試」（很難故意觸發，靠 JVM 測試）。
- 每個工具的「重設」、「原圖」比較、RAW 標記。
- 成品與預覽一致、EXIF 備註的數值。
- 切到別的 App 或被系統回收後的還原；連續開關 RAW 照片十次的記憶體。
- `androidTest` 裡的 `RawEditSessionDeviceTest`（含 `sessionPreviewMatchesThePlainPreview`）、`PhotoAdjustPanelDeviceTest`、`LutRendererDeviceTest.linearToneFollowsRawTone` 只編譯、未實機。
- 切換分頁保留工具與分組（沒有自動測試，要在手機上看）。
