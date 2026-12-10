# 請 AI 幫你裝

[← 回首頁](../../README.md)

不會下指令也沒關係。你只要在電視上按幾下，其他交給會操作電腦的 AI 助理（Claude Code、Codex、Gemini CLI 這一類）。

琉璃只是一個主畫面 App：**不停用、不移除電視上任何原廠的東西**，不用 Root、不用刷機。不喜歡，解除安裝就回到原樣。

## 你要做的三件事

1. **電視打開偵錯**：設定 › 裝置偏好設定 › 關於 › 在「版本號碼」（或 Android TV OS 版本）上連按 7 下 › 返回 › 開發人員選項 › 打開「USB 偵錯」；有「網路偵錯」或「ADB 偵錯」也打開。各家電視的選單名稱會有點不同。
2. **查電視的 IP**：設定 › 網路 › 你連的那個網路，會看到像 `192.168.1.23` 的數字。電腦和電視要連同一個 Wi-Fi。
3. **把下面這段話貼給 AI**，IP 換成你的：

```text
幫我把琉璃 Launcher 裝到我的 Android TV，電視 IP 是 192.168.1.23。
請照 https://github.com/candy999/liuli-launcher 裡的 docs/guide/ai-install.md 做，
每一步做完用截圖或指令確認，再告訴我結果。
```

電視跳出「要允許 USB 偵錯嗎？」時，用遙控器選「允許」。這一步只能你自己按。

裝完之後，**回到開發人員選項把偵錯關掉**。

## 給 AI 助理的步驟

你是在使用者的電腦上操作的助理。照下面做，每一步都先確認再往下；不確定的事問使用者，不要猜。

**不可以做的事**

- 不要停用、解除安裝或清除電視上任何既有的套件與資料（不要用 `pm disable-user`、`pm uninstall`、`pm clear`）。琉璃不需要。
- 只從 `https://github.com/candy999/liuli-launcher/releases` 下載 APK，不要用其他來源。
- 「允許偵錯」的對話框由使用者自己按，不要想辦法繞過。

**步驟**

1. 確認電腦上有 `adb`（Android SDK Platform-Tools）。沒有的話，告訴使用者要從 Android 開發者網站下載，取得同意後再裝。
2. `adb connect <電視 IP>:5555`，再用 `adb devices` 確認。顯示 `unauthorized` 就請使用者在電視上按「允許」。之後每個指令都加 `-s <電視 IP>:5555`，避免操作到使用者接在電腦上的其他裝置。
3. 確認是電視、版本夠新：`adb -s … shell getprop ro.build.version.sdk` 要 21 以上（Android 5.0）。
4. 從 `https://api.github.com/repos/candy999/liuli-launcher/releases/latest` 找到名稱是 `LiuliLauncher-版本.apk` 的檔案，下載前告訴使用者檔名與大小，下載到一個新的空資料夾。
5. 安裝：`adb -s … install -r LiuliLauncher-版本.apk`。出現 `INSTALL_FAILED_UPDATE_INCOMPATIBLE` 表示電視上有不同簽章的舊版，請使用者決定要不要先移除舊版，不要自己移除。
6. 打開：`adb -s … shell am start -n tw.liuli.launcher/com.snellglass.tv.MainActivity`，然後截圖確認畫面出來了：`adb -s … exec-out screencap -p > shot.png`（有些電視要改成先存到 `/sdcard/` 再 `adb pull`）。
7. 設成主畫面（按 Home 鍵會回到琉璃）。先問使用者要不要：
   - 試 `adb -s … shell cmd package set-home-activity tw.liuli.launcher/com.snellglass.tv.MainActivity`，再用 `adb -s … shell cmd package resolve-activity -c android.intent.category.HOME` 確認。
   - 指令不支援或被原廠主畫面搶回去時，請使用者在琉璃裡操作：設定 › 進階 › 預設主畫面；有些電視還要到 設定 › 遙控器按鍵 啟用按鍵服務。這兩個都是使用者自己在電視上按，不要用指令代為開啟無障礙服務。
8. 請使用者在琉璃的 設定 › 地點 選縣市與鄉鎮市區，天氣、空氣品質、水庫、藝文活動才會是他那裡的。
9. 收尾：`adb disconnect <電視 IP>:5555`，提醒使用者到開發人員選項把偵錯關掉，並刪掉下載的 APK（如果使用者不需要保留）。

**要還原**

`adb -s … uninstall tw.liuli.launcher`，或在電視的 設定 › 應用程式 裡解除安裝。原廠主畫面沒有被動過，會自己回來。

## 不想用 AI

用隨身碟或檔案管理 App 裝也可以，見[安裝與更新](install.md)。
