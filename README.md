# miusplayer

[English](README.en.md)

Minecraft 音樂播放器模組。支援版本：1.20.1 (Forge/Fabric)、1.21.1 / 1.21.10 / 1.21.11 (NeoForge/Fabric)、26.1.2 / 26.2 / 26.3 (NeoForge/Fabric)。在遊戲裡搜尋、播放
YouTube / SoundCloud，同步你的 Spotify 播放清單（配對到 YouTube
播放），附同步歌詞與封面。

![icon](icon.webp)

## 兩個版本

| 版本 | 位置 | 介面 |
|---|---|---|
| 現代版 | repo 根目錄 | DangoMusic UI 框架（GPL-3.0），現代播放器版面 |
| Minecraft 風格版 | `minecraft-style/` | 原生 Minecraft 畫面，毛玻璃面板 |

兩版共用同一套來源邏輯：**YouTube + SoundCloud**
（NewPipe Extractor）與 **Spotify** 播放清單同步。
沒有網易雲 / QQ 音樂 / 酷狗來源。

## 功能

- 遊戲內搜尋與播放（串流，不下載檔案）
- Spotify 帳號同步（用你自己的 Client ID，PKCE 授權）；
  播放清單配對到 YouTube 播放，Spotube 式做法
- 同步歌詞、封面、播放佇列、播放紀錄
- 現代 UI：上方分頁、播放清單欄、底部播放列、
  果凍選取膠囊、設計畫布縮放
- 暫停只停聲音線路——即時續播，不失真

## 原理

- **串流播放**：音訊即時串流，不存檔到硬碟；只有設定、紀錄、
  token 文字與解出的原生函式庫會落地，封面在記憶體中解碼。
- **YouTube / SoundCloud**：用 NewPipe Extractor 搜尋並解析出
  直連串流網址，再交給 Lavaplayer 解碼（Opus/WebM、AAC/M4A 等）。
- **Spotify**：只做中繼資料與播放清單同步，不直接播 Spotify 音訊；
  每首歌用歌名＋藝人配對到 YouTube 播放（Spotube 式）。
  登入走 PKCE 流程，用你自己的 Client ID，token 只存在本機設定。
- **歌詞**：向 LRCLIB 查詢同步歌詞，依時長精確配對版本，
  避免 live/remix 版造成整首漂移。
- **介面**：現代版直接改自 DangoMusic 的 Kotlin UI 框架
  （OpenGL shader 繪製液態玻璃、波形、歌詞特效），
  底層換成 miusplayer 自己的來源邏輯。

## 使用的技術

- **語言**：Kotlin + Java
- **建置**：Gradle、Architectury Loom、Shadow（依賴打包與改名）
- **繪圖**：OpenGL / GLSL shader（玻璃、形狀、字體、圖片）
- **音訊**：Lavaplayer 解碼、Java Sound / OpenAL 輸出
- **解析**：NewPipe Extractor
- **CI**：GitHub Actions（push 自動編譯，`v*` tag 自動發 Release）

## 使用的服務

| 服務 | 用途 |
|---|---|
| YouTube | 搜尋、串流播放、封面 |
| Spotify Web API | 登入（PKCE）、播放清單/紅心/專輯同步、搜尋 |
| SoundCloud | 搜尋、串流播放 |
| LRCLIB | 同步歌詞 |

## Spotify 設定

1. 到 https://developer.spotify.com/dashboard 建立一個 App
2. Redirect URI 填 `http://127.0.0.1:43821/callback`
3. 把 Client ID 填進模組設定（或登入視窗）
4. 遊戲內開啟登入，瀏覽器授權後，把跳轉回來的完整網址貼回來

> Development Mode 的 App 記得在 User Management 加入自己的帳號，
> 否則 API 會回 403。

## 建置

GitHub Actions 會編譯現代版（`v*` tag 另發 Release）。
本機建置需要 JDK 21：

```
gradle :1.20.1-forge:build --no-daemon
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
- **Architectury Loom、Shadow、Kotlin、Gradle** 等建置工具的維護者
- 以及所有上游函式庫與工具的開發者，沒有你們就沒有這個模組

另外鳴謝 **AI 技術**：本專案由作者與 AI 助手 **Muse**（Meta）
一起開發——寫程式、除錯、審查、文件，幾乎每個版本都有它的份。
謝謝它陪我們燒掉一整個晚上的 token。🐱

## 授權

**GPL-3.0-or-later**。詳見 `NOTICE.md`。
與 YouTube、Spotify、SoundCloud、Mojang、Microsoft 無任何隸屬關係。
