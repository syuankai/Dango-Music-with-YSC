# Notices

**dangomusic-with-YSC (miusplayer)** — a Minecraft music player mod
(YouTube / Spotify / SoundCloud), licensed under **GPL-3.0-or-later**.

## Upstream components

- UI framework adapted from **DangoMusic** by Sorihiko
  (https://github.com/Sorihiko/DangoMusic), GPL-3.0. The modern
  edition's interface (including floating lyrics and Dynamic Island)
  comes from this project; the music sources were replaced.
- **NewPipe Extractor** by TeamNewPipe (GPL-3.0) for
  YouTube/SoundCloud search and stream extraction.
- **Lavaplayer** (Apache-2.0) for Opus/AAC and other audio decoding.
- **Inter font** (SIL OFL 1.1); license text bundled under
  `META-INF/licenses/` and `assets/dangomusic/fonts/`.
- Build tooling: Gradle, Architectury Loom, Fabric Loom,
  ModDevGradle, Shadow, Kotlin — thanks to their maintainers.

## Services

- **LRCLIB** provides synced lyrics.
- **Spotify**: public playlist/album/track links are parsed from
  Spotify's public embed pages (no login); optional account sync uses
  the official Spotify Web API with the user's own Client ID (PKCE).
  Spotify's Development Mode rules currently require the app owner to
  have Spotify Premium, otherwise the API may return 403. This project
  does not use Spotify's internal/private APIs or the `sp_dc` cookie.
  Spotify audio is never played directly; tracks are matched to
  YouTube for playback.
- **YouTube / SoundCloud** streams are resolved via NewPipe Extractor
  and played back as streams; nothing is downloaded to disk.

## Credits

Source logic (YouTube/Spotify/SoundCloud, public-link parsing, Spotify
sync matching, lyrics matching) is miusplayer's own. This project was
developed by the author together with **Muse**, an AI assistant by
Meta. Thanks to every upstream developer whose work is used here.

Not affiliated with YouTube, Spotify, SoundCloud, Mojang, or Microsoft.
