# TunePlayer — Project Analysis

Snapshot: commit `ee7ee06` (`versionName` 1.0.14), plus the working-tree changes
listed in `CHANGELOG.md`. Every statement below was read from the source in that
tree, not from commit messages.

## 1. What the app is

TunePlayer is a single-module Android music player that puts two libraries in
one queue:

- **Local files** indexed by `MediaStore` (`data/local/LocalMusicRepository.kt`).
- **YouTube Music**, streamed through InnerTube
  (`data/youtube/YouTubeMusicRepository.kt`) with the `innertubex` extraction
  library.

Both kinds of track collapse into one `Track` model and one Media3 `MediaItem`,
so the queue, notification, widget, and statistics treat them identically. An
optional download manager copies a YouTube track into app-private storage, and
from then on that track behaves like a local file.

Offline-first means: local files and downloads always work with no network;
every YouTube call is allowed to fail, and the failure paths are what separate a
working player from one that stalls.

## 2. Build and toolchain

| Item | Value |
| --- | --- |
| Gradle | 9.7.1 (wrapper) |
| AGP | 9.4.1 |
| Kotlin | 2.4.20, KSP 2.3.12 |
| compileSdk / targetSdk | 37 (minor 2) |
| minSdk | 26 |
| Java | 21 (toolchain and compile options) |
| Compose | 1.12.1, Material3 1.5.0-alpha28 |
| media3 | 1.10.1 |
| Room | 2.8.5, schema export enabled |
| `versionCode` | `git rev-list --count HEAD` |

`versionCode` from the commit count is why the CI clone depth matters:
`actions/checkout` defaults to `fetch-depth: 1`, which reports `1` for every
build. Fixed on all three checkouts (finding **B1** in `TECHNICAL_AUDIT.md`).

## 3. Source layout

One Gradle module, `:app`. Kotlin sources under `app/src/main/java`, JVM tests
under `app/src/test`, instrumented tests under `app/src/androidTest` (added in
phase 2; `testInstrumentationRunner` is `AndroidJUnitRunner` and the Room
schemas are packaged into the androidTest assets). Package root is
`com.tuneplayer.app`.

    com.tuneplayer.app
      MainActivity              Compose host, deep-link intent parsing
      TunePlayerApp             Application; manual lazy singletons, no DI framework
      playback/
        PlaybackService          MediaSessionService; owns ExoPlayer + crossfade peer
        PlaybackErrorHandler     Re-resolve on 403, skip after N attempts
        StreamHeaderDataSource   Per-URL headers captured at resolve time
        QueueBuilder             Pure radio-mix builder (dedupe, per-artist caps)
        smart/                   TransitionPlanner, TempoEstimator (pure, tested)
      data/
        youtube/                 Search, browse, resolve, retry
        local/                   One MediaStore query
        downloads/               HTTP to app-private storage
        lyrics/                  Four sources, parser, on-device cache
        db/                      Room: 6 tables, v4, exported schema, legacy importer
        prefs/                   SharedPreferences stores, CredentialVault
        discord/                 Gateway RPC client and presence policy
        backup/                  Whole-prefs JSON export/import
      ui/
        TunePlayerScreen         Hand-rolled route back stack; all screens wired here
        Screens                  Sealed route catalogue
        PlaybackProgress         Position/duration outside the state object
      TunePlayerViewModel      78-field TunePlayerUiState, one instance
        viewmodel/               Extension-function mixins, one per concern
        screens/                 Library, YouTube, Queue, Liked, History, Playlists,
                                 Stats, Downloads, Settings, Detail
        components/              TrackList, MiniPlayer, NowPlayingSheet, EmptyState
        theme/                   M3 colour schemes, palette from artwork
        haptics/                 Custom haptic patterns
      widget/                    Home-screen now-playing widget, prefs-mirrored
      log/                       In-process ring buffer and in-app log viewer

## 4. Request and playback flow

### 4.1 Tapping a local song

1. `TrackList` calls `viewModel.play(track)`.
2. `ui/viewmodel/PlaybackController.kt` decides the queue: an existing queue is
   kept and the tapped track inserted after the current item; an empty queue is
   seeded from the visible library.
3. `pushQueueToPlayer` builds a `MediaItem` for the contiguous run of entries
   around the tapped one that already has a URI. Local tracks always do.
4. A `MediaController` sends `setMediaItems` to `PlaybackService`, which owns the
   real `ExoPlayer`.
5. The session reports back; `PlaybackController` mirrors playing/buffering state
   into `uiState`, and position/duration into `PlaybackProgress`, on a 250 ms
   poll.

### 4.2 Tapping a YouTube song

Same steps, except that a YouTube track has no URI until it is resolved, so the
player receives the current item and one resolved entry ahead:

1. `YouTubeMusicRepository.resolveStream(videoId)` tries the InnerTube clients
   in order, probes the returned URL, and returns a stream carrying the audio
   URL *and the request headers it was minted with*.
2. The URI is cached in an access-ordered `LinkedHashMap` (`resolvedUris`,
   capped, process-lifetime); the headers travel on the `MediaItem`, so
   `StreamHeaderDataSource` can replay them per request.
3. A later 403 means the URL expired. `PlaybackErrorHandler` re-resolves once
   and seeks back. Two failures on the same item skip it.
4. `prefetchNextQueueEntry` resolves the next queue entry on each transition and
   appends it, so the player always has one item buffered. If the player reports
   `ENDED` while tracks remain, `advanceAfterTrackEnded` continues from the
   queue.

### 4.3 Crossfade and automix

`PlaybackService` runs two `ExoPlayer` instances. A coroutine watches the
outgoing position, prepares the peer 2 s before the blend, and hands over on a
frame-stepped volume ramp. `TransitionPlanner` (pure, unit-tested) picks the
style from tempo and album metadata: `GAPLESS` for album siblings,
`DJ_BLEND`/`DJ_FILTER` for beat-aligned mixes, `EQUAL_POWER` when tempo is
unknown.

## 5. Persistence

| Data | Store | Notes |
| --- | --- | --- |
| Settings | SharedPreferences `tuneplayer_settings` | Scalars; legacy plaintext copy of the cookie, read once |
| Credentials | SharedPreferences `tuneplayer_credentials` behind `CredentialVault` | AES-GCM, Keystore-held key, excluded from backup |
| Favourites | Room `song.liked` | Read through `likedSongIds()`; the old prefs set is imported once and cleared |
| Recent plays | SharedPreferences `tuneplayer_favorites` (history) | Ids only; resolved to tracks from memory, then Room |
| Playlists | Room `playlist` + `playlist_song_map` | Legacy JSON imported once |
| Play counts and time | Room `play_count`, `song.playTime`, `event` | `playTime` is measured, not estimated |
| Queue | SharedPreferences `tuneplayer_queue` | Ids joined by `0x1F`, plus index and position |
| Lyrics | SharedPreferences `tuneplayer_lyrics_cache` | Track-id keyed text |
| Downloads | SharedPreferences `tuneplayer_downloads` + files | `getExternalFilesDir(DIRECTORY_MUSIC)` |

Room exports schemas to `app/schemas/…`. v1 to v2 added an index on
`event.timestamp` and pruned the log; v2 to v3 indexed the
`playlist_song_map.songId` foreign key; v3 to v4 dropped the unused `format` and
`lyrics` tables. The export is generated by KSP, so it is
uploaded from CI as `room-schemas` and committed with any version bump —
`MigrationTestHelper` reads it from the test APK.

## 6. Test inventory

JVM: 160 tests across 26 suites, pure logic — JSON parsers, the transition
planner, queue-restore rules and order merging, lyrics parsing and focus, EQ
presets, artwork palette maths, Discord presence policy, the legacy migrator,
and the two new state holders.

Instrumentation (`app/src/androidTest`, run on an API 34 emulator in CI; 19 tests
across 5 classes): `MigrationTest` verifies v1→v2 keeps user columns and creates
the event index; `SongMetadataPreservationTest` verifies the insert/refresh split
does not reset `playTime` or `liked`; `CredentialVaultTest` covers the Keystore
round-trip, the marked plaintext fallback, the legacy unmarked read, and the
sign-out path; `FavoritesInRoomTest` covers the liked read path, the toggle, and
the placeholder import; `PlaybackServiceSmokeTest` plays a generated file through
the real service and checks play/pause and queue advance.

Still absent: a Compose UI test, a back-stack test, the crossfade handoff, and
audio focus interaction with another app.

## 7. What the project does well

- **The playback core is considered.** Per-URL request headers,
  position-preserving re-resolve on 403, an explicit attempt cap, and a
  tempo-aware transition planner are all things players usually get wrong.
- **Pure logic is extracted and tested.** `QueueBuilder`, `TransitionPlanner`,
  and the parsers have no Android dependency, which is why they have tests.
- **Failure is treated as normal.** Lyrics have four sources plus a cache;
  downloads verify integrity; the YouTube repository retries.
- **Room schema is exported and versioned**, with a one-shot legacy importer so
  old installs keep working.

## 8. What it costs

- One `ViewModel` with a 78-field state object and an 8-file extension-mixin
  split. Every screen reads the whole state; the 4 Hz position tick no longer
  writes into it (that lives in `PlaybackProgress`), but a settings change still
  re-checks every reader.
- No dependency injection. Singletons hang off `TunePlayerApp` as `by lazy`
  properties; consumers cast the `Application` to reach them.
- Navigation is a `List<String>` in `rememberSaveable`, not Navigation-Compose,
  so route arguments are string-encoded and results pass through shared state.
- Two persistence idioms (Room and SharedPreferences), now with a stated rule:
  Room for structured data, prefs for scalars, `CredentialVault` for secrets.
  Likes and search history moved to Room, leaving one prefs list — recent-play
  ids — which is read on the track-change path and has no query needs.

These are structural, not defects. `IMPROVEMENT_ROADMAP.md` sequences what is
worth changing and what is worth leaving alone.
