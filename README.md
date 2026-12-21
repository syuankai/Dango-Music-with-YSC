# miusplayer

A Minecraft **1.20.1 Forge** music player mod. Search and play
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

## Spotify setup

1. Create an app at https://developer.spotify.com/dashboard
2. Add redirect URI `http://127.0.0.1:43821/callback`
3. Put your Client ID in the mod config
4. In-game: `/music spotify login`, authorize in the browser,
   paste the redirect URL back with `/music spotify code <url>`

## Building

GitHub Actions builds both editions. Locally:

```
./gradlew build
```

Requires JDK 17. First build needs network; afterwards
`--offline` works.

## Credits & license

- UI framework adapted from **DangoMusic** by Sorihiko
  (https://github.com/Sorihiko/DangoMusic), GPL-3.0
- **NewPipe Extractor** (GPL-3.0), **Lavaplayer** (Apache-2.0)
- Source logic is miusplayer's own

Licensed under **GPL-3.0-or-later**. See `NOTICE.md`.
Not affiliated with YouTube, Spotify, SoundCloud, Mojang, or Microsoft.
