# miusplayer

[繁體中文](README.md)

A Minecraft music player mod. Supported: 1.20.1 (Forge/Fabric), 1.21.1 / 1.21.10 / 1.21.11 (NeoForge/Fabric), 26.1.2 / 26.2 / 26.3 (NeoForge/Fabric). Search and play
YouTube / SoundCloud in-game, sync your Spotify playlists
(matched to YouTube for playback), with synced lyrics and cover art.

![icon](icon.webp)

## Two editions

| Edition | Location | UI |
|---|---|---|
| Modern | repository root | DangoMusic UI framework (GPL-3.0), modern player layout |
| Minecraft-style | `minecraft-style/` | Native Minecraft screens, frosted-glass panels |

Both share the same source logic: **YouTube + SoundCloud**
(NewPipe Extractor) and **Spotify** playlist sync. There are no
NetEase / QQ Music / Kugou sources.

## Features

- In-game search and playback (streaming, nothing downloaded)
- Spotify account sync with your own Client ID (PKCE);
  playlists matched to YouTube, Spotube-style
- Synced lyrics, cover art, queue, play history
- Modern UI: top tabs, playlist rail, bottom player bar,
  jelly selection pill, design-canvas scaling
- Pause stops the sound line only — instant resume, no distortion

## How it works

- **Streaming**: audio is streamed live, never saved to disk; only
  config, history, token text, and extracted native libraries touch
  the disk, and covers are decoded in memory.
- **YouTube / SoundCloud**: NewPipe Extractor searches and resolves
  direct stream URLs, which Lavaplayer then decodes
  (Opus/WebM, AAC/M4A, and more).
- **Spotify**: metadata and playlist sync only — no Spotify audio is
  played directly. Each track is matched to YouTube by title and
  artist (Spotube-style). Login uses the PKCE flow with your own
  Client ID; tokens stay in your local config.
- **Lyrics**: synced lyrics come from LRCLIB, matched precisely by
  track duration so live/remix versions don't drift the whole song.
- **UI**: the modern edition is adapted directly from DangoMusic's
  Kotlin UI framework (OpenGL shaders for liquid glass, waveforms,
  and lyric effects), with miusplayer's own source logic underneath.

## Tech stack

- **Languages**: Kotlin + Java
- **Build**: Gradle, Architectury Loom, Shadow (dependency shading)
- **Rendering**: OpenGL / GLSL shaders (glass, shapes, fonts, images)
- **Audio**: Lavaplayer decoding, Java Sound / OpenAL output
- **Extraction**: NewPipe Extractor
- **CI**: GitHub Actions (build on push, Release on `v*` tags)

## Services used

| Service | Purpose |
|---|---|
| YouTube | Search, streaming playback, cover art |
| Spotify Web API | Login (PKCE), playlist/liked/album sync, search |
| SoundCloud | Search, streaming playback |
| LRCLIB | Synced lyrics |

## Spotify setup

1. Create an app at https://developer.spotify.com/dashboard
2. Add redirect URI `http://127.0.0.1:43821/callback`
3. Put your Client ID in the mod config (or the login dialog)
4. Log in in-game, authorize in the browser, and paste the full
   redirect URL back

> If your app is in Development Mode, add your own account under
> User Management, or the API will return 403.

## Building

GitHub Actions builds the modern edition (and publishes a Release on
`v*` tags). Locally, with JDK 21:

```
gradle :1.20.1-forge:build --no-daemon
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
- The maintainers of **Architectury Loom, Shadow, Kotlin, Gradle**,
  and every other upstream library and tool — this mod would not
  exist without you

And thanks to **AI technology**: this project was built by the author
together with **Muse**, an AI assistant by Meta — coding, debugging,
auditing, and documentation, in nearly every version. Thanks for
burning a whole evening of tokens with us. 🐱

## License

**GPL-3.0-or-later**. See `NOTICE.md`.
Not affiliated with YouTube, Spotify, SoundCloud, Mojang, or Microsoft.
