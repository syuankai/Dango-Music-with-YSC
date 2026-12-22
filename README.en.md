# dangomusic-with-YSC (miusplayer)

[繁體中文](README.md)

A Minecraft music player mod — press **M** to open. Search and play
**Y**ouTube / **S**potify / **S**oundCloud (YSC) music in-game, with
cover art, a waveform seek bar, and synced lyrics. The modern UI is
adapted from DangoMusic; the source logic is miusplayer's own — there
are no NetEase / QQ Music / Kugou sources.

![icon](src/main/resources/assets/dangomusic/icon.png)

## Supported versions (14 targets)

| Minecraft | Loaders |
|---|---|
| 1.20.1 | Forge, Fabric |
| 1.21.1 | NeoForge, Fabric |
| 1.21.10 | NeoForge, Fabric |
| 1.21.11 | NeoForge, Fabric |
| 26.1.2 | NeoForge, Fabric |
| 26.2 | NeoForge, Fabric |
| 26.3 | NeoForge, Fabric |

Just download the jar matching your version and loader; features are
the same. (1.8.9 is not supported: the source logic needs Java 17+.)

## Two editions

| Edition | Location | UI |
|---|---|---|
| Modern | repository root (26.x under `modern26/`) | DangoMusic UI framework (GPL-3.0), modern player layout |
| Minecraft-style | `minecraft-style/` | Native Minecraft screens, frosted-glass panels |

Both share the same source logic: **YouTube + SoundCloud**
(NewPipe Extractor) and **Spotify** (public-link parsing + account sync).

## Features

- In-game YouTube / SoundCloud search and playback (streaming,
  nothing downloaded), no login needed
- **Spotify public links, no login**: paste a public playlist / album /
  track link into any search box; tracks are parsed and matched to
  YouTube for playback (YouTube playlist links work too)
- **Saved playlists**: paste a Spotify / YouTube playlist link in the
  Playlists page's Saved tab to store it locally
  (`config/dangomusic/saved-playlists.json`); it survives restarts and
  re-reads the latest tracks when opened
- Spotify account sync with your own Client ID (PKCE): playlists,
  liked songs, and albums, matched to YouTube, Spotube-style
  (the official API has a Premium limitation — see below)
- Synced lyrics (LRCLIB), cover art, play queue, recommendation shelves
- **Floating lyrics HUD and Dynamic Island**: see lyrics and playback
  state without opening the UI
- Modern UI: top tabs, playlist rail, bottom player bar, waveform
  seek bar, jelly selection pill, design-canvas scaling,
  Traditional Chinese interface
- Pause stops the sound line only — instant resume, no distortion;
  a watchdog auto-skips if playback stalls

## Spotify

### No login: public-link parsing (recommended)

Paste an `open.spotify.com/playlist/...` link (albums and tracks work
too) into the search box. The mod reads the public embed page, parses
the track list, and matches each track to YouTube. No account or
Client ID required.

Limitations: public playlists only; the embed may only expose roughly
the first 100 tracks; playlists parsed from the search box live for the
current game session only — save the link in the Playlists page's Saved
tab to keep it across restarts.

### Account sync: official Web API (Premium limitation)

Account sync uses Spotify's official Web API with your own Client ID
and PKCE; tokens stay in your local config. Note Spotify's current
rules:

> For Development Mode apps, **the app owner's account needs Spotify
> Premium**. Free accounts may log in successfully yet still get 403
> from the API, even after adding themselves under User Management.
> Without Premium, use public-link parsing above.

Setup (with Premium):

1. Create an app at https://developer.spotify.com/dashboard
2. Add redirect URI `http://127.0.0.1:43821/callback`
3. Add your own account under the app's User Management
4. Put your Client ID in the mod config (or the login dialog)
5. Log in in-game, authorize in the browser, and paste the full
   redirect URL back

This project does not use Spotify's internal/private APIs and does not
intercept the `sp_dc` cookie.

## How it works

- **Streaming**: audio is streamed live, never saved to disk; only
  config, token text, and extracted native libraries touch the disk,
  and covers are decoded in memory.
- **YouTube / SoundCloud**: NewPipe Extractor searches and resolves
  direct stream URLs, which Lavaplayer then decodes
  (Opus/WebM, AAC/M4A, and more).
- **Spotify**: metadata and playlist sync only — no Spotify audio is
  played directly. Each track is matched to YouTube by title and
  artist (Spotube-style).
- **Lyrics**: synced lyrics come from LRCLIB. YouTube titles are
  cleaned first (brackets, "official MV", subtitle suffixes, feat.,
  etc.), then candidates are scored by title/artist similarity and
  duration, so live/remix versions don't drift the whole song and
  wrong songs aren't shown.
- **UI**: the modern edition is adapted directly from DangoMusic's
  Kotlin UI framework (OpenGL shaders for liquid glass, waveforms,
  and lyric effects), with miusplayer's own source logic underneath;
  original features such as floating lyrics and the Dynamic Island
  are kept.

## Tech stack

- **Languages**: Kotlin + Java
- **Build**: Gradle, Architectury Loom (1.20.1–1.21.11),
  Fabric Loom / ModDevGradle (26.x), Shadow (dependency shading)
- **Rendering**: OpenGL / GLSL shaders (glass, shapes, fonts, images)
- **Audio**: Lavaplayer decoding, Java Sound / OpenAL output
- **Extraction**: NewPipe Extractor
- **CI**: GitHub Actions (builds all 14 targets on push,
  publishes a Release on `v*` tags)

## Services used

| Service | Purpose |
|---|---|
| YouTube | Search, streaming playback, cover art |
| SoundCloud | Search, streaming playback |
| Spotify (public embed) | Public playlist/album/track link parsing, no login |
| Spotify Web API | Login (PKCE), playlist/liked/album sync, search (Premium required) |
| LRCLIB | Synced lyrics |

## Building

GitHub Actions builds every target (and publishes a Release on `v*`
tags). Locally: JDK 21 for 1.20.1–1.21.11, JDK 25 for 26.x:

```
gradle :1.20.1-forge:build --no-daemon
gradle :26.3-neoforge:build --no-daemon -p modern26
```

The Minecraft-style edition lives in `minecraft-style/` and builds
with JDK 17.

## Credits & thanks

This project stands on many shoulders. Thank you to every developer
whose work we use:

- **DangoMusic** by Sorihiko (https://github.com/Sorihiko/DangoMusic)
  — the modern edition's UI framework is adapted directly from it,
  GPL-3.0
- **NewPipe Extractor** by TeamNewPipe (GPL-3.0)
  — YouTube / SoundCloud extraction
- **Lavaplayer** (Apache-2.0) — audio decoding
- **LRCLIB** — free synced-lyrics service
- **Inter font** (SIL OFL 1.1)
- The maintainers of **Architectury Loom, Fabric Loom, ModDevGradle,
  Shadow, Kotlin, Gradle**, and every other upstream library and
  tool — this mod would not exist without you

And thanks to **AI technology**: this project was built by the author
together with **Muse**, an AI assistant by Meta — coding, debugging,
auditing, and documentation, in nearly every version. Thanks for
burning a whole evening of tokens with us. 🐱

## License

**GPL-3.0-or-later**. See `NOTICE.md`.
Not affiliated with YouTube, Spotify, SoundCloud, Mojang, or Microsoft.
