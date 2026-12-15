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
| G2 | S3 | Restoring a queue drops queued YouTube tracks that were never downloaded | **Fixed** |
| H1 | S3 | Seven unused dependencies in the version catalog and build file | **Fixed** |
| H2 | S3 | `Track.resolvedUri` written by nothing, read by nothing | **Fixed** |
| I1 | S3 | `RESOLVED_HEADERS` map grew forever and was never read | **Fixed** |
| J1 | S4 | `AudioEffects.setBandLevel` had no caller | **Fixed** |
| K1 | S4 | `Screens.mainItems` / `overflowItems` unused | **Fixed** |
| L1 | S3 | `format` and `lyrics` Room tables never written | **Fixed** (v4) |
| L2 | S3 | DAO methods with no caller | **Fixed** |
| L3 | S4 | Legacy prefs stores still read alongside Room | **Fixed** (likes + search history; play-history ids remain by design) |
| M1 | S2 | No `POST_NOTIFICATIONS` handling meant no lock-screen controls (see F2) | **Fixed** |
| N1 | S3 | `ThemeController` is a process-global `mutableStateOf` outside Compose | Partly fixed |
| N2 | S3 | 80-field state in one `mutableStateOf` recomposes broadly | Partly fixed |
| N3 | S4 | Hand-rolled string navigation instead of a typed graph | Accepted |
| O1 | S3 | Missing `values-ja` translations for 21 strings | **Fixed** |
| P1 | S4 | No instrumentation tests; no Room migration test; playback never exercised | **Fixed** |
| Q1 | S4 | No `README`, `LICENSE`, or `docs/` before this change | **Fixed** (docs) |
| R1 | S2 | A YouTube queue reached the player as one item; playback stopped after it | **Fixed** |
| R2 | S2 | Every play and playlist add reset `playTime`, `liked`, `inLibrary`, `dateAdded` | **Fixed** |
| R3 | S3 | YouTube cookie and Discord token plaintext on disk | **Fixed** |
| R4 | S3 | Position poll copied the whole state 4×/second | **Fixed** |
| R5 | S3 | `song.liked` and `search_history` written only by the one-shot importer | **Fixed** |
| R6 | S4 | `playlist_song_map.songId` unindexed behind a cascading foreign key | **Fixed** (schema v3) |
| R7 | S2 | Sign-out left the encrypted credential on disk and the user signed in | **Fixed** |
| R8 | S2 | Liked tab and history lost any track not currently loaded | **Fixed** |
| R9 | S3 | `search_history` was written and never read | **Fixed** |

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
still plaintext at rest in phase 1. Encrypted storage (`EncryptedSharedPreferences`
or the Keystore) needs a migration that reads the old file once and rewrites it,
and `androidx.security-crypto` is deprecated with no replacement shipped.

Phase 2 did it with the Keystore, no dependency: `CredentialVault` encrypts both
credentials with a device-bound AES key. See finding V5 below.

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

### G2 — A restored queue drops YouTube tracks that were never downloaded (S3, fixed)

`maybeRestoreQueue()` resolved saved ids against
`localTracks + searchResults + downloadedTracks`. A remote track that was queued
but never downloaded, and not in the current search results, was dropped
silently: a 40-track YouTube queue could restore as five tracks.

Phase 2 fixed it as the roadmap asked — a lookup plus a lazy resolve, not a
rewrite. Ids missing from memory now resolve through `songsByIds()` in the saved
order, and the queue keeps entries the player cannot play yet.

The deeper defect the validation found is wider than this finding stated:
`pushQueueToPlayer()` skipped *every* entry without a cached URI and then handed
the player the survivors with a start index computed against the filtered list.
A YouTube queue therefore reached the player as one item — or none — whenever it
had not been resolved before the process died, and auto-advance stopped after it.
The player now receives the contiguous run of playable entries around the start
index, `prefetchNextQueueEntry()` resolves and appends the next remote entry on
each track start and transition, and `advanceAfterTrackEnded()` continues from
the queue when the player reports `ENDED` with tracks still behind it.

Restoration no longer autoplays, so the "each needs a stream resolve" caution is
handled by resolving exactly one entry ahead rather than the whole list.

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

## G.7 Phase 2 — validation and new findings

The second pass re-checked every open item against the source instead of the
previous report. Three of the recorded findings were stale or understated, and
one bug was introduced by the phase 1 fixes themselves.

### V1 — The phase 1 queue fix mutated the wrong columns (S2, fixed)

`recordHistory` (phase 1) wrote `dao.upsertSong(SongEntity.fromTrack(track))`
before each event. `fromTrack` carries defaults — `playTime = 0`,
`liked = false`, `inLibrary = false`, `dateAdded = 0` — so every play reset the
song's measured listening time and its like. `addToPlaylist` had the same call,
so adding a played track to a playlist did the same, and `addQueueToPlaylist`
also cleared `inLibrary` for the whole queue. Room's `@Upsert` replaces the row;
it does not merge.

Fixed in one place: `recordSongMetadata` (`data/db/SongRows.kt`) inserts the row
only when absent (`OnConflictStrategy.IGNORE`) and then updates the descriptive
columns. Both callers use it. `SongMetadataPreservationTest` pins the rule.

### V2 — The queue defect was wider than G2 stated (S2, fixed)

G2 described restore dropping remote tracks. The actual cause was in
`pushQueueToPlayer`: it filtered out every entry without a cached stream URI and
then passed a start index computed against the filtered list. Any YouTube queue
that had not been resolved in this process — a search result list, a saved
playlist of YouTube tracks, a restored queue — reached the player as a single
item, and playback stopped when that item ended. See the rewritten G2.

### V3 — `mergeSavedQueueOrder` scrambled the queue (S2, fixed)

The phase 1 helper kept ids the player never received by appending them after
the played ones. That is right when the player holds a permutation, which only
happens after a real shuffle. For a YouTube queue it holds a *subsequence*, so
appending moved every remote track behind every local one. The helper now keeps
the saved order when `played` is a subsequence of it, and still lets a shuffled
player win. Two tests cover both branches.

### V4 — Stale findings, corrected

- L2 listed nine methods; a caller count after phase 1 found twenty with no
  caller, because `recordHistory`'s sibling paths had stopped using several.
  Deleted, except the two used inside `@Transaction` bodies and the one a test
  needs.
- N2 claimed the 4 Hz poll made every state reader recompose. Compose skips a
  composable whose read values are unchanged, so the real cost was every reader
  being *checked* at 4 Hz. Still worth fixing, now fixed, but the stated
  consequence was too strong.
- N1 said theme had two sources of truth. It still does, but the four-flag
  invalidation was the concrete defect, and that is fixed.
- The roadmap's "delete the DAO methods" and "mirror favourites/history" items
  were listed as future work while a one-shot importer already wrote those
  tables; the real gap was live writers, not the migration.

### V5 — Credentials were still plaintext after the backup fix (S2, fixed)

A1 stopped Auto Backup from carrying `tuneplayer_settings.xml`, which closed the
path that moves the cookie off the device. It did not close reading it: the file
was plaintext in private storage, so anything with root, an ADB backup, or a
device-transfer of app data could still take a live YouTube session and a Discord
token. Calling A1 "fixed" was accurate about backup and misleading about the
file.

Phase 2 encrypts both with a key generated inside the Android Keystore
(`CredentialVault`): AES-256/GCM/no-padding, random IV per write, stored as
`enc:v1:<iv>:<ciphertext>` in `tuneplayer_credentials.xml`. The key is
non-exportable, so the ciphertext is useless off-device.

Both storage forms are marked. The fallback originally stored the raw value, so
a cookie beginning with the encryption marker would have been parsed as
ciphertext, failed to decrypt, and read back as null — a silent logout on exactly
the branch that exists to prevent one. `CredentialVaultTest` covers the Keystore round-trip, the
absence of the secret in the stored string, the marked fallback, and the
unmarked value written by earlier versions.

The failure path is deliberate: if the Keystore rejects or invalidates the key, the
value is written the old way and the error is logged. Extracting a Keystore key is
impossible, so the alternative — dropping the credential — would log the user out
after an OS upgrade with no explanation. The prefs fallback and the plaintext
delete-on-write handle the one-time migration without a flag.

The YouTube data-sync id and auth-user index were left in the settings file at
first. Phase 3 moved them into the vault as well, next to the cookie they belong
to, and clears them on sign-out; leaving them plaintext while the cookie was
encrypted was half a change.

### V6 — Sign-out did not delete the encrypted credential (S2, fixed)

Introducing `CredentialVault` in this same change set made two existing methods
wrong. `clearYouTubeSession()` and `clearDiscordToken()` remove the preference
keys, which was complete when the values lived there. The vault is a different
file, and the getter reads the vault first, so the encrypted copy survived and
the next launch still had a session. Signing out did not sign out, and the
credential stayed on disk.

Both now remove the vault entry. `CredentialVaultTest.signingOutClearsTheEncryptedCopy`
pins it, which is the kind of check that would have caught this before a device
did.

The same class of leak appears in the backup importer, where it is harmless and
now documented: `BackupManager` clears each listed preferences file before writing
it, so the credentials file must stay unlisted. It is encrypted with a key that
does not exist on the target device, so there is nothing useful to carry anyway.

### V7 — The Liked tab and history lost tracks that were not on screen (S2, fixed)

Two read paths filtered whatever happened to be in memory:

- `TunePlayerScreen` built the Liked list as `localTracks + searchResults +
  downloadedTracks` filtered by `favoriteIds`. A liked YouTube track that was not
  in the library, a download, or the current search result simply was not there.
- `refreshHistoryTracks()` resolved the recent-play ids against the same three
  lists. A real history is mostly YouTube tracks that are not loaded, so most of
  it was dropped — the same defect fixed for stats and playlists in phase 1,
  which the earlier audit missed here.

This was invisible while likes lived in preferences only: the set said "liked"
and the list said "not loaded", with nothing in between. Making Room the
authority exposed it, because now there was a row to show.

Fixed by resolving both from Room: `favoriteTracks` in the UI state is built
from `songsByIds(likedSongIds())`, and history resolves memory-first, then Room.

### V8 — Search history was mirrored and never read (S3, fixed)

`search_history` got a writer in phase 2 and no reader. `SettingsStore` stayed
the read path, so a cleared prefs file lost the suggestions while the table kept
them, and the history could not be queried by date.

Phase 3 read the table instead: `recentSearchQueries()`, imported from the prefs
list once and then cleared, matching what likes did. The prefs cap and the SQL
`LIMIT` are now one constant so they cannot disagree.

Also worth recording: `SearchHistoryLogicTest` re-implemented the dedupe
expression inline instead of calling it, so it asserted that a copy of the code
equals itself. The rule moved to `updatedSearchHistory()` and the test now calls
it, which is the only reason the cap and "promote instead of duplicate" cases
were worth adding.

### V9 — The unindexed cascading foreign key (S4, fixed in phase 3)

`playlist_song_map.songId` is a child column of a cascading foreign key with no
index, so SQLite scans the map for every deleted song. Adding `@ColumnInfo(index
= true)` requires schema v3 and a migration for every installed device; doing it
inside a fix for three unrelated problems would put a migration in a change set
nobody was reviewing for migrations.

Phase 3 did it as its own change: `@ColumnInfo(index = true)`, `MIGRATION_2_3`,
schema v3, and a `MigrationTest` case that seeds a v2 database with a playlist
row and checks it survives with the index present. Its first CI run failed with
"Missing file: .../3.json", because `MigrationTestHelper` reads the export from
the test APK and the file did not exist until KSP wrote it in that same build.
The artifact is now committed with the change.

## L. Persistence (partly open)

### L1 — Room tables `format` and `lyrics` were never written (S3, fixed)

Both were declared, migrated, and exported in the schema, with only the DAO
accessors keeping them company. Nothing wrote them and nothing read them.

Phase 2 removed the accessors, which made the situation honest but left two empty
tables in the database. Phase 3 finished it: `MIGRATION_3_4` drops both, schema
v4.

The decision was abandon, not finish. Lyrics live in `LyricsCache` — a
preferences file read synchronously on the track-change path, where a suspend DAO
read would have to be threaded through `loadLyrics`, `prefetchLyrics`, and
`resolveLyrics`. Stream format details are not cached anywhere: they arrive on the
player's `Tracks` callback and are displayed, so a `format` table has no reader
even in principle.

`MigrationTest.migrate3To4_dropsTheUnusedTablesAndKeepsEverythingElse` seeds a row
in each table before upgrading, so the drop is proven to work with data present
and to leave the song row and its play history untouched.

### L2 — DAO methods with no caller (S3, mostly fixed)

`allSongs()`, `likedSongs()`, `allSongsOnce()`, `allPlayCounts()`,
`topTracksWithPlays()`, `totalEventCount()`, `recentSearches()`,
`removeSearch()`, `recentEvents()`, `format()`, `upsertFormat()`,
`upsertLyrics()`, `lyrics()`, `clearLyrics()`, `song()`, `playlist()`,
`playlistList()`, `playlistSongMaps()`, `clearPlaylistSongs()`, and
`deletePlaylistSongs()` had no caller.

Deleted in phase 2, with two exceptions where the method is used internally by a
`@Transaction` default body (`playlistList()`, `deletePlaylistSongs()`) or is the
only way a test reads back a row (`song()`).

`insertSearchHistory()`, `recentSearches()`, `likedSongs()`, and
`setLiked()` were kept and given real writers instead, which is why they are no
longer listed above: see L3.

### L3 — Legacy prefs stores are written alongside Room (S4, fixed)

`LegacyJsonMigrator` imports `FavoriteStore`, `PlaylistStore`, and
`PlayStatsStore` into Room once. Playlists moved to Room immediately; favourites
and search history kept being read from prefs afterwards, so both existed twice
and could drift.

Phase 2 gave both a Room writer. Phase 3 finished the move: `song.liked` is the
authority for likes and `search_history` for queries, each imported from its
prefs counterpart once and then the prefs copy is cleared. See V7 and V8.

One prefs value remains by design: `FavoriteStore.history`, the recent-play id
list. It is read on the track-change path and is a list of ids rather than
queryable state, so it has no reason to be a table; `recordHistory` also writes
each play to the `event` table, which is what stats read.

`LegacyJsonMigratorTest` covers the import itself.

### E1b — Queue in prefs, not Room (S4, accepted)

Ids joined by `0x1F` with index and position. This is the documented ponytail
(`QueueStore.kt:8`): ids from MediaStore and YouTube cannot contain that
character. It works and is cheap. Room would add per-entry metadata if the queue
ever needs it; it does not today.

## N. Architecture (partly open)

### N1 — `ThemeController` is process-global mutable state (S3, partly fixed)

`ui/ThemeController.kt` is an `object` holding the theme selection. Phase 2
replaced its four independent `mutableStateOf` flags with one immutable
`ThemeState`, so a change is a single assignment and a reader can no longer
observe a new accent with a stale dark flag. `applyFrom()` sets the whole
persisted configuration at once, which `MainActivity` and `reloadFromStores()`
were already doing four writes at a time.

It stays process-wide deliberately: `TunePlayerTheme` wraps the screen above any
ViewModel scope and has to survive configuration change without being tied to one
screen. The duplicate `TunePlayerUiState.theme` remains the mirror the settings
screen edits; collapsing it into the controller would mean the settings screen
writes to an object instead of state, which is a larger change than this phase.

### N2 — One 80-field state object in one `mutableStateOf` (S3, partly fixed)

`ui/TunePlayerViewModel.kt` declares `TunePlayerUiState` with ~78 fields, held
in one Compose `mutableStateOf`.

Consequence: the position poll (`PlaybackController.kt`, 250 ms tick) used to
write `positionMs` and `durationMs` into that object every tick. Compose skips a
composable whose read values did not change, so this was not a full
recomposition, but every reader of every field was checked four times a second.

Phase 2 moved both fields into `ui/PlaybackProgress.kt`, which the poll writes
and the mini player, now-playing sheet, and lyrics sheet read directly. Those
three composables now recompose on a tick; nothing else does. The remaining 78
fields change on user action, so the 4 Hz case is gone; splitting them further
is R-6 in the roadmap.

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

### P1 — No Android-runtime tests (S4, fixed)

160 JVM tests across 26 suites, all pure logic, plus 19 instrumentation tests
across 5 classes executed on an API 34 emulator in CI:

| Class | Covers |
| --- | --- |
| `MigrationTest` | v1→v2, v2→v3, v3→v4 with seeded rows |
| `SongMetadataPreservationTest` | the insert/refresh split does not reset `playTime` or `liked` |
| `FavoritesInRoomTest` | the liked read path, the toggle, the placeholder import |
| `CredentialVaultTest` | Keystore round-trip, marked fallback, legacy read, sign-out |
| `PlaybackServiceSmokeTest` | a real `MediaController` plays a file through the real service and reports play/pause; a two-item queue advances |

`PlaybackServiceSmokeTest` closes the gap this audit opened with: every earlier
statement about the service was reasoned from the Media3 contract. It now starts
the service, connects a controller, hands it a generated silent WAV, and asserts
the player reports playing then paused, plus that `seekToNextMediaItem` moves a
two-item queue.

What it does not cover, and still needs a device with audio: the crossfade
handoff (two decoders and real timing), audio focus loss taken by another app,
Bluetooth transport controls, and the notification's transport buttons. Those
remain reasoned rather than observed.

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

All builds now run in GitHub Actions (`.github/workflows/android.yml`); no local
Gradle invocation is part of this change set after the baseline.

Phase 1, run [47572230924](https://github.com/afrizal1211/tuneplayer/actions/runs/47572230924):

```
./gradlew :app:assembleDebug :app:testDebugUnitTest
tests=160 failures=0 errors=0 skipped=0 suites=26
QueueOrderMergeTest ran: True

./gradlew :app:assembleRelease
> Task :app:minifyReleaseWithR8
> Task :app:lintVitalRelease
> Task :app:packageRelease
BUILD SUCCESSFUL
```

Phase 2, run [47606103340](https://github.com/afrizal1211/tuneplayer/actions/runs/47606103340): 160 JVM tests, 10 instrumentation tests, R8 green.

Phase 3, run [47633076003](https://github.com/afrizal1211/tuneplayer/actions/runs/47633076003) at `fe994ad`:

```
Build Debug APK            success   tests=160 failures=0 errors=0 skipped=0 suites=26
Instrumentation Tests      success   tests=19 failures=0 errors=0 skipped=0 classes=5
  ran: com.tuneplayer.app.data.db.MigrationTest            (v1->v2, v2->v3, v3->v4)
  ran: com.tuneplayer.app.data.db.SongMetadataPreservationTest
  ran: com.tuneplayer.app.data.db.FavoritesInRoomTest      (4 cases)
  ran: com.tuneplayer.app.data.prefs.CredentialVaultTest   (6 cases)
  ran: com.tuneplayer.app.playback.PlaybackServiceSmokeTest (2 cases)
Build Pre-Release APK      success   (minifyReleaseWithR8, lintVitalRelease)
```

Two failures along the way, both in the new playback test and both instructive.
The first attempt called `MediaController.release()` from `tearDown` on the
instrumentation thread, which throws `IllegalStateException` because the
controller verifies its application thread; the cases reported as failures after
0.1s, too fast to have waited on anything. Moving every controller call onto
`runOnMainSync` fixed it, and the assertions then ran for real.

The v3 migration test failed on its first run with `Missing file: .../3.json`:
`MigrationTestHelper` loads the export from the test APK, and the schema for a
new version does not exist until KSP has generated it, which happens in the same
build. The generated file is now committed, taken from the `room-schemas`
artifact rather than written by hand.

An earlier phase 2 run failed and is worth recording: the first instrumentation
job reported 4 tests in 1 suite because the report script counted the combined
`<testsuites>` root, which also hid which classes ran. Both are fixed in the
script.

The pre-release job is the only path that runs R8, so it is also reachable
through `workflow_dispatch`; otherwise a minification regression stays invisible
until a tag is pushed. Each job prints its parsed JUnit totals, because a passing
Gradle run says nothing about how many tests ran.

A failure worth recording: the first phase 2 run failed at configuration time
with `Plugin [id: 'org.jetbrains.kotlin.plugin.compose', version: '2.4.20'] was
not found`, while the release job in the same run resolved it. That was a
runner-side plugin-portal failure, not a repository change; the rerun of the same
commit passed. The real compile error in the first run was one missing import
(`setLikeFlag`), reported as "cannot infer type for R".

Additional checks:

- `grep` over `app/src/main` for each removed dependency's package: no import
  sites.
- `grep` for `R.string.` across `.kt` and `.xml`: every string in
  `values/strings.xml` is referenced except `queue_badge_overflow`, which is
  pre-existing and unrelated.
- Commit count comparison for B1: `59` in a full clone, `1` in a `--depth 1`
  clone.
- Every DAO method counted again by caller after the deletions; the two left
  behind are used inside a `@Transaction` body or by a test.

Not verified on a device: the notification-permission prompt, permission timing,
the local-error banner and its skip behaviour, shuffled-queue restore across a
real process death, the crossfade handoff, audio focus loss taken by another app,
and the Keystore key-invalidation path on real hardware.

The emulator now covers Room (all migrations), the insert paths, the Keystore
crypt/decrypt round-trip, and a real service playing a real file with a real
controller. That is the playback engine's first end-to-end check; the invalidation
branch and crossfade timing cannot be triggered on purpose in a test. This is the gap a reviewer should treat as unconfirmed.

## 10. Severity of what remains

Nothing at S1 or S2 remains open. What is left is one duplicated storage design
(L1, L3), two architecture decisions that are real but expensive to reverse (N1,
N2), and the playback engine still having no on-device test (P1). The deferred
schema change (R-2: unindexed child foreign key) turned out to be already fixed
in schema v3 — every child column of a cascading foreign key in
`PlaylistEntities.kt` carries `@ColumnInfo(index = true)`; closed as stale.
None of the remaining items break playback, lose data, or leak credentials in the
current build.
