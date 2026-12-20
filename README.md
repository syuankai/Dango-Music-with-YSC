# NewPipe Music Player（Minecraft Forge 1.20.1 模組）

在 Minecraft 裡直接聽音樂的**純客戶端**模組。用 [NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor) 解析 YouTube（以及 SoundCloud、Bandcamp、PeerTube、MediaCCC 等 NewPipe 支援的服務）的音訊串流，串流播放、不下載檔案到硬碟。

## 功能

- 按 **M**（可在按鍵設定改）或輸入 `/music open` 開啟播放器 GUI
- 輸入框貼上網址直接播放（支援 `youtu.be`、`/shorts/`、`/live/`、`/embed/`、`music.youtube.com` 等連結形狀，自動正規化）；打歌名關鍵字則列出 **搜尋前 5 名結果**讓你挑（點選播放，**Shift+點選加入播放清單**）
- **播放清單**：加入歌曲、播完自動接下一首；清單存檔在 `config/newpipemusic-playlist.txt`，下次開遊戲自動還原
- **YouTube 播放清單匯入**：貼上含 `list=` 的網址整份匯入（上限 100 首，輪到播時才逐首解析）
- **迷你播放器**：遊戲進行中右上角懸浮顯示歌名、播放時間、下一首預告、清單剩餘首數與進度條（M 介面可開關，設定會存檔）
- 播放 / 暫停 / 繼續 / 停止 / 下一首、音量滑桿（音量會存檔）、快轉倒退
- 指令：`/music play|add|playlist|next|queue|clear|pause|stop|seek <秒>|volume <0-100>|open`
- 解析快取（30 分鐘）、搜尋快取、預先解析下一首，接歌更順
- 介面繁體中文（zh_tw）+ 英文（en_us）語言檔

## 播放方式與選型理由（省資源）

| 方案 | 問題 |
|---|---|
| Java Sound + JLayer/mp3spi | 只能播 MP3；YouTube 音訊幾乎沒有 MP3（多為 M4A/AAC、WebM/Opus） |
| JAAD（AAC 解碼） | 只有 AAC 解碼器，MP4 解封裝對 HTTP 串流不友善（moov 位置、seek 都要自己處理） |
| VLCj / ffplay 外部程序 | 要使用者另外裝 VLC/ffmpeg，跨平台路徑與程序管理麻煩，資源占用也大 |
| **Lavaplayer（採用）** | 純 Java 串流解封裝 + 解碼，支援 M4A/AAC、MP3、WAV；HTTP range 串流、不落地；輸出 44.1kHz PCM frame 給 Java Sound 的 `SourceDataLine` |

採用 `dev.arbjerg:lavaplayer:2.2.7`（Lavalink 維護的 fork，Apache-2.0），**內含 `lavaplayer-natives`**（AAC 解碼需要原生庫）。串流優先挑 Opus/WebM（連續串流、seek 友善），其次 M4A/AAC、MP3。CPU 占用約一個音訊解碼的量（現代 CPU 約 1–3%），加上每 20 ms 複製一個 PCM frame，遠比開瀏覽器或 ffmpeg 輕。

## 安裝

1. 安裝 Minecraft **1.20.1** + **Forge 47.x**（開發用 47.4.32，`mods.toml` 接受 `[47,)`）
2. 把 `newpipemusic-<版本>.jar`（無後綴的那個，不要拿 `-jarjar`/`-shadow`/`-unobfuscated`）放進 `.minecraft/mods/`
3. 啟動遊戲，進世界後按 **M**

純客戶端模組：`clientSideOnly=true`，伺服器不用裝，連多人伺服器不會出現紅叉。

## 從原始碼編譯

需要 **JDK 17**（1.20.1 的 Forge 工具鏈要求）。

```bash
./gradlew build
# 產物：build/libs/newpipemusic-<版本>.jar（JarInJar 內含相依套件）
./gradlew runClient   # 開發環境直接開遊戲測試
```

相依套件（都打包進 jar）：

- `com.github.TeamNewPipe:NewPipeExtractor:v0.27.2`（JitPack，GPL-3.0-or-later）
- `dev.arbjerg:lavaplayer:2.2.7` + `lavaplayer-natives`（Maven Central，Apache-2.0）
- 及兩者的傳遞相依（kotlin-stdlib、jsoup、rhino、protobuf-javalite、nanojson、httpclient、jackson 等）

## 使用方式

- GUI：按 M → 貼網址直接播；打歌名 → 從前 5 名結果挑（Shift+點 = 加入清單）；「＋ 加入播放清單」把輸入框內容（或 YT 播放清單網址）加入清單；「⏭ 下一首」跳歌
- 指令：`/music play lofi hip hop`、`/music add <歌名或網址>`、`/music playlist <YT清單網址>`、`/music next`、`/music queue`、`/music clear`、`/music seek 30`（快轉 30 秒，負數倒退）
- 音量：GUI 滑桿或 `/music volume 50`（會存檔）
- 迷你播放器：M 介面開關，設定與音量存在 `config/newpipemusic.properties`

## 已知限制

- **YouTube 隨時會改版**：NewPipe Extractor 靠解析 YouTube 前端，Google 改版或擋 IP（reCAPTCHA / 403）時會暫時失效，要等 Extractor 更新後重新編譯本模組。這是所有 NewPipe 類工具的共同宿命。
- **服務條款**：用第三方工具存取 YouTube 串流可能違反 YouTube 服務條款，請自行評估、僅供個人使用，不要拿來散布或營利。
- 直播、年齡限制、地區限制內容可能解析失敗；YT 播放清單匯入上限 100 首（第一頁）。
- 音訊走 Java Sound，不經過 Minecraft 的音量設定；遊戲內音量滑桿不會影響音樂，請用模組自己的音量。
- 播放清單還原後不會自動開始播，用 `/music next` 或 GUI「⏭ 下一首」開始。

## 授權

本模組內含 **NewPipe Extractor（GPL-3.0-or-later）**，因此整個模組以 **GPL-3.0-or-later** 散布：你可以自由使用、修改、再散布，但散布修改版時必須同樣以 GPL 釋出並提供原始碼。Lavaplayer 為 Apache-2.0。Minecraft/Forge 本身的授權不受影響。

## 專案結構

```
src/main/java/dev/newpipemusic/
├── NewPipeMusicMod.java          # @Mod 入口
├── client/
│   ├── ClientEvents.java         # 按鍵 M、/music 指令
│   ├── MusicScreen.java          # GUI（搜尋挑選、加入清單、下一首）
│   ├── MusicOverlay.java         # 右上角迷你播放器
│   └── MusicConfig.java          # 設定存檔（音量、迷你播放器開關）
├── extractor/
│   ├── HttpDownloader.java       # NewPipe Downloader（java.net.http 實作）
│   └── ExtractorService.java     # 網址解析 / 搜尋 / YT 播放清單 / 挑音訊串流 / 快取
└── player/
    └── MusicPlayer.java          # Lavaplayer 解碼 + Java Sound 輸出 + 播放清單佇列/存檔
```
