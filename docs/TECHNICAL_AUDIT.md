# TunePlayer — Technical Audit

Baseline: commit `ee7ee06`, `versionName` 1.0.14.
Method: source reading plus a build. Every finding cites the file and
line in this tree. Verification evidence is in section 9.

Severity scale:

| Level | Meaning |
| --- | --- |
| **S1 Critical** | Data loss, credential exposure, or a release artifact that cannot be installed over the previous one |
| **S2 High** | User-visible breakage, main-thread work that janks, or a feature that silently does nothing |
| **S3 Medium** | Correctness edge case, leak, or wasted work that shows up under load |
| **S4 Low** | Dead code, unused dependency, naming, or a missing guard with no current caller |

## Summary

| ID | Severity | Area | Status |
| --- | --- | --- | --- |
| A1 | S1 | YouTube cookie and Discord token in plain SharedPreferences, exported by Auto Backup | **Fixed** |
| B1 | S1 | `versionCode` is 1 for every CI build | **Fixed** |
| C1 | S2 | Stats screen blocked the main thread with `runBlocking` | **Fixed** |
| C2 | S2 | Stats "listening time" was `totalPlays * 4 minutes` | **Fixed** |
| C3 | S2 | Stats could not resolve tracks after a restart | **Fixed** |
| D1 | S2 | Local playback errors were swallowed; queue could stall | **Fixed** |
| D2 | S2 | Playlist entries for YouTube tracks vanished after a restart | **Fixed** |
| E1 | S2 | Queue reorder and shuffle were not persisted | **Fixed** |
| F1 | S2 | Permission dialog fired on cold start | **Fixed** |
| F2 | S2 | `POST_NOTIFICATIONS` never requested on Android 13+ | **Fixed** |
| G1 | S3 | `moveInQueue` left the player order stale | **Fixed** |
| G2 | S3 | Restoring a queue drops queued YouTube tracks that were never downloaded | Open |
| H1 | S3 | Seven unused dependencies in the version catalog and build file | **Fixed** |
| H2 | S3 | `Track.resolvedUri` written by nothing, read by nothing | **Fixed** |
| I1 | S3 | `RESOLVED_HEADERS` map grew forever and was never read | **Fixed** |
| J1 | S4 | `AudioEffects.setBandLevel` had no caller | **Fixed** |
| K1 | S4 | `Screens.mainItems` / `overflowItems` unused | **Fixed** |
| L1 | S3 | `format` and `lyrics` Room tables never written | Open |
| L2 | S3 | Nine DAO methods with no caller | Open |
| L3 | S4 | Legacy prefs stores (`PlaylistStore`, `FavoriteStore`, `PlayStatsStore`) still read and written alongside Room | Open |
| M1 | S2 | No `POST_NOTIFICATIONS` handling meant no lock-screen controls (see F2) | **Fixed** |
| N1 | S3 | `ThemeController` is a process-global `mutableStateOf` outside Compose | Open |
| N2 | S3 | 80-field state in one `mutableStateOf` recomposes broadly | Open |
| N3 | S4 | Hand-rolled string navigation instead of a typed graph | Accepted |
| O1 | S3 | Missing `values-ja` translations for 21 strings | **Fixed** |
| P1 | S4 | No instrumentation tests; no Room migration test | Open |
| Q1 | S4 | No `README`, `LICENSE`, or `docs/` before this change | **Fixed** (docs) |

## A. Security and privacy

### A1 — Credentials in plain SharedPreferences, and Auto Backup exported them (S1, fixed)

`data/prefs/SettingsStore.kt:150` stores the YouTube session cookie with
`putString`, and `:202` does the same for the Discord user token. Both live in
`tuneplayer_settings.xml` under the app's private data directory.

Private is not the same as safe here:

- The `AndroidManifest.xml` application tag had `android:allowBackup="true"` and
  no `android:dataExtractionRules` / `android:fullBackupContent`. Android Auto
  Backup therefore uploaded that file to the user's Google Drive, carrying a
  live YouTube session and a Discord token off the device.
- The same file is readable by `adb backup` on debuggable builds and by any
  process that gets root or a backup of the data directory.

`BackupManager` already treats these keys as sensitive
(`data/backup/BackupManager.kt:25`) and strips them from its own JSON export. The
platform backup path bypassed that defence entirely.

Fix applied:

- `app/src/main/res/xml/backup_rules.xml` — `data-extraction-rules` excluding
  `tuneplayer_settings.xml` from both cloud backup and device transfer (API 31+).
- `app/src/main/res/xml/backup_rules_legacy.xml` — the `full-backup-content`
  equivalent for API 30 and below.
- Both referenced from `AndroidManifest.xml`.

Residual risk, not fixed because it needs a migration decision: the values are
still plaintext at rest. Encrypted storage (`EncryptedSharedPreferences` or the
Keystore) would need a migration that reads the old file once and rewrites it,
and `androidx.security-crypto` is deprecated with no replacement shipped. Two
options are listed in `IMPROVEMENT_ROADMAP.md` (R-6). The cookie is
short-lived and re-obtainable by logging in again, which lowers the value of a
stolen copy.

## B. Build and release

### B1 — Every CI release had `versionCode = 1` (S1, fixed)

`app/build.gradle.kts:16` derives the version code from the commit count:

```kotlin
providers.exec { commandLine("git", "rev-list", "--count", "HEAD") }
    .standardOutput.asText.get().trim().toInt()
```

`actions/checkout@v4` defaults to `fetch-depth: 1`. Verified locally:

```
$ git rev-list --count HEAD          # full clone
59
$ git clone --depth 1 … && git rev-list --count HEAD
1
```

So every APK built by CI carried `versionCode 1`, regardless of
`versionName 1.0.14`. Android refuses to install a package whose version code is
not higher than the installed one, which makes each release an
"app not installed" failure for anyone upgrading.

Fix applied: `fetch-depth: 0` on all three checkout steps in
`.github/workflows/android.yml`, with a comment at the `versionCode` definition
so the coupling is visible to the next person who edits the workflow.

## C. Statistics

### C1 — `runBlocking` on the main thread during composition (S2, fixed)

`ui/viewmodel/PlaylistController.kt` previously read:

```kotlin
internal fun TunePlayerViewModel.totalPlays(): Int = runCatching {
    kotlinx.coroutines.runBlocking { app.database.dao().totalPlays() }
}.getOrDefault(0)
```

`TunePlayerScreen.kt:518` called three such functions from inside the `when`
that renders the Stats destination. Composition runs on the main thread, so
every entry to Stats — and every recomposition of that branch while visible —
blocked it on three SQLite queries. On a large `play_count` table that is a
visible freeze, and on a slow device it is an ANR candidate.

Fix applied: one suspend pass, `loadListeningStats()`, launched from the existing
`LaunchedEffect(currentRoute)` guard at `TunePlayerScreen.kt:176`. The result
lands in `TunePlayerUiState.stats`. `StatsScreen` now receives a single
`ListeningStats` value.

Guard-tested: `assembleDebug` and `testDebugUnitTest` pass; `StatsScreen` has no
other caller (`grep` shows one call site).

### C2 — "Listening time" was a fabricated number (S2, fixed)

`StatsScreen.kt` computed:

```kotlin
// ~4 min average per play
val minutes = (totalPlays * 4L / 60).toInt()
```

A 3-minute punk track and a 20-minute ambient piece both counted as four
minutes. The string next to it reads "Listening time", so the app displayed an
estimate as a measurement.

The database already had the truth: `song.playTime` is the column
`DatabaseDao.addPlayTime` accumulates
(`ui/viewmodel/PlaybackController.kt:64` calls it on a flush interval, and it
only accumulates while `player.isPlaying` is true).

Fix applied: `DatabaseDao.totalListenedMs()` sums `song.playTime`, and
`StatsScreen` prefers it, falling back to the old estimate only when the sum is
zero (installs that predate the column).

### C3 — Stats could not resolve a track after restart (S2, fixed)

`topTracks()` mapped ids through `localTracks + downloadedTracks +
searchResults` — the in-memory lists. A YouTube track that was played last week
is in none of them at cold start, so `topSongIds()` returned ids and the map
dropped them all. "Most played" was empty for exactly the users who had history.

Fix applied: `DatabaseDao.songsByIds()` loads the missing rows in one query, and
`songsById` is a new state field populated by `refreshPlaylists()`.

## D. Playback and error handling

### D1 — Local playback failures were silent, and could stall the queue (S2, fixed)

`playback/PlaybackErrorHandler.kt` opened with:

```kotlin
val videoId = mediaId.removePrefix(YT_ID_PREFIX)
if (videoId == mediaId) return
```

The early return is correct for the re-resolve path: a `content://` item cannot
be fixed by asking YouTube again. The problem is that nothing else happened.
A corrupt local file, a revoked permission, or an unsupported codec left the
player in `STATE_IDLE` on that item, `isPlaying` false, with no error surfaced
and no attempt to advance. From the user's side the player stopped, with no
message and no way forward except skipping by hand.

Fix applied:

- `PlaybackErrorHandler.reportLocalFailure()` publishes a message naming the
  track and the player's error code through `TunePlayerApp.playbackErrorMessage`,
  a `MutableStateFlow` the ViewModel collects into `uiState.error`. The service
  has no ViewModel, so this is the channel between them.
- The queue advances when there is a next item.
- The item stays in the queue: granting storage permission can make it playable
  again.
- New strings `error_local_playback` and `error_unknown_track`.

### D2 — Playlist entries for YouTube tracks disappeared after restart (S2, fixed)

`tracksForPlaylist()` resolved ids against in-memory lists only. Room stored the
ids correctly (`addToPlaylist` calls `upsertSong` first, so the row exists), but
the read path never asked Room. A playlist built in one session came back
partially empty in the next.

This is the same defect class as C3 and now shares the same fix: `songsById`
cached in state, plus `songsByIds()` for the play path so a stale cache cannot
drop a track.

### E1 — Queue order and shuffle state were not persisted correctly (S2, fixed)

`QueueStore` saved ids, index, and position, but nothing wrote the order the
player was actually using. Shuffle is an `ExoPlayer` mode: the player reorders
its timeline, while `uiState.playbackQueue` keeps insertion order. On restart the
saved ids were the pre-shuffle order, so a shuffled session came back unshuffled
and the "current" index pointed at the wrong track.

Fix applied: `PlaybackService.syncQueueOrderFromPlayer()` writes the player's
real item order and current index into `QueueStore` on shuffle change, repeat
change, playlist change, and media-item transition.

### G1 — `moveInQueue` left the player order stale (S3, fixed)

The original comment stated the limitation plainly: only prefs were updated,
the player's own order was "left for the next full queue load". The visible
effect is that the queue screen shows the new order while the next track to
play is the old one.

With E1 in place this becomes worse, not better: the service now mirrors the
player's order back into prefs, so a reorder would be overwritten on the next
transition. Fixed by moving the item in the player too:

```kotlin
controller?.moveMediaItem(fromPlayerIndex, toPlayerIndex)
```

`moveMediaItem` keeps the current item playing, unlike `setMediaItems`, which
restarts it.

### G2 — A restored queue drops YouTube tracks that were never downloaded (S3, open)

`maybeRestoreQueue()` (`ui/viewmodel/QueueController.kt:166`) resolves saved ids
against `localTracks + searchResults + downloadedTracks`. A remote track that was
in the queue but never downloaded and is not in the current search results is
dropped silently. A 40-track YouTube queue can restore as five tracks.

The `QueueStore` comment argues ids are enough, and it is right about storage:
the ids are exactly what is needed. What is missing is a way to turn an id back
into a `Track` after the process has died. Room already holds a `song` row for
every track that ever played (`recordHistory` upserts before writing the event),
and `songsByIds()` would resolve the rest in one query.

Not fixed here because it needs a decision the code cannot make: a restored
queue of YouTube tracks will not autoplay (each needs a stream resolve), so the
restore would have to mark them unresolved and resolve lazily on advance. That
is a playback-flow change, not a lookup change, and it should be verified on a
device. Recorded as R-2 in the roadmap.

## F. Permissions

### F1 — The audio permission dialog fired on cold start (S2, fixed)

`TunePlayerScreen.kt` launched the `READ_MEDIA_AUDIO` request from
`LaunchedEffect(Unit)` when the permission was absent. On a cold launch that
dialog appears over the launcher splash, before the user has seen a screen or
asked for anything. A user who wants only YouTube Music (the app's other half)
is met with an unexplained system prompt as the first interaction, and a denial
is sticky: the library then shows an empty state with a button as the only path
back.

Fix applied: no prompt on launch. `LibraryScreen` already has the correct path —
an empty state with "Grant access" — and that is now the only trigger.

### F2 — `POST_NOTIFICATIONS` was declared but never requested (S2, fixed)

The manifest declares the permission; nothing in Kotlin referenced it (`grep`
over `app/src/main` returned no matches). On Android 13+ the media notification
is suppressed until it is granted, and that notification is what carries the
lock-screen and notification-shade transport controls. The feature the manifest
advertises was unreachable.

Fix applied: request once, on the first actual playback, from a
`rememberSaveable`-guarded effect. That is the moment the user has a reason to
want the notification. A denial is respected — no repeat prompt.

## H. Dependencies and dead code

### H1 — Seven unused dependencies (S3, fixed)

Verified by searching `app/src/main/java` for each package:

| Dependency | Import sites | Action |
| --- | --- | --- |
| `dev.chrisbanes.haze:haze` | none | removed |
| `dev.chrisbanes.haze:haze-materials` | none | removed |
| `androidx.navigation:navigation-compose` | none (`Screens` is hand-rolled) | removed |
| `com.google.guava:guava` | none | removed |
| `androidx.media3:media3-exoplayer-hls` | none | removed |
| `androidx.palette:palette` | `ui/graphics/ArtworkPixels.kt` | kept |
| `io.ktor:ktor-websockets` | `data/discord/DiscordRpcClient.kt` | kept |

`haze` and `navigation` are the interesting ones: haze is a blur library the UI
does not call, and navigation-compose is declared while navigation is
hand-rolled with a `List<String>`. Both were `implementation` dependencies in
`app/build.gradle.kts` and are now removed from the catalog and the build file.

Effect on APK size is small (R8 already stripped the code), but the catalog is
now an accurate inventory, which is what a contributor reads first.

### H2 — `Track.resolvedUri` was a dead field (S3, fixed)

`data/model/Track.kt` declared `val resolvedUri: String? = null` with the
comment "Cached stream URI for remote tracks". Nothing constructed a `Track` with
it and nothing read it; the real cache is `TunePlayerViewModel.resolvedUris`, and
the URI is passed explicitly to `playResolved`. Removed, so two caches cannot
disagree.

### I1 — `RESOLVED_HEADERS` leaked (S3, fixed)

`YouTubeMusicRepository` had a `ConcurrentHashMap<String, Map<String, String>>`
with a `@Suppress("UNUSED_PARAMETER")` above it. It was written on every resolve
and never read: an unbounded map of headers keyed by URL, retained for the
process lifetime. Removed. The headers still reach the player, attached to the
`MediaItem` and replayed by `StreamHeaderDataSource`.

### J1 — `AudioEffects.setBandLevel` had no caller (S4, fixed)

The public API allowed setting one band, while the app uses whole-preset
application (`applyPreset` / `applySettings`). Removed; the private band path used
by the presets is untouched.

### K1 — Tab lists in `Screens` unused (S4, fixed)

`mainItems` and `overflowItems` described a bottom bar layout that
`TunePlayerScreen` no longer uses. Removed, leaving only `all` (needed by
`byRoute`) which is now `private`.

## L. Persistence (open)

### L1 — Room tables `format` and `lyrics` are never written (S3)

Both are declared, migrated, and exported in the schema
(`app/schemas/…/2.json`), with DAO accessors `upsertFormat`, `format`,
`upsertLyrics`, `lyrics` — no caller anywhere.

The lyrics feature works, just not through Room: `LyricsCache` keeps text in
`tuneplayer_lyrics_cache`. So the app carries two storage designs for one
feature, and the schema grows for a table nothing fills.

Not fixed here because removing a table needs a schema v3 migration and a
decision: either finish the Room path (better queries, one cache) or drop both
tables. Deleting the entity without a migration would be a runtime crash for
existing installs.

### L2 — Nine DAO methods with no caller (S3)

`allSongs()`, `likedSongs()`, `allPlayCounts()`, `topTracksWithPlays()`,
`totalEventCount()`, `insertSearchHistory()`, `recentSearches()`,
`upsertFormat()`, `upsertLyrics()`. The favourites and search-history features
work through SharedPreferences and `uiState` instead.

Same class of problem as L1: two designs, one live. Removal is safe for the
methods, but `likedSongs()` and `recentSearches()` returning `Flow` are the
natural first step of moving those features to Room, so deleting them would
remove the seam a future migration needs. Left in place with this note.

### L3 — Legacy prefs stores are written alongside Room (S4)

`LegacyJsonMigrator` imports `FavoriteStore`, `PlaylistStore`, and
`PlayStatsStore` into Room once. Playlists then move to Room, but favourites
still go to `FavoriteStore` (`PlaybackController.recordHistory`) and play counts
still go to `PlayStatsStore` *and* Room. The comment in the migrator says legacy
stores "stay readable forever (cheap)", which is a deliberate trade, but it means
two copies of the same data can drift.

`LegacyJsonMigratorTest` covers the import itself.

### E1b — Queue in prefs, not Room (S4, accepted)

Ids joined by `0x1F` with index and position. This is the documented ponytail
(`QueueStore.kt:8`): ids from MediaStore and YouTube cannot contain that
character. It works and is cheap. Room would add per-entry metadata if the queue
ever needs it; it does not today.

## N. Architecture (open)

### N1 — `ThemeController` is process-global mutable state (S3)

`ui/ThemeController.kt:11` is an `object` holding `mutableStateOf` for theme,
dynamic colour, pure black, and accent. It is read by `TunePlayerTheme` and
written by `MainActivity` and `SettingsController`.

This works in one Activity. It sits outside the state container the rest of the
app uses, so there are two sources of truth for theme (this object and
`TunePlayerUiState.theme`), and a second Activity or a preview would see a
process-wide value rather than a scoped one. Not changed: the fix is to read
theme from `uiState` in `MainActivity` and delete the object, which touches
every theme entry point and needs visual verification.

### N2 — One 80-field state object in one `mutableStateOf` (S3)

`ui/TunePlayerViewModel.kt:70` declares `TunePlayerUiState` with 80 fields;
`:210` holds it in a single Compose `mutableStateOf`.

Consequence: the position poll (`PlaybackController.kt:29`, 250 ms tick) writes
`positionMs` and `durationMs` into the same object every tick. Any composable
that read *any* field of the state is invalidated. Compose's snapshot system
skips a composable whose read values did not change, so this is not as bad as a
full recomposition, but every reader is checked four times a second, and there is
no derived or stabilised read path for the low-churn fields.

The high-value fix is splitting playback-progress state from the rest, not
rewriting to `StateFlow`. Listed as R-3 in the roadmap.

### N3 — String-encoded navigation (S4, accepted)

`TunePlayerScreen.kt:164` keeps `backStackRoutes: List<String>` and encodes
detail arguments as `"artist:<id>"`. Restoring is free and the back handler is
three lines. Adding `navigation-compose` now would mean rewriting every route
and losing that simplicity, so this is recorded as accepted rather than
scheduled.

## O. Localisation

### O1 — 21 strings missing from `values-ja` (S3, fixed)

`values/strings.xml` has 239 strings; `values-ja/strings.xml` had 218. The
missing 21 were all recent additions:

```
discord_application_id_hint        settings_automix
discord_application_id_summary     settings_automix_summary
discord_application_id_title       settings_crossfade
error_local_playback               settings_crossfade_duration
error_stream_age_restricted        settings_crossfade_summary
error_stream_explicit              settings_discord_artwork
error_stream_network               settings_discord_artwork_summary
error_stream_no_music_video        settings_discord_remove_application_id
error_stream_unavailable           settings_discord_set_application_id
error_unknown_track                settings_discord_update_application_id
lyrics_source_kugou
```

On a Japanese device those screens and error banners fell back to English.

Fixed: all 21 are translated in `values-ja/strings.xml`, which now matches the
English file exactly (`values` 239, `values-ja` 239, no extras). The Japanese
wording follows the register of the existing entries in that file, which is
plain polite form (`です・ます`) rather than the shorter declarative style used
in English.

Guard: both files parse as XML, and a set comparison of `name` attributes
reports zero missing and zero extra.

## P. Testing

### P1 — No Android-runtime tests (S4)

151 JVM tests across 24 suites, all pure logic. Nothing exercises:

- Room migrations (schema v1 exists only in `app/schemas`, no
  `MigrationTestHelper` test),
- the `PlaybackService` lifecycle or the crossfade handoff against a real
  `ExoPlayer`,
- Compose screens, navigation, or the permission flow.

`PlaybackServiceTest.kt` is named for the service but tests only the pure helper
functions beside it. That is disclosed in the file itself.

Consequence for this audit: every fix above is verified by compilation and the
existing suite, not by a device run. Statements like "the notification now
appears" are reasoned from the Media3 contract, not observed. Anything that
needs a device is marked that way in the changelog.

## Q. Repository hygiene

### Q1 — No README, LICENSE, or documentation (S4, fixed for docs)

There was no `README.md`, no `LICENSE`, and no `docs/`. A public repository with
no readable orientation makes every one of the findings above need a fresh
reader to rediscover.

Added: `docs/PROJECT_ANALYSIS.md`, `docs/ARCHITECTURE.md`, this file,
`docs/IMPROVEMENT_ROADMAP.md`, and `CHANGELOG.md`.

Still open: `LICENSE`. Choosing one is a legal decision for the repository owner,
not something to add silently.

## 9. Verification performed

Baseline, before any change (local run, commit `ee7ee06`):

```
ANDROID_HOME=$HOME/android-sdk ./gradlew :app:assembleDebug :app:testDebugUnitTest
BUILD SUCCESSFUL — 146 tests, 23 suites, 0 failures, 0 skipped
```

After the changes in this tree, all builds are run by GitHub Actions (`.github/workflows/android.yml`):

```
./gradlew :app:assembleDebug :app:testDebugUnitTest
tests=151 failures=0 errors=0 skipped=0 suites=24
QueueOrderMergeTest ran: True
```

```
./gradlew :app:assembleRelease
> Task :app:minifyReleaseWithR8
> Task :app:lintVitalRelease
> Task :app:packageRelease
BUILD SUCCESSFUL
```

The release job is the only path that runs R8, so it is now also reachable
through `workflow_dispatch`; otherwise a minification regression stays invisible
until a tag is pushed. The workflow prints the parsed JUnit totals itself,
because a passing Gradle run says nothing about how many tests ran.

Additional checks:

- `grep` over `app/src/main` for each removed dependency's package: no import
  sites.
- `grep` for `R.string.` across `.kt` and `.xml`: every string in
  `values/strings.xml` is referenced except `queue_badge_overflow`, which is
  pre-existing and unrelated.
- Commit count comparison for B1: `59` in a full clone, `1` in a `--depth 1`
  clone.

Not verified: behaviour on a device or emulator. `adb devices` returned an empty
list and no system image is installed, so the notification, permission, and
error-banner changes are reasoned from the APIs, not observed. This is the one
gap a reviewer should treat as unconfirmed.

## 10. Severity of what remains

Nothing at S1 or S2 remains open. What is left is one duplicated storage design
(L1, L2, L3), two architecture decisions that are real but expensive to reverse
(N1, N2), and the absence of device tests (P1). None of them break playback,
lose data, or leak credentials in the current build.
