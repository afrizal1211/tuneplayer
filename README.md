# TunePlayer

An open-source Android music player that combines your local library with
YouTube Music streaming in one queue. Local files, downloads, and streams
share playlists, history, and playback state — one app, one queue, fully
on-device and ad-free.

## Features

- **Local library** — MediaStore scan with folder/album/artist grouping,
  text search, sorting, and automatic refresh when files change on disk.
- **YouTube Music** — home shelves, charts, search with load-more, artist and
  album pages, and optional sign-in for your library. Stream URLs are
  resolved per track with the headers they were minted with, and re-resolved
  automatically when a signed URL expires mid-queue.
- **Playback** — single Media3 session with a second ExoPlayer for true
  crossfades, smart transitions, gapless/silence skipping, shuffle/repeat,
  playback speed, and a 250 ms position poll that survives process death:
  the last queue, index, and position restore on reopen, and the system can
  resume playback after the process dies.
- **Offline downloads** — YouTube tracks download into app-private storage
  (no storage permission needed), with capped parallelism, retries on
  transient failures, and progress in the track list.
- **Audio effects** — 5-band EQ with presets, bass boost, and virtualizer,
  applied by the playback service so they keep working with the screen off.
- **Lyrics** — synced, word-aware lyrics with offset adjustment from
  multiple sources, cached locally.
- **Library data** — Room-backed playlists, likes, history, and listening
  stats (plays, play time, monthly counts). Explicit replays resume where
  a track left off.
- **Extras** — sleep timer with volume fade-out, lock-screen/home-screen
  widgets, optional Discord Rich Presence, dynamic/pure-black theming with
  accent override, and export/import backup. Credentials (YouTube cookie,
  Discord token) live in an AES-GCM vault and are excluded from Android
  cloud backup.

## Build

Requirements: JDK 21 and Android SDK platform 37 (build-tools 37.0.0).

```bash
git clone https://github.com/afrizal1211/tuneplayer
cd tuneplayer
./gradlew :app:assembleDebug
```

`versionCode` derives from the git commit count, so clone the full
repository (not a shallow clone) or every build reports version 1.

Run the checks:

```bash
./gradlew :app:testDebugUnitTest :app:lintDebug
```

Release builds read signing config from `keystore.properties` (see
`keystore.properties.example`).

## Architecture

Single-module Compose app: one activity, extension-function controllers on
one ViewModel, a `PlaybackService` owning the players, Room for library
data, and small preference stores for settings/queue state.

Start with [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md). The improvement
roadmap, technical audit, and release notes live in
[docs/](docs/) and [CHANGELOG.md](CHANGELOG.md).

## Privacy

- No analytics or ads. Network traffic is limited to the music/lyric
  services you use.
- Downloads stay in app-private external storage and are removed with the app.
- Sign-in credentials never leave the device via backup (see the
  data-extraction rules in `app/src/main/res/xml/`).

## License

[GPL-3.0](LICENSE) — see [LICENSE](LICENSE) for the full text.

TunePlayer is licensed under the GNU General Public License v3.0, the same
license as its InnerTube dependency
[innertubex](https://github.com/MetrolistGroup/innertubex), so the two can be
distributed together without a licensing conflict. In short: you may use,
study, modify, and distribute this app and your modified versions freely,
provided you share the source under the same license and keep copyright
notices intact.
