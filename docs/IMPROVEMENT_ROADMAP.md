# TunePlayer — Improvement Roadmap

Ordered by risk removed per hour spent, not by how interesting the work is.
Every item states its trigger: the condition that makes it worth doing. If the
trigger never fires, doing it is speculative work.

Status legend: **Done** (in this change set), **Next** (worth doing soon),
**Later** (real, not urgent), **Won't** (decided against, with reason).

## 1. Phase 1 — completed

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
| `allowBackup=true` with no rules shipped the YouTube cookie and Discord token to cloud backup | `backup_rules.xml` + legacy rules exclude the credential files |
| CI built every release with `versionCode = 1` | `fetch-depth: 0` on all checkout steps |
| Seven unused dependencies | Removed from catalog and build file |
| Dead `Track.resolvedUri`, `RESOLVED_HEADERS` leak, unused `setBandLevel`, unused `Screens` lists | Removed |
| No project documentation | `docs/` plus `CHANGELOG.md` |
| Japanese locale missing 19 strings | All 239 strings translated |

## 2. Phase 2 — completed

Ordered as it was implemented, which is also the order of risk removed.

| Was | Now |
| --- | --- |
| A YouTube queue reached the player as one item, because every entry without a resolved URI was skipped; playback stopped after it | The player gets the contiguous run of playable entries; the next remote entry is resolved and appended on each transition |
| A restored queue dropped every YouTube track that was not downloaded | Ids resolve from the `song` table as well, in the saved order |
| Queue sync appended unplayed ids at the end, scrambling the order | The saved order is kept when the player holds a subsequence of it; a real shuffle still wins |
| The 250 ms position poll wrote into the shared 80-field state, so every reader was re-checked 4×/s | `PlaybackProgress` holds position and duration; only the progress consumers recompose |
| No Android-runtime tests; the Room migration and insert paths were only reasoned about | `androidTest` with a v1→v2 migration test and a metadata-preservation test, run on an emulator in CI |
| Every play and every playlist add reset `playTime`, `liked`, `inLibrary`, and `dateAdded` (plain upsert of `fromTrack`) | `insertSongIfAbsent` then `refreshSongMetadata`, which touches descriptive columns only |
| YouTube cookie and Discord token were plaintext in prefs | Encrypted with a Keystore-held AES key in `tuneplayer_credentials.xml`; plaintext copy deleted on first write; both storage forms marked so a fallback value cannot be read as ciphertext |
| Signing out removed the prefs key only, leaving the encrypted credential readable | `clearYouTubeSession` and `clearDiscordToken` remove the vault entry too |
| `song.liked`, `search_history`, `format`, and `lyrics` were written only by the one-shot legacy importer | Favourites and search history have live writers; the dead tables were dropped from the DAO |
| `ThemeController` held four independent flags, so an accent change invalidated every theme reader and was briefly visible with the old dark flag | One immutable `ThemeState`; a change is a single assignment |

## 3. Phase 3 — completed

| Was | Now |
| --- | --- |
| `playlist_song_map.songId` unindexed behind a cascading foreign key, so every song delete scanned the map | `@ColumnInfo(index = true)` plus `MIGRATION_2_3`, schema v3, covered by `MigrationTest` |
| The YouTube data-sync id and auth-user index sat in plain settings while the cookie was encrypted | Both in `CredentialVault`, cleared on sign-out |
| The exported Room schema could only be produced by KSP, so a version bump had no committed JSON | The debug job uploads `app/schemas`, and the artifact is committed with the change |

## 4. Next

### R-3. One storage design for lyrics (S3)

**What.** Decide between Room (`lyrics` table) and SharedPreferences
(`LyricsCache`, which is live). Delete the loser, including the table if that is
the answer. That is a schema v4 migration now that v3 is spent on the index.

**Why.** The DAO no longer exposes lyrics, so the table now has no access path at
all. Two designs for one feature means the next contributor picks whichever file
they open first.

**Trigger.** The next lyrics feature (translation, per-line editing, sharing), or
R-2's migration.

### R-4. Finish or abandon the favourites/search move (S4)

**What.** Phase 2 mirrored both into Room, so SQL now has the data. The reads
still come from prefs. Either make Room the read path (`likedSongs()`,
`recentSearches()` as `Flow`) or accept the mirror as the end state.

**Why.** A mirror that nothing reads is a copy that can silently drift; the
current state is better than before but not finished.

**Trigger.** A feature that needs to join favourites or history with songs in a
query — for example "most played among liked".

### R-5. A playback smoke test on a real player (S4)

**What.** The instrumentation suite covers Room and the credential vault only. A
`PlaybackService` start/play/pause test through a `MediaController`, and one
Compose test walking the back stack, would cover the two remaining untested
surfaces.

**Why.** Everything in the playback engine is still reasoned from the Media3
contract, not observed.

**Trigger.** Before a release that changes the crossfade or session code.

## 5. Later — real, not urgent

### R-6. Split the remaining UI state (S3)

**What.** Progress is out of `TunePlayerUiState`, but 78 fields remain in one
object. Library data, queue, search results, and settings could be separate
holders on the same pattern.

**Why.** `PlaybackProgress` fixed the 4 Hz case, which was the only one writing
that often. The rest change on user action, so the remaining cost is bounded.

**Trigger.** Profiling shows a recomposition cascade traceable to an unrelated
field, or a report of jank while scrolling with a large library.

### R-7. Local library: folders and incremental scanning (S3, feature)

`LocalMusicRepository` issues one query and returns everything. There is no
folder grouping, no `dateModified` tracking, and no `ContentObserver`. On a
50,000-track library that is a multi-second scan on every refresh.

**Trigger.** A user report of slow library load, or a request for folder
browsing. Not worth pre-building.

### R-8. Add `LICENSE` (S4)

The repository is public with no license, which means all-rights-reserved by
default even though the code is readable. Choosing a license is the owner's
decision.

## 6. Won't do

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

## 7. Sequencing

```
Done   Phase 1  security, CI, stats, queue persistence, local errors
       Phase 2  remote queue, progress split, data integrity, credentials, tests
       Phase 3  schema v3 index, session fields in the vault
Next   R-3 (lyrics storage, pairs with the next schema change)
       R-4 (make Room the favourites read path)
       R-5 (playback smoke test on a real player)
Later  R-6 (split the rest of the UI state), R-7 (library scanning), R-8 (license)
```

R-3 goes first because it is the last piece of the two-designs-for-one-feature
debt and it needs the same migration machinery phase 3 just built. R-5 is the
only item that would close the "reasoned, not observed" gap on playback itself.

## 8. How to verify a change here

Builds run in GitHub Actions, not on a developer machine:

```bash
gh workflow run android.yml --ref <branch>   # debug + unit + R8 + instrumentation
gh run watch                                 # job steps and parsed JUnit totals
```

Four jobs, each printing its own parsed totals so a suite that stopped being
collected is visible rather than passing silently:

| Job | Command | Covers |
| --- | --- | --- |
| Debug | `:app:assembleDebug :app:testDebugUnitTest` | JVM logic, APK packaging |
| Instrumentation | `:app:connectedDebugAndroidTest` | Room migration, insert paths (API 34 emulator) |
| Pre-Release | `:app:assembleRelease` | R8, keep rules, lint-vital |
| Release | same, on a `v*` tag | GitHub release upload |

The pre-release job needs `workflow_dispatch` (or a push to `main`) to run at
all, because it is the only CI path through R8.

What still needs a device: notification controls, permission prompts, crossfade
audio, widget updates, Bluetooth transport.

The release build is worth running for any change near `data/db`,
`data/youtube`, or `playback/`: those are the areas whose keep rules in
`app/proguard-rules.pro` are load-bearing.
