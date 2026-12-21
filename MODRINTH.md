# miusplayer — Music Player for Minecraft

Listen to music without leaving Minecraft. miusplayer is a **client-only** mod
for Minecraft 1.20.1 (Forge) that streams audio from YouTube, SoundCloud and
other services supported by NewPipe Extractor — no downloads, everything is
streamed in-game.

## Features

- Press **M** to open the frosted-glass player: cover art, synced lyrics,
  seek bar, volume, queue
- Paste a link (YouTube / SoundCloud / Spotify track or playlist) or search
  by keyword and pick from results
- Playlist queue with auto-next, playlist manager, play history (stored locally)
- Pill-style mini player overlay with cover, progress and lyrics
- **Spotify account sync** (Spotube-style): log in with your own Spotify
  developer app, sync your playlists, tracks are matched and played from
  YouTube with Spotify album covers
- Alternative-source switcher: if a song matched the wrong video, swap it
  everywhere with one click
- Themes, glass opacity, adaptive UI that fits any window size
- Commands: `/music play|add|playlist|next|queue|clear|pause|stop|seek|volume|open|spotify`

## Notes

- Client-only: servers do not need the mod installed.
- Audio is streamed, never downloaded to disk.
- Spotify sync requires your own Spotify developer Client ID
  (see README for the 6-step setup). Tokens stay in your local config.
- Requires KotlinForForge (declared as a dependency).

## License

GPL-3.0-or-later. This mod bundles NewPipe Extractor (GPL-3.0-or-later)
and Lavaplayer (Apache-2.0). Source code is available on GitHub.
