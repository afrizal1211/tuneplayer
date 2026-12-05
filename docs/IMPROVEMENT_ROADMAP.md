# TunePlayer — Improvement Roadmap

Ordered by risk removed per hour spent, not by how interesting the work is.
Every item states its trigger: the condition that makes it worth doing. If the
trigger never fires, doing it is speculative work.

Status legend: **Done** (in this change set), **Next** (worth doing soon),
**Later** (real, not urgent), **Won't** (decided against, with reason).

## 1. Completed in this change set

| Was | Now |
| --- | --- |
| Stats screen ran three `runBlocking` DAO queries from composition | One suspend pass, loaded on route entry |
| "Listening time" was `plays * 4 minutes` | Sum of measured `song.playTime`, estimate only as a fallback |
| Stats and playlists dropped tracks that were not in memory | Resolved from Room; `songsById` cache in state |
| Local playback errors were silent and could stall the queue | Message surfaced via `playbackErrorMessage`, queue advances, item kept |
| Queue order and shuffle were not persisted | Service mirrors the player's real order into `QueueStore` |
| `moveInQueue` left the player order stale | `moveMediaItem` on the player as well |
| Audio permission prompt fired over the launcher splash | Requested from the library empty state |
| `POST_NOTIFICATIONS` declared but never requested | Requested once on first playback |
| `allowBackup=true` with no rules shipped the YouTube cookie and Discord token to cloud backup | `backup_rules.xml` + legacy rules exclude the settings file |
| CI built every release with `versionCode = 1` | `fetch-depth: 0` on all checkout steps |
| Seven unused dependencies | Removed from catalog and build file |
| Dead `Track.resolvedUri`, `RESOLVED_HEADERS` leak, unused `setBandLevel`, unused `Screens` lists | Removed |
| No project documentation | `docs/` plus `CHANGELOG.md` |
| Japanese locale missing 19 strings | All 239 strings translated |

## 2. Next — highest value first

### R-1. Split playback progress out of the shared state (S3, high value)

**What.** `TunePlayerUiState.positionMs` and `durationMs` are written every
250 ms (`ui/viewmodel/PlaybackController.kt:29-47`). Give progress its own small
object — `mutableStateOf(PlaybackProgress(position, duration))` or a
`StateFlow<PlaybackProgress>` — and leave the 78 other fields alone.

**Why.** Every composable that read any part of `uiState` is currently checked
against a changed object four times a second. The consumers that only need
progress (seek bar, elapsed label, lyric highlighting) then update independently
of the queue, library, and settings consumers.

**Trigger.** Any report of jank while a track plays, or when profiling shows
`TunePlayerScreen` recomposing at 4 Hz.

**Cost.** Touches about a dozen call sites, no behaviour change. Low risk, but it
is a refactor across the whole UI layer, so it needs a device to confirm.

### R-2. Restore a queue of remote tracks (S3)

**What.** `maybeRestoreQueue()` drops saved ids it cannot resolve from memory
(`ui/viewmodel/QueueController.kt:166`). Resolve them from the `song` table
instead, and let a YouTube item stay unresolved until the player reaches it.

**Why.** A 40-track YouTube queue can restore as a handful of tracks after a
process death. `recordHistory` already stores a `song` row for every track that
played, so the data to rebuild the queue exists.

**Caution.** An unresolved item cannot be handed to ExoPlayer, and queue
positions must still line up with the player's list. The restore path needs to
resolve the first item, then resolve each following item as it becomes current.
That is why this is a playback-flow change rather than a query swap, and why it
needs a device to confirm.

**Trigger.** A report of losing queue contents after the app is backgrounded and
killed, which on aggressive OEM builds is the normal path.

### R-3. One storage design for lyrics (S3)

**What.** Decide between Room (`lyrics` table, DAO already exists) and
SharedPreferences (`LyricsCache`, currently live). Delete the loser, including
the table if that is the answer — which needs a schema v3 migration.

**Why.** Two designs for one feature means the next contributor picks whichever
file they open first.

**Trigger.** The next lyrics feature (translation, per-line editing, sharing).

### R-4. Add the three device tests that matter (S4)

**What.** Add `androidTest` with three tests only: a Room migration test from
schema v1 to current, a `PlaybackService` start/play/pause smoke test with a
`MediaController`, and one Compose test that walks the back stack.

**Why.** This audit could not verify anything that needs an Android runtime. A
three-test instrumentation suite is the difference between "should work" and
"verified".

**Trigger.** Before the next release that changes playback or the schema.

### R-5. Delete the DAO methods nothing calls (S3)

**What.** `allSongs()`, `allPlayCounts()`, `topTracksWithPlays()`,
`totalEventCount()`, `insertSearchHistory()`, `recentSearches()`,
`upsertFormat()`, `upsertLyrics()`, `likedSongs()`.

**Why.** Nine methods, zero callers. Keeping them costs nothing at runtime but
misleads: a reader has to check each one before believing the DAO.

**Exception.** `likedSongs()` and `recentSearches()` return `Flow` and are the
natural first step of R-6. Keep those two if R-6 is going to happen; delete the
rest now.

**Trigger.** Immediately, once R-6 is either scheduled or decided against.

### R-6. Finish or abandon the Room migration for favourites and search history (S4)

**What.** Favourites live in `FavoriteStore` prefs and are mirrored nowhere;
search history lives in `SettingsStore` while a `search_history` table sits
empty. Either finish the move or delete the tables.

**Why.** `LegacyJsonMigrator` exists specifically because this move was started.
Half-finished migrations are the most expensive kind of debt: both paths must be
maintained and they can drift.

**Trigger.** The next feature that needs to join favourites or history with
songs in a query.

## 3. Later — real, not urgent

### R-7. Move credentials out of plaintext prefs (S3)

**What.** The YouTube cookie and Discord token are still plaintext in
`tuneplayer_settings.xml`. Cloud backup no longer carries them (fixed), private
storage still holds them.

Options, in order of preference:

1. **Keystore-wrapped file, own implementation.** Generate an AES key in the
   Android Keystore, encrypt the two strings, store ciphertext in prefs. About
   80 lines, no dependency, survives the `security-crypto` deprecation.
2. **`androidx.security:security-crypto`.** Milestone API is deprecated with no
   replacement; using it means a migration later anyway.

Both need a one-time migration that reads the old plaintext once, writes
ciphertext, and clears the old keys.

**Trigger.** A release where the account session becomes long-lived, or a report
of the data directory being readable by another tool.

### R-8. Unify `ThemeController` into the ViewModel state (S3)

**What.** Delete the process-global `object ThemeController` (`ui/ThemeController.kt:11`)
and read theme settings from `uiState` inside `MainActivity`, applying them
before `setContent`.

**Why.** Two sources of truth for theme today. One source is the app-wide
pattern everywhere else.

**Trigger.** A second Activity, a widget configuration screen, or Compose
previews that need a theme.

**Caution.** `MainActivity` reads the settings synchronously from prefs before
the first composition. Keep that: reading them from the ViewModel instead would
mean a frame of the wrong theme at launch.

### R-9. Add `LICENSE` (S4)

The repository is public with no license, which means the default is
all-rights-reserved even though the code is readable. Choosing a license is the
owner's decision. Recording it here so it is not silently forgotten.

### R-10. Local library: folders and incremental scanning (S3, feature)

`LocalMusicRepository` issues one query and returns everything. There is no
folder grouping, no `dateModified` tracking, and no `ContentObserver`. On a
50,000-track library that is a multi-second scan on every refresh, and the
grouping UI only offers songs/albums/artists.

**Trigger.** A user report of slow library load, or a request for folder
browsing. Not worth pre-building.

## 4. Won't do

### W-1. Replace the hand-rolled navigation with Navigation-Compose

The back stack is a `List<String>` saved for free, with a three-line back
handler. Navigation-Compose would type the routes and give result passing, at
the cost of rewriting every route and every call site. The current design is
correct for ten tabs and three parameterised destinations. Revisit only if
result passing or deep linking to a parameterised route becomes a requirement.

### W-2. Introduce a DI framework

`TunePlayerApp` holds 14 lazy singletons. Hilt would generate more code than the
object graph it replaces, and the current pattern has no known failure mode — no
scope leaks, no per-Activity singletons. Revisit if the graph crosses 30 objects
or a singleton needs a scoped lifetime.

### W-3. Replace SharedPreferences with DataStore wholesale

`QueueStore` and the small scalar stores are correct as prefs: small, written
from the main thread, no schema. DataStore earns its cost for
`tuneplayer_settings` only if settings observation from multiple consumers
becomes a problem. Not now.

### W-4. Migrate the queue to Room

Ids joined by `0x1F` with index and position is documented, cheap, and correct
for the current data. Room would help only if queue entries need per-entry
metadata (source, added-at, per-entry playback state). They do not.

### W-5. Swap libraries for popularity

Media3, Room, Ktor, Coil, and Compose are all doing exactly what the app needs.
The audit found no case where a library was the problem; the problems were in
how the app used them.

## 5. Sequencing

```
Done        Security + CI + correctness fixes (this change set)
Next        R-1 (progress state split)  ->  R-5 (delete dead DAO)  ->  R-4 (device tests)
Later       R-2 (queue restore)  ->  R-3 (lyrics storage)  ->  R-6 (favourites/history)
            ->  R-7 (credential encryption)
Optional    R-8 (theme)  R-9 (license)  R-10 (local library)
```

R-4 is placed after R-1 and R-5 because the instrumentation suite is more useful
once the surface it tests has stopped moving.

## 6. How to verify a change here

Builds run in GitHub Actions, not on a developer machine:

```bash
gh workflow run android.yml --ref <branch>   # debug + unit tests + release (R8)
gh run watch                                 # job steps and parsed JUnit totals
```

The debug job prints `tests=… failures=… suites=…`, so a suite that stopped
being collected is visible rather than passing silently. The pre-release job is
the only one that runs `assembleRelease`, and needs `workflow_dispatch` (or a
push to `main`) to run at all.

What still needs a device: notification controls, permission prompts, crossfade
audio, widget updates, Bluetooth transport.

The release build is worth running for any change near `data/db`,
`data/youtube`, or `playback/`: those are the areas whose keep rules in
`app/proguard-rules.pro` are load-bearing.
