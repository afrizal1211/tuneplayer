# Changelog

All notable changes to this project. Format follows Keep a Changelog; versioning
is `versionName` in `app/build.gradle.kts`.

## [Unreleased] — after 1.0.17

### Added

- **Search results load more than one page.** `innertubex` is upgraded from
  v0.11.0 to v0.13.2, the first version whose `InnerTube.search()` accepts a
  `continuation` parameter. The token from the response is now carried in
  `YouTubeSearchResults.continuation`, the search screen shows a load-more row
  while one exists, and appended rows are deduplicated by id. Pagination state
  is separate from the playback queue, so loading a page cannot disturb what is
  queued or playing.
- Three parser cases for the continuation token: present in a shelf,
  absent, and nested at an arbitrary depth.

### Notes

- The reported symptom (a search showing one song) was **not reproducible**.
  `search()` parsed up to `MAX_SEARCH_RESULTS` (30) rows and the list rendered
  all of them. The real gap was the missing second page.
- The continuation request itself has not been exercised against a live
  YouTube session; that needs a signed-in device.

## [1.0.17] released

The tagged release at fbc5ca4 contains the audit fixes, Phase 7 UI, and
readiness review. Load-more search is on main after it and is not in this
release.

### Included in 1.0.17

- **Full-screen lyrics view merged.** PR #6 replaces the lyrics bottom sheet
  with a full-screen screen (`ui/screens/LyricsScreen.kt`), adds a blurred
  artwork backdrop and scrim, adds `SyncedLyrics` a `modifier` parameter for the
  weighted content area, and adds `action_back`, `action_next`, and
  `action_previous` to both English and Japanese resources.
- **Mini-player artwork backdrop merged.** PR #7 adds a 256px blurred artwork
  image with a horizontal gradient scrim behind the mini player.
- Both PRs were merged into `main` only after a combined CI run passed. They are
  on `main` at `207d15a` and are **not** in the published v1.0.16 APK.
- Phase 8 added `docs/PHASE8_RELEASE_READINESS.md`: repository validation, the
  eight-item device validation matrix, the static Phase 7 visual review, and
  the release/signing checks. No device observation is claimed in it.
- Two emulator tests close the first two gaps in that matrix: crossfade session
  handoff advances to the next item, and a saved remote queue resolves from
  Room in the saved order. Instrumentation is now 21 tests across 6 classes.
  They do not assert audible quality or a real process death.

Baseline commit `ee7ee06`: 146 tests across 23 suites, green. After the full
change set, CI reports 160 JVM tests in 26 suites and 21 instrumentation tests in
6 classes, all green, plus a successful R8 release build. Exact runs are cited in
`docs/TECHNICAL_AUDIT.md` section 9.

### Security

- **Android Auto Backup no longer carries the app's credentials.**
  `tuneplayer_settings.xml` holds the YouTube session cookie and the Discord
  token, and `allowBackup="true"` had no backup rules, so the platform uploaded
  that file to cloud backup. Added `res/xml/backup_rules.xml`
  (`data-extraction-rules`, API 31+) and `res/xml/backup_rules_legacy.xml`
  (`full-backup-content`, API 30 and below), both excluding the settings file
  from cloud backup and device transfer. Referenced from `AndroidManifest.xml`.
  The values were still plaintext at rest in phase 1; phase 2 encrypted them
  (see below).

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

### Not verified (phase 1)

No device or emulator was available locally. The notification-permission,
permission-prompt, error-banner, and crossfade changes are reasoned from the
Media3 and Android contracts and compile cleanly, but were not observed running.
Phase 2 added an emulator job, which now covers the database layer only.

### Not verified (phase 2)

The API 34 emulator runs the Room tests, so the migration and insert paths are
verified. Still unobserved: the notification-permission prompt, permission
timing, the local-error banner and its skip behaviour, shuffled-queue restore
across a real process death, crossfade after the listener changes, and the
Keystore key-invalidation path on real hardware. The emulator now covers the
crypt/decrypt round-trip and the fallback read; the invalidation branch itself
cannot be triggered on purpose, which is why the fallback is tested by writing
its stored form directly.
Confirm those on a device before tagging a release.


## Phase 2 — roadmap validation

The second pass re-read the source for every open finding before implementing.
It found that three recorded findings were understated, and that phase 1 had
introduced one data-loss bug of its own.

### Security

- **The YouTube cookie and Discord token are now encrypted at rest.** They were
  plaintext in `tuneplayer_settings.xml`; backup rules stopped them leaving the
  device but anything with root or a private-storage backup could read them.
  `CredentialVault` generates an AES-256 key inside the Android Keystore (GCM, no
  padding) and keeps `enc:v1:<iv>:<ciphertext>` in `tuneplayer_credentials.xml`.
  Existing plaintext values keep working through a read fallback and are deleted
  on the first write. If the Keystore rejects the key, the value is stored
  marked as `plain:` and the failure is logged, so a device change cannot
  silently sign the user out and a fallback value can never be mistaken for
  ciphertext. Both files are excluded from cloud backup and device transfer.

### Fixed

- **Signing out left the user signed in.** `clearYouTubeSession()` and
  `clearDiscordToken()` removed the preference keys, but the credentials had
  moved to `CredentialVault` — a separate file — and the getter reads the vault
  first. The encrypted copy therefore survived a sign-out and the next launch
  still had a session. Both now remove the vault entry.
- **A YouTube queue reached the player as a single track.** `pushQueueToPlayer`
  skipped every entry without a cached stream URI and then gave the player a
  start index computed against the filtered list. A search-result queue, a saved
  playlist of YouTube tracks, or a restored queue became one item, and playback
  stopped when it ended. The player now receives the contiguous run of playable
  entries around the current one, and the next remote entry is resolved and
  appended on each transition. `advanceAfterTrackEnded` continues from the queue
  when the player reports `ENDED` with tracks still behind it.
- **Every play and every playlist add reset that song's history.** Both paths
  wrote the track with a plain upsert of `SongEntity.fromTrack`, whose defaults
  are `playTime = 0`, `liked = false`, `inLibrary = false`, `dateAdded = 0`; Room's
  `@Upsert` replaces the row rather than merging. Measured listening time and the
  like flag were therefore cleared on each play, and adding the queue to a
  playlist cleared `inLibrary` for every track in it. Both now go through
  `recordSongMetadata`: insert only when absent, then refresh descriptive columns.
- **A restored queue dropped every YouTube track that was not downloaded.** Ids
  missing from memory now resolve from the `song` table in the saved order.
- **Queue sync scrambled the order.** `mergeSavedQueueOrder` appended ids the
  player did not hold, which is correct only when the player holds a permutation
  (a real shuffle). For a partial player list it moved every remote track behind
  every local one. The saved order is now kept when the player's list is a
  subsequence of it.
- **`song.liked` and `search_history` were written only by the one-shot legacy
  importer**, so Room and prefs drifted. Favourites and committed searches now
  write both. The prefs stores remain the read path.
- **`ThemeController` had four independent flags.** Changing the accent
  invalidated every theme reader and was briefly observable with the old dark
  flag. It now holds one immutable `ThemeState`; `applyFrom()` sets the whole
  persisted configuration in one assignment.

### Performance

- **The 250 ms position poll no longer copies the whole UI state.** Position and
  duration moved into `PlaybackProgress`; the mini player, now-playing sheet, and
  lyrics sheet read it directly, so a tick recomposes those three and nothing
  else. The other ~78 state fields are unchanged.

### Added

- **Instrumentation tests, run on an emulator in CI** (`androidTest` existed
  nowhere before). `MigrationTest` builds the v1 schema from the exported JSON,
  runs `MIGRATION_1_2`, and asserts `liked`/`inLibrary`/`playTime` survive and
  the event index is created. `SongMetadataPreservationTest` pins the upsert rule
  above against an in-memory database. A new CI job boots an API 34 emulator with
  KVM and runs `connectedDebugAndroidTest`.
- Unit tests for `PlaybackProgress` and `ThemeState`, and three more cases in
  `QueueOrderMergeTest` covering subsequence detection, shuffled precedence, and
  next-unresolved lookup.
- `CredentialVaultTest` on the emulator: the Keystore round-trip, the absence of
  the secret in the stored string, the marked fallback, the legacy unmarked read,
  and the sign-out path.
- A CI step that prints parsed instrumentation totals, because a JUnit report
  with an empty suite name looks the same as a suite that never ran.

### Removed

- Sixteen DAO methods with no caller (previous count was nine; a fresh count
  found more). Two are kept because a `@Transaction` body uses them, and `song()`
  because a test reads back through it.

### Behaviour changes worth knowing

- Restoring a queue no longer needs every track to be already resolvable, so a
  YouTube queue survives a process death intact. The first restored track still
  requires a resolve before it plays, as before.
- Auto-advance across a partially resolved queue now continues instead of
  stopping, which also means a queue of unresolvable tracks advances through them
  rather than halting at the first failure.

### CI

- New `Instrumentation Tests` job (API 34 emulator, KVM enabled) printing its own
  parsed totals and uploading reports.

## Phase 3 — the two deferred items

Both were recorded as deliberate deferrals in phase 2, with a trigger. The
triggers fired: the index needs the migration machinery phase 2 built, and the
session fields were the last plaintext pieces of the YouTube session.

### Fixed

- **Deleting a song scanned the whole playlist map.** `playlist_song_map.songId`
  is a child column of a foreign key with `ON DELETE CASCADE` and had no index.
  Now indexed, which needs schema v3: `MIGRATION_2_3` creates the index for
  existing installs and `MigrationTest` covers the upgrade from v2 with a
  playlist row seeded. Users upgrading from 1.0.14 take both migrations in
  sequence; no data is rewritten.
- **The YouTube data-sync id and auth-user index sat in plain settings** while
  the cookie they belong to was encrypted. Both moved into `CredentialVault` and
  are cleared on sign-out.

### Removed

- **The `format` and `lyrics` Room tables.** Neither was ever written or read:
  lyrics live in `LyricsCache`, which is read synchronously on the track-change
  path, and stream format details come from the player's `Tracks` callback
  without being cached. `MIGRATION_3_4` drops both, schema v4. This settles the
  "finish or abandon the Room lyrics path" question in favour of abandon.

### Added

- The debug job uploads the exported Room schema as `room-schemas`.
  `MigrationTestHelper` reads it from the test APK, so a new schema version has
  to be committed before the test can open it — the first run of the v3 test
  failed with `Missing file: .../3.json` for exactly that reason.

## Phase 3.1 — drop the unused tables

- Schema v4 removes `format` and `lyrics`. Users upgrading from 1.0.14 run three
  migrations in sequence (1→2, 2→3, 3→4); none rewrites song, playlist, or play
  history, and the migration test seeds rows in both dropped tables so the drop
  is proven safe with data present.

## Phase 3.2 — likes and history read from Room

### Fixed

- **Likes lived only in a preferences string set.** A prefs wipe lost every like,
  and SQL could not join favourites with songs. `song.liked` is now the
  authority. The toggle updates the in-memory set so the heart redraws
  immediately, writes the row, and reverts if the write fails. The old set is
  imported once and cleared.
- **The Liked tab lost any track that was not on screen.** It was built by
  filtering `localTracks + searchResults + downloadedTracks`, so a liked YouTube
  track from a previous session was simply absent. Now resolved from Room.
- **History dropped most of itself.** `refreshHistoryTracks` resolved the
  recent-play ids against the same in-memory lists, so a real history of YouTube
  tracks came back nearly empty. Resolves memory-first, then Room.

### Added

- `FavoritesInRoomTest` (4 cases): the read path, unlike, liking without
  resetting `playTime`, and the placeholder import for an id with no metadata.

## Phase 3.3 — the playback engine gets an end-to-end check

### Added

- **`PlaybackServiceSmokeTest`.** Starts the real `PlaybackService`, connects a
  real `MediaController`, and plays a WAV generated in the test. Asserts the
  player reports playing, then paused, and that a two-item queue advances on
  `seekToNextMediaItem`. Every previous claim about the service was reasoned from
  the Media3 contract; this is the first that is observed.
- Instrumentation is now 19 tests across 5 classes.

### Not covered, still reasoned

The crossfade handoff (two decoders and real timing), audio focus loss taken by
another app, Bluetooth transport, and the notification's buttons. These need a
real audio route.

## Phase 3.4 — CI retries plugin resolution, and only that

### CI

- **`gradle-retry.sh` wraps every Gradle step.** Four runs on this branch failed
  at configuration with `UnknownPluginException` for the Compose compiler
  plugin, before any compilation, and passed on rerun of the same commit. The
  script retries up to three times and only when that exception appears; a
  compile error or a failing test exits on the first attempt, so real
  flakiness is not retried away.
- **Retries refresh dependencies.** The first version of the wrapper retried
  plainly, and one run failed all three attempts — the first in 19s, the next
  two in 3s, too fast to have reached the network. Gradle had cached the failed
  plugin lookup, so the retries answered from that cache. Retries now pass
  `--refresh-dependencies`; the first attempt does not, so normal builds keep the
  cache.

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
