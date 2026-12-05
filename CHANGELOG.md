# Changelog

All notable changes to this project. Format follows Keep a Changelog; versioning
is `versionName` in `app/build.gradle.kts`.

## [Unreleased] — audit pass on 1.0.14

Baseline commit `ee7ee06`: 146 tests across 23 suites, green. After this change
set, GitHub Actions runs `:app:assembleDebug`, `:app:testDebugUnitTest` (151
tests, 24 suites, 0 failures, 0 skipped), and `:app:assembleRelease`, which is
the only path through R8.

### Security

- **Android Auto Backup no longer carries the app's credentials.**
  `tuneplayer_settings.xml` holds the YouTube session cookie and the Discord
  token, and `allowBackup="true"` had no backup rules, so the platform uploaded
  that file to cloud backup. Added `res/xml/backup_rules.xml`
  (`data-extraction-rules`, API 31+) and `res/xml/backup_rules_legacy.xml`
  (`full-backup-content`, API 30 and below), both excluding the settings file
  from cloud backup and device transfer. Referenced from `AndroidManifest.xml`.
  The values are still plaintext at rest; encrypting them is future work
  (`docs/IMPROVEMENT_ROADMAP.md`, R-6).

### Fixed

- **CI releases all shipped `versionCode = 1`.** `versionCode` comes from
  `git rev-list --count HEAD`, and `actions/checkout` defaults to a depth-1
  clone, which reports `1`. Android refuses to install a package whose version
  code is not higher than the installed one, so every release failed to upgrade
  over the previous build. All three checkout steps now use `fetch-depth: 0`.
- **The Stats screen blocked the main thread.** Three DAO reads ran through
  `runBlocking` from inside composition (`TunePlayerScreen.kt`), on every entry
  to Stats and every recomposition while it was visible. They are now one
  suspend pass launched from the existing `LaunchedEffect(currentRoute)` guard,
  landing in `TunePlayerUiState.stats`.
- **Stats "listening time" was fabricated.** It was `totalPlays * 4 minutes`.
  It now sums the measured `song.playTime` column, which the playback poll
  accumulates only while playback is running. The old estimate remains as a
  fallback for data recorded before the column was populated.
- **Stats and playlists lost tracks after a restart.** Both resolved ids against
  the in-memory library, download, and search lists, so a YouTube track from a
  past session resolved to nothing. `DatabaseDao.songsByIds()` now loads the
  missing rows, and `TunePlayerUiState.songsById` caches the song table.
- **Local playback failures were silent and could stall the queue.** The error
  handler returned early for any item without the `yt:` prefix — correct for the
  re-resolve path, but nothing else happened, so a corrupt file or revoked
  permission left the player idle with no message. It now publishes a message
  naming the track and the player error code through
  `TunePlayerApp.playbackErrorMessage`, advances to the next item, and keeps the
  failed item queued so it can play once the cause is fixed.
- **Queue order and shuffle did not survive a restart.** Shuffle lives in
  ExoPlayer, which reorders its timeline while the saved queue kept insertion
  order. `PlaybackService` now mirrors the player's actual item order and
  current index into `QueueStore` on shuffle change, repeat change, playlist
  change, and media-item transition.
- **Queue reorder was cosmetic.** `moveInQueue` updated only the saved
  preferences, so the next track played from the old order; with the fix above,
  the service would also have overwritten the reorder. It now calls
  `moveMediaItem` on the player, which keeps the current item playing.
- **The audio permission dialog appeared over the launch splash.** It was
  requested from `LaunchedEffect(Unit)` on cold start, before the user had seen
  a screen. It is now requested only from the library's empty state, where the
  reason is visible. A denial is no longer a dead end on first launch.
- **`POST_NOTIFICATIONS` was declared and never requested.** On Android 13+ that
  suppresses the media notification, which is what carries the lock-screen and
  notification-shade transport controls. It is now requested once, on the first
  actual playback, and a denial is respected.
- **Japanese locale fell back to English on 19 newer strings.** Added
  translations for the Discord application-ID settings, crossfade and automix
  settings, stream error messages, and the KuGou lyrics source. `values-ja` now
  covers all 239 strings.

### Removed

- Seven unused dependencies: `haze`, `haze-materials`,
  `navigation-compose`, `guava`, and `media3-exoplayer-hls` had no import sites
  in `app/src/main/java`; `palette` and `ktor-websockets` are used and stayed.
- `Track.resolvedUri`, a field nothing constructed and nothing read. The real
  stream cache is `TunePlayerViewModel.resolvedUris`.
- `YouTubeMusicRepository.RESOLVED_HEADERS`, an unbounded map written on every
  resolve and never read. Headers still reach the player on the `MediaItem`.
- `AudioEffects.setBandLevel`, which had no caller; whole-preset application is
  the only path the app uses.
- `Screens.mainItems` and `Screens.overflowItems`, left over from a bottom-bar
  layout the screen no longer uses. `Screens.all` is now `private`.

### Added

- `docs/PROJECT_ANALYSIS.md` — what the app is, how it builds, where the code
  lives, and how a play request travels from tap to audio.
- `docs/ARCHITECTURE.md` — layers, composition root, state ownership, the
  two-player crossfade design, the data layer, threading, and a table of where a
  new change belongs.
- `docs/TECHNICAL_AUDIT.md` — severity-classified findings with file and line
  evidence, what was fixed, and what was deliberately left open.
- `docs/IMPROVEMENT_ROADMAP.md` — prioritised work with triggers, plus an
  explicit "won't do" list with reasons.
- `CHANGELOG.md` — this file.

### Behaviour changes worth knowing

- The app no longer asks for storage access on launch. A user who opens it for
  YouTube Music sees the home screen, not a permission dialog.
- A local file that cannot be decoded now shows a message and is skipped instead
  of silently stopping playback.
- The queue is saved in the order it is actually playing, including shuffle, so
  a shuffled session restores shuffled and points at the track that was playing.
- Stats numbers change for existing installs: listening time switches from an
  estimate to measured time once playback time has been recorded, and the "most
  played" list can now show tracks that were previously dropped.

### CI

- The workflow prints parsed JUnit totals after the test task. A green Gradle
  run used to say nothing about how many tests ran, so a suite that stopped
  being picked up looked identical to a passing build.
- The pre-release job (the only one running `assembleRelease`) now also runs on
  `workflow_dispatch`, so R8 and the keep rules can be checked without pushing
  a tag.

### Not verified

No device or emulator was available (`adb devices` was empty and no system image
is installed). The notification-permission, permission-prompt, error-banner, and
crossfade changes are reasoned from the Media3 and Android contracts and compile
cleanly, but were not observed running. Confirm those five behaviours on a
device before tagging a release.

## [1.0.14] — previous

Version bump only. See commit `ee7ee06`.

## [1.0.13]

- R8 shrinking, stream error recovery, download integrity checks, play-time
  statistics.

## [1.0.12]

- Manual JSON parsing for responsive renderers; artist fallback on shelf rails.

## [1.0.11]

- Home tab replaces Browse as the default landing tab; duplicate string resource
  removed.

## [1.0.10]

- Browse categories, artist and album detail screens, category result caching,
  `versionCode` from commit count in CI.
