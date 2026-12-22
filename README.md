# dangomusic-with-YSC（miusplayer）

[English](README.en.md)

Minecraft 音樂播放器模組，按 **M** 開啟。在遊戲裡搜尋、播放
**Y**ouTube / **S**potify / **S**oundCloud（YSC）的音樂，
附封面、波形進度條與同步歌詞。現代版介面改自 DangoMusic，
來源邏輯是 miusplayer 自己的——沒有網易雲 / QQ 音樂 / 酷狗來源。

![icon](src/main/resources/assets/dangomusic/icon.png)

## 支援版本（14 個目標）

| Minecraft | 載入器 |
|---|---|
| 1.20.1 | Forge、Fabric |
| 1.21.1 | NeoForge、Fabric |
| 1.21.10 | NeoForge、Fabric |
| 1.21.11 | NeoForge、Fabric |
| 26.1.2 | NeoForge、Fabric |
| 26.2 | NeoForge、Fabric |
| 26.3 | NeoForge、Fabric |

下載時選對應版本與載入器的 jar 即可，功能相同。
（1.8.9 不支援：來源邏輯需要 Java 17+。）

## 兩個版本

| 版本 | 位置 | 介面 |
|---|---|---|
| 現代版 | repo 根目錄（26.x 在 `modern26/`） | DangoMusic UI 框架（GPL-3.0），現代播放器版面 |
| Minecraft 風格版 | `minecraft-style/` | 原生 Minecraft 畫面，毛玻璃面板 |

兩版共用同一套來源邏輯：**YouTube + SoundCloud**
（NewPipe Extractor）與 **Spotify**（公開連結解析＋帳號同步）。

## 功能

- 遊戲內搜尋與播放 YouTube / SoundCloud（串流，不下載檔案），不用登入
- **Spotify 公開連結免登入**：在任一搜尋欄貼上公開播放清單／專輯／單曲
連結，直接解析曲目並配對 YouTube 播放（YouTube 播放清單連結也可以）
- **儲存的歌單**：在播放清單頁的「儲存」分頁貼上 Spotify／YouTube
播放清單連結就能存到本地（`config/dangomusic/saved-playlists.json`），
重開遊戲還在，開啟時重新讀取最新曲目
- Spotify 帳號同步（用你自己的 Client ID，PKCE 授權）：
播放清單、紅心、專輯同步，播放配對到 YouTube，Spotube 式做法
（官方 API 有 Premium 限制，見下方說明）
- 同步歌詞（LRCLIB）、封面、播放佇列、推薦歌單架
- **浮空歌詞 HUD 與靈動島**：不開介面也能看歌詞與播放狀態
- 現代 UI：上方分頁、播放清單欄、底部播放列、波形進度條、
果凍選取膠囊、設計畫布縮放，繁體中文介面
- 暫停只停聲音線路——即時續播，不失真；卡住自動跳下一首（watchdog）

## Spotify 說明

### 免登入：公開連結解析（推薦）

在搜尋欄貼上 `open.spotify.com/playlist/...`（專輯、單曲也可以），
模組會讀取公開的 embed 頁面解析曲目，再逐首配對 YouTube 播放。
不用帳號、不用 Client ID。

限制：只支援公開清單；embed 可能只給前約 100 首；
搜尋欄解析出的清單只存在本次遊戲 session；想留著的話，
到播放清單頁的「儲存」分頁貼上連結存起來，重開遊戲還在。

### 登入同步：官方 Web API（有 Premium 限制）

帳號同步走 Spotify 官方 Web API，用你自己的 Client ID + PKCE 授權，
token 只存在本機設定。注意 Spotify 目前的規定：

> Development Mode 的 App，**擁有者帳號需要 Spotify Premium**，
> 免費帳號即使把自己加進 User Management，登入後 API 仍可能回 403。
> 沒有 Premium 的話，請用上面的公開連結解析。

設定步驟（有 Premium 時）：

1. 到 https://developer.spotify.com/dashboard 建立一個 App
2. Redirect URI 填 `http://127.0.0.1:43821/callback`
3. 在 App 的 User Management 加入自己的帳號
4. 把 Client ID 填進模組設定（或登入視窗）
5. 遊戲內開啟登入，瀏覽器授權後，把跳轉回來的完整網址貼回來

本專案不使用 Spotify 內部／私有 API，也不攔截 `sp_dc` cookie。

## 原理

- **串流播放**：音訊即時串流，不存檔到硬碟；只有設定、
token 文字與解出的原生函式庫會落地，封面在記憶體中解碼。
- **YouTube / SoundCloud**：用 NewPipe Extractor 搜尋並解析出
直連串流網址，再交給 Lavaplayer 解碼（Opus/WebM、AAC/M4A 等）。
- **Spotify**：只做中繼資料與播放清單同步，不直接播 Spotify 音訊；
每首歌用歌名＋藝人配對到 YouTube 播放（Spotube 式）。
- **歌詞**：向 LRCLIB 查詢同步歌詞。會先清理 YouTube 標題
（、官方 MV、字幕尾綴、feat. 等），再以歌名／歌手相似度
＋時長評分挑版本，避免 live/remix 版造成整首漂移或顯示錯歌。
- **介面**：現代版直接改自 DangoMusic 的 Kotlin UI 框架
（OpenGL shader 繪製液態玻璃、波形、歌詞特效），
底層換成 miusplayer 自己的來源邏輯；浮空歌詞、靈動島等
原有功能都保留。

## 使用的技術

- **語言**：Kotlin + Java
- **建置**：Gradle、Architectury Loom（1.20.1–1.21.11）、
Fabric Loom / ModDevGradle（26.x）、Shadow（依賴打包）
- **繪圖**：OpenGL / GLSL shader（玻璃、形狀、字體、圖片）
- **音訊**：Lavaplayer 解碼、Java Sound / OpenAL 輸出
- **解析**：NewPipe Extractor
- **CI**：GitHub Actions（push 自動編譯全部 14 個目標，
`v*` tag 自動發 Release）

## 使用的服務

| 服務 | 用途 |
|---|---|
| YouTube | 搜尋、串流播放、封面 |
| SoundCloud | 搜尋、串流播放 |
| Spotify（公開 embed） | 公開播放清單／專輯／單曲連結解析，免登入 |
| Spotify Web API | 登入（PKCE）、播放清單/紅心/專輯同步、搜尋（需 Premium） |
| LRCLIB | 同步歌詞 |

## 建置

GitHub Actions 會編譯全部目標（`v*` tag 另發 Release）。
本機建置：1.20.1–1.21.11 用 JDK 21，26.x 用 JDK 25：

```
gradle:1.20.1-forge:build --no-daemon
gradle:26.3-neoforge:build --no-daemon -p modern26
```

Minecraft 風格版在 `minecraft-style/`，用 JDK 17 建置。

## 鳴謝

這個專案站在很多人的肩膀上，謝謝所有被我們用到的技術的開發者：

- **DangoMusic**（Sorihiko，https://github.com/Sorihiko/DangoMusic）
—— 現代版 UI 框架直接改自這個專案，GPL-3.0
- **NewPipe Extractor**（TeamNewPipe，GPL-3.0）
—— YouTube / SoundCloud 解析
- **Lavaplayer**（Apache-2.0）—— 音訊解碼
- **LRCLIB** —— 免費的同步歌詞服務
- **Inter 字體**（SIL OFL 1.1）
- **Architectury Loom、Fabric Loom、ModDevGradle、Shadow、Kotlin、
Gradle** 等建置工具的維護者
- 以及所有上游函式庫與工具的開發者，沒有你們就沒有這個模組

另外鳴謝 **AI 技術**：本專案由作者與 AI 助手 **Muse**（Meta）
一起開發——寫程式、除錯、審查、文件，幾乎每個版本都有它的份。
謝謝它陪我們燒掉一整個晚上的 token。🐱

## 授權

**GPL-3.0-or-later**。詳見 `NOTICE.md`。
與 YouTube、Spotify、SoundCloud、Mojang、Microsoft 無任何隸屬關係。
