# RAW 第二階段：編輯器「調整」分頁

設計見 `docs/superpowers/specs/2026-12-07-raw-develop-design.md` 第 6 節，計畫見 `docs/superpowers/plans/2026-12-08-raw-phase2-adjust.md`。實機清單在 `docs/device-validation.md` 的「編輯器『調整』」。

## 已驗證

- 2026-12-08：JVM 測試、`lintDebug`、`assembleDebugAndroidTest`、CI 腳本測試全部通過；`lintPersonal`、`assemblePersonal` 通過。
- personal 版（0.8.4／66，分支 `claude/raw-phase2-adjust`）用正式憑證 `e6c756c9…17c8` 簽章、不是 debuggable、含十款富士 LUT，已用 `adb install -r` 裝到 S24（SM-S9210）。

## 實機找到並修正的問題

（尚無。）

## 未驗證

手機上沒有 DNG，而且安裝時手機鎖著，以下全部還沒在 S24 上看過：

- 「調整」分頁的工具與順序、只開一張照片時才出現、一張照片勾兩款濾鏡的兩張成品。
- 拖曝光、亮部、暗部是否跟手；拖白平衡、降噪的延遲。
- 每個工具的「重設」、「原圖」比較、RAW 標記。
- 成品與預覽一致、EXIF 備註的數值。
- 切到別的 App 或被系統回收後的還原；連續開關 RAW 照片十次的記憶體。
- `androidTest` 裡的 `RawEditSessionDeviceTest`、`PhotoAdjustPanelDeviceTest`、`LutRendererDeviceTest.linearToneFollowsRawTone` 只編譯、未實機。
