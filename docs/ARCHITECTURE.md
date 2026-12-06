# TunePlayer — Architecture

How the app is put together today, in the shape the code already uses. Nothing
here is a proposal; proposals live in `IMPROVEMENT_ROADMAP.md`.

## 1. Layers

TunePlayer is a single-activity Compose app with three real layers and a thin
fourth:

```
+---------------------------------------------------------------+
|  UI            Compose screens, one Activity                   |
|                ui/TunePlayerScreen.kt, ui/screens/*,           |
|                ui/components/*, ui/theme/*                     |
+---------------------------------------------------------------+
|  State         TunePlayerViewModel + extension-function mixins |
|                TunePlayerUiState (78 fields) + PlaybackProgress|
|                ui/TunePlayerViewModel.kt, ui/viewmodel/*        |
+---------------------------------------------------------------+
|  Session       MediaController client -> PlaybackService        |
|                ui/MediaController in the VM, service in playback/|
+---------------------------------------------------------------+
|  Data          repositories, Room, SharedPreferences            |
|                data/**                                          |
+---------------------------------------------------------------+
```

The UI talks to exactly one object: `TunePlayerViewModel`. It never touches a
repository, a DAO, or the player directly.

## 2. Composition root

There is no DI framework. `TunePlayerApp` is the container:

```kotlin
class TunePlayerApp : Application() {
    val settingsStore by lazy { SettingsStore(this) }
    val youTubeMusicRepository by lazy { YouTubeMusicRepository().also { /* apply saved session */ } }
    val offlineDownloadManager by lazy { OfflineDownloadManager(this, youTubeMusicRepository) }
    val database by lazy { TunePlayerDatabase.get(this) }
    // ... favorites, playlists, stats, queue, lyrics cache, Discord client
    val playbackErrorMessage = MutableStateFlow<String?>(null)
}
```

Two consequences worth knowing:

- Construction is lazy, so a crash inside a `by lazy` initializer surfaces at
  first *use*, not at startup.
- Repositories that wrap `Context` hold the `Application`, never an `Activity`.

## 3. State ownership

`TunePlayerViewModel` owns one immutable snapshot:

```
TunePlayerUiState
  library        localTracks, visibleLocalTracks, librarySort, grouping, gridLayout
  search         searchResults, searchSuggestions, searchFilter, searchHistory
  youtube        homeRecommendations, detailTracks, audioInfo
  playback       playbackQueue, queueIndex, currentTrack,
                 isPlaying, isBuffering, repeatMode, isShuffleEnabled, playbackSpeed
  lyrics         lyrics, syncedLyrics, activeLyricIndex, activeWordIndex, offset
  library meta   playlists, playlistTrackIds, songsById, historyTracks, favoriteIds
  stats          stats (totalPlays, distinctTracks, listenedMs, topTracks)
  settings       theme, equalizer*, haptics, crossfade*, discord*, youtube*
  transient      error, isLoading*, showPlayer, sleepTimer
```

It is a Compose `mutableStateOf` field, **not** a `StateFlow`. Reads inside
composition are tracked automatically; there is no lifecycle-aware collection and
no `collectAsState`.

Updates are copy-on-write:

```kotlin
uiState = uiState.copy(currentTrack = track)
```

That is correct but coarse: assigning a new state object makes Compose re-check
every composable that read any part of it.

Playback position and duration are therefore **not** in this object. They live
in `ui/PlaybackProgress.kt`, two `mutableLongStateOf` properties on the
ViewModel. The position poll writes them four times a second, and only the mini
player, now-playing sheet, and lyrics sheet read them, so a tick recomposes
those three and nothing else.

The rule for new state: put it in `TunePlayerUiState` unless it changes faster
than the user can perceive. Anything polled belongs in its own holder.

### 3.1 The mixin pattern

The 78-field state would otherwise sit in one 3,000-line class. Instead the
class body holds only fields, and behaviour is added as internal extension
functions grouped by concern:

| File | Responsibility |
| --- | --- |
| `ui/viewmodel/PlaybackController.kt` | play, resolve, seek, speed, shuffle, repeat, history writes |
| `ui/viewmodel/QueueController.kt` | queue mutation, persistence, restore |
| `ui/viewmodel/LibrarySearchController.kt` | local load, sort, filter, YouTube search |
| `ui/viewmodel/PlaylistController.kt` | playlists, listening stats |
| `ui/viewmodel/LyricsController.kt` | lyrics fetch, cache, offset, prefetch |
| `ui/viewmodel/SettingsController.kt` | settings write-through, session apply |
| `ui/viewmodel/SleepTimerController.kt` | sleep timer |
| `ui/viewmodel/DiscordController.kt` | presence publishing |

This is a working workaround, not a design: the fields are `internal` precisely
so the extensions can see them, and every extension has full access to every
field.

## 4. Playback: two players, one session

```
        MediaController (client, in VM scope)
                   |
                   |  Media3 session IPC
                   v
+--------------------------------------------------+
|  PlaybackService : MediaSessionService           |
|                                                  |
|   mediaSession --- owns ---> primary ExoPlayer    |
|                                   ^              |
|                                   | handoff      |
|                            secondary ExoPlayer    |
|                                                  |
|   coroutines: scheduleCrossfade, warmTempoCache  |
|   PlaybackErrorHandler: re-resolve / skip        |
+--------------------------------------------------+
                     |
              AudioEffects (EQ/BassBoost/Virtualizer) on the session id
```

Why two players: a crossfade needs two decoders outputting at once. The
secondary is created just before the blend, cued to the planned entry point, and
released on handoff. `TransitionPlanner` decides whether a blend is possible at
all and what kind. Phase 2 did not change this design; nothing in the queue,
progress, or persistence work touches the crossfade path.

### 4.1 The player holds part of the queue, by design

ExoPlayer can only hold items whose stream URI is already known. A YouTube track
has no URI until it is resolved, and resolving a 40-track queue up front would
cost 40 network round trips before the first note.

So the player holds a **contiguous run** of playable entries around the current
one, and `prefetchNextQueueEntry()` resolves and appends the entry after the
current one on every track start and transition. `uiState.playbackQueue` always
holds the full queue.

```
playbackQueue   [yt:a] [yt:b] [yt:c] [yt:d]        (uiState, full)
player items     [a]  ->  [a][b] ->  [b][c] ...    (resolved one ahead)
```

Consequences a reader must know:

- Player indices do **not** address the queue. Always map by media id
  (`syncQueueIndexFromPlayer`, `playerIndexOf`). This was already true with
  shuffle on; it is now true always.
- `Player.STATE_ENDED` can mean "end of the resolved run", not "end of the
  queue". `advanceAfterTrackEnded()` continues from the queue when tracks
  remain behind it.
- Deleting or moving an item uses media-id lookup and tolerates the item not
  being in the player yet (`moveInQueue`, `removePlayerItemForQueueIndex`).
- The saved queue is written from the player's real order only when the player
  holds a permutation of it, which is what a real shuffle produces.
  Otherwise the saved order is kept, because the player's list is a subsequence
  and reordering to it would move unresolved tracks to the end.

The service, not the ViewModel, owns audio effects. This is deliberate and
documented in `PlaybackService.kt`: the session outlives the Activity, so effect
state must too.

## 5. Data layer

```
        UI / ViewModel
              |
   +----------+-----------+--------------+-------------+
   v                      v              v             v
YouTubeMusicRepository  LocalMusicRepository  OfflineDownloadManager  Room DAO
   |                      |                      |                    |
 InnerTube clients     MediaStore             app-private files    6 tables
   |                      |                      |
 innertubex             ContentResolver        Ktor + OkHttp
```

### 5.1 Track identity

`Track.id` is the join key for everything:

- Local: `"local:$mediaStoreId"`
- YouTube: the raw `videoId`
- Downloaded: the YouTube id, with `mediaUri` pointing at the local file

`SongEntity.id` uses the same value, which is what lets a playlist store ids and
resolve them later.

### 5.2 Room schema (v4)

```
song(id PK, title, artist, album, durationMs, artworkUri, mediaUri,
     videoId, isLocal, isVideo, liked, inLibrary, dateAdded, playTime)
playlist(id PK, name, createdAt, position)
playlist_song_map(rowId PK, playlistId FK->playlist, songId FK->song, position)
                                    idx(playlistId), idx(songId)
play_count(songId, year, month) PK composite, count
event(id PK, songId FK->song, timestamp, playTime)   idx(songId), idx(timestamp)
search_history(id PK, query, timestamp)
```

The `format` and `lyrics` tables were dropped in v4. Neither was ever written:
lyrics live in `LyricsCache` (a preferences file, read synchronously when the
track changes), and stream format details come from the player's `Tracks`
callback without being cached.

Both `playlist_song_map` foreign keys are indexed since v3. The `songId` one
matters: it cascades on delete, so an unindexed child column meant a full scan
of the map for every deleted song.

Migrations live in `TunePlayerDatabase` (`MIGRATION_1_2`, `MIGRATION_2_3`,
`MIGRATION_3_4`) and
each has a case in `MigrationTest`, which opens the old schema from the exported
JSON and validates the upgraded one. Room writes the export under
`app/schemas/`; it can only be produced by KSP, so CI uploads it as
`room-schemas` and the file is committed with the change.

### 5.2.1 Two write rules

1. **Never upsert a `SongEntity` built from `Track`.** `fromTrack` carries
   defaults (`playTime = 0`, `liked = false`, `inLibrary = false`,
   `dateAdded = 0`), and a plain `@Upsert` replaces the row, so it erases the
   user's history. Use `recordSongMetadata` (`data/db/SongRows.kt`): insert when
   absent, then refresh descriptive columns only.
2. **Likes and search history live in Room.** `song.liked` and `search_history`
   are the authority (`setLikeFlag`, `likedSongIds`, `recentSearchQueries`).
   The prefs copies are migration seeds: read once, imported, cleared. Do not
   add a prefs writer for either; a new write site goes through the DAO.

### 5.3 SharedPreferences

Six files, each wrapped by a typed store class (`SettingsStore`, `FavoriteStore`,
`QueueStore`, `PlaylistStore`, `PlayStatsStore`, `CredentialVault`). The wrapper
pattern means key strings never leak into UI code.

`CredentialVault` is the odd one: it holds the YouTube cookie and the Discord
token in `tuneplayer_credentials.xml`, encrypted with an AES key generated inside
the Android Keystore (GCM, no padding, random IV per write, stored as
`enc:v1:<iv>:<ciphertext>`, or `plain:<value>` when the Keystore rejected the
write, so a value that happens to begin with the encryption marker is never
parsed as ciphertext). The key never leaves the Keystore, so the file is
useless off-device.

`SettingsStore.youtubeCookie` and `.discordToken` read the vault first and fall
back to the old plaintext key; the first write deletes the plaintext copy. If the
Keystore rejects the key — a hardware-backed key can be invalidated by a device
change — the value is stored as before and the failure is logged, because losing
the credential would log the user out with no explanation.

## 6. Threading

| Work | Dispatcher |
| --- | --- |
| MediaStore query | `Dispatchers.IO` via `withContext` |
| Room reads and writes | `suspend` DAO methods, called from `viewModelScope` |
| YouTube network | Ktor `HttpClient` on `viewModelScope` |
| Downloads | `OfflineDownloadManager`'s own `SupervisorJob` scope |
| Position polling | `viewModelScope`, 250 ms tick |
| Crossfade scheduling | service's `SupervisorJob + Dispatchers.Main` |

There is no `Dispatchers.Default` pool usage and no custom `CoroutineScope` in
the UI beyond `viewModelScope`. `runBlocking` was removed from the stats path in
this working tree; before that, three DAO calls ran on the main thread during
composition.

## 7. Navigation

Hand-rolled, not Navigation-Compose:

```
var backStackRoutes by rememberSaveable { mutableStateOf(listOf(initialRoute)) }
val currentRoute = backStackRoutes.lastOrNull()
fun navigateTo(route: String) { if (route != currentRoute) backStackRoutes += route }
BackHandler(enabled = backStackRoutes.size > 1) { backStackRoutes = backStackRoutes.dropLast(1) }
```

Destinations are sealed `Screens` objects for the ten fixed tabs, plus
string-encoded detail routes:

- `artist:<browseId>`
- `album:<browseId>`
- `category:<browseId>`

The upside is that the whole back stack is one `List<String>` and therefore
trivially saved and restored. The cost is that nothing in the graph is typed, and
there is no result-passing mechanism beyond the shared ViewModel.

## 8. Services, receivers, entry points

| Component | Role |
| --- | --- |
| `MainActivity` | Only Activity. Parses `EXTRA_OPEN_TAB` from shortcuts and widget taps; applies the persisted theme in one `ThemeController.applyFrom()` before `setContent` |
| `PlaybackService` | `MediaSessionService`, `foregroundServiceType="mediaPlayback"` |
| `NowPlayingWidget` | `AppWidgetProvider`; reads a prefs mirror, opens the Activity on tap |
| `shortcuts.xml` | Launcher long-press shortcuts to YouTube / Queue / Liked |

The widget does not bind to the media session. `NowPlayingWidget.publish()` is
called by the ViewModel and writes title, artist, and playing state into
`tuneplayer_now_playing`, which the widget reads on update. That keeps the
widget cheap at the cost of being one write behind.

## 9. Deliberate constraints

These are load-bearing decisions in the current design:

- **Media3 only.** No alternative player, no custom audio pipeline.
- **InnerTube via `innertubex`.** No web-view scraping, no third-party API keys.
- **One module.** No feature modules; package boundaries are enforced by review.
- **Room for structured data, prefs for scalars.** Migrating either direction is
  out of scope until a concrete need appears. The one exception is credentials,
  which are neither: they are encrypted blobs behind `CredentialVault`.
- **Two players for crossfade.** Replacing them would mean losing a gapless
  blend that `TransitionPlanner` already tunes. Phase 2 added regression tests
  around the queue handoff rather than touching the players.
- **No DI framework.** `TunePlayerApp` stays the container unless the object
  graph grows past what a reader can hold in mind.

## 10. Where a change usually belongs

| Change | Touch |
| --- | --- |
| New screen | `ui/screens/`, add to `Screens`, wire in `TunePlayerScreen` `when` |
| New playback rule | `ui/viewmodel/PlaybackController.kt`, or `playback/` if the service owns it |
| New persisted field | `data/prefs/*Store`, then mirror into `TunePlayerUiState` |
| New frequently-changing value (a poll, a timer) | Its own holder like `ui/PlaybackProgress.kt`, not `TunePlayerUiState` |
| New credential | `CredentialVault`, never a plain prefs key |
| New song-touching write | `data/db/SongRows.kt`; never upsert `fromTrack` |
| New query | `data/db/DatabaseDao.kt`; bump the DB version if the schema moves |
| New YouTube endpoint | `data/youtube/YouTubeMusicRepository.kt`; keep parsing out of UI |
| New transition style | `playback/smart/TransitionPlanner.kt`, with a unit test |
