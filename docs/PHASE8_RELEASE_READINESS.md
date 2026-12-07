# TunePlayer — Phase 8: Release Readiness & Device Validation

Date: 2026-12-07
Baseline: `main` at `207d15a`, working tree clean at handoff.
Published release: `v1.0.16` at `ff7a624`.
No physical device was available. Emulator and static source checks only.

## 1. Repository validation (Phase A)

Checked directly against the remote, not from the handoff:

| Item | Result |
| --- | --- |
| Local branch / HEAD | `merge-phase7` / `207d15a`, tree clean |
| Remote `main` | `207d15a` — same commit |
| Tags | `v1.0.16` → `ff7a624`, then `v1.0.15` → `1fdcd54`, `v1.0.14` → `ee7ee06` |
| Latest release | `v1.0.16`, published 2026-12-06T15:52:22Z, asset `app-release.apk` 4,348,077 bytes |
| Open PRs | none |
| Recent `main` runs | 47672383302, 47669831511, 47662937669 — all success |

Phase 7 is on `main`, not in `v1.0.16`:

| File | `main` | `v1.0.16` |
| --- | --- | --- |
| `ui/screens/LyricsScreen.kt` | present | absent |
| `ui/components/MiniPlayer.kt` | new blob `54f08a7` | old blob `c2b60dd` |
| `ui/TunePlayerScreen.kt` | new blob `28cfc90` | old blob `795bed1` |
| `ui/components/SyncedLyrics.kt` | changed | old version |
| `values/strings.xml`, `values-ja/strings.xml` | 3 added strings | absent |

Six files differ between `v1.0.16` and `main`; all six are the Phase 7 change.

CI workflow (`.github/workflows/android.yml`) jobs and required checks:

| Job | Command | Required check |
| --- | --- | --- |
| `build` | `assembleDebug`, `testDebugUnitTest` | APK builds; 160 JVM tests pass |
| `instrumentation` | `connectedDebugAndroidTest` on API 34 emulator | Room, credential, and playback smoke tests pass |
| `prerelease` | `assembleRelease` | R8 and lint-vital pass |
| `release` | `assembleRelease`, `softprops/action-gh-release@v1` | only on `v*` tags; publishes APK |

Triggers: pushes to `main`/`dev`, `v*` tags, PRs, and `workflow_dispatch`.
A plain branch push does **not** run the workflow; a manual dispatch is required
to verify a branch before tagging.

Documentation inconsistencies found and corrected in this phase:

- `CHANGELOG.md` listed Phase 3.4 before Phase 3.3, and had no entry for
  v1.0.16 or for the Phase 7 UI changes after it.
- `IMPROVEMENT_ROADMAP.md` had no record that PRs #6/#7 merged.
- `tuneplayer_progress.txt` was accurate about the merge order; no change.

## 2. Playback and Android integration validation (Phase B)

All rows below are **source inspection** unless explicitly marked as emulator.
No physical-device observation was made for any row.

| # | Area | Source | Expected behaviour | Test procedure | Expected result | Possible regression | Automation / device |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 1 | Crossfade handoff | `playback/PlaybackService.kt` (`scheduleCrossfade`, `prepareSecondaryPlayer`, `startCrossfade`, `finishCrossfade`, `applyCrossfadeVolumes`); `playback/smart/TransitionPlanner.kt` | Secondary player prepared ~2s ahead, cued, volume-ramped; handoff seeks primary to the secondary's live position; secondary released; session player stays authoritative | Play two tracks with crossfade on and automix off/on; listen for a continuous blend with no dip or double start | Smooth equal-power blend; only one audible track at the end; queue position correct | Double audio, silence gap, wrong track index, leaked secondary player | Automated audio assertion is impractical on an emulator; add an emulator test that asserts item transition and `secondaryPlayer == null` after handoff, but audible quality needs a device |
| 2 | Audio focus loss/recovery | `PlaybackService.onCreate` — `setAudioAttributes(..., true)` and `setHandleAudioBecomingNoisy(true)` on both players | Media3 ducks/pauses on transient focus loss; headset unplug pauses playback; focus regained resumes according to app policy | Start playback, make another app take focus, unplug headset, return focus | Pause/duck with no crash; no two players playing at once | Both players keep playing; focus never returns; crossfade job survives focus loss | Physical device with a second audio app and a headset; not automatable reliably |
| 3 | Bluetooth controls | `MediaSessionService`, `MediaSession.Builder`, `PlaybackService.onGetSession` | BT play/pause/next/previous reach the session and update `uiState` | Pair a BT device/headset; use its controls while music plays | Correct track/state in UI and notification | Controls act on stale item; no session after service restart | Physical BT device required; session callbacks are partly automatable with a `MediaController` |
| 4 | Notification controls | `PlaybackService` media session; `SettingsStore.postNotifications` request on first playback; `MainActivity` deep-link intent | Notification appears with transport buttons; buttons work on lock screen; tap opens app | Fresh install on Android 13+, first play, then lock/unlock and use buttons | Prompt shown once; notification and controls respond | Missing permission suppresses notification; stale PendingIntent opens wrong tab | Emulator can assert notification presence and permission state; lock-screen behaviour needs a device |
| 5 | Keystore key invalidation | `data/prefs/CredentialVault.kt` (`secretKey`, `decrypt`, `PLAINTEXT_PREFIX`) | If the Keystore key is rejected/invalidated, write falls back to `plain:` and logs; existing ciphertext that cannot decrypt returns null rather than crashing | Force key invalidation (device change/strongbox change) then sign in again | User can sign in; no crash; old undecryptable value is ignored | Silent logout; unreadable ciphertext treated as a credential; plaintext fallback parsed as ciphertext | Emulator already covers encrypt/decrypt and the marked fallback (`CredentialVaultTest`); invalidation itself needs a device or targeted key-alias deletion test |
| 6 | Queue restore after process death | `ui/viewmodel/QueueController.kt` (`maybeRestoreQueue`, `pushQueueToPlayer`, `prefetchNextQueueEntry`); `QueueStore` | Saved ids resolve from memory then Room; order preserved; current index/position restored; unresolved remote entries resolve one ahead | Queue 20 YouTube tracks, kill process, relaunch | All 20 ids present in order; current track and position restored | Partial queue; wrong index; player list shorter than UI with no next resolve | Emulator can automate with `am kill` + relaunch; not currently covered by instrumentation |
| 7 | Remote stream re-resolution | `playback/PlaybackErrorHandler.kt`; `data/youtube/YouTubeMusicRepository.kt` (`resolveAudio`, `probeStream`); `StreamHeaderDataSource.kt` | On 403 the current item is re-resolved once in place at the same position; after 2 failures it skips | Play a queued YouTube track, wait for URL expiry mid-track | Playback continues on the same track at the same position | Queue stalls; headers lost so re-resolved URL gets 403; duplicate media items | Needs live network and a real YouTube session; physical device or network-backed emulator |
| 8 | Service lifecycle / cleanup | `PlaybackService.onCreate`, `onDestroy`, `cancelCrossfade`, `releaseSecondaryPlayer`, `scope.cancel`, `AudioEffects.release` | On destroy: listeners unregistered, jobs cancelled, both players released, media session released | Start service, play, remove/swap UI and observe process; repeat several times | No audio after destroy; no leaked player or effects; no crash on re-create | Secondary player leak; coroutine continues after destroy; stale effect chain | Partly automated by the playback smoke test (controller release); full service teardown needs an emulator lifecycle test |

Two of these were implemented on the release-prep branch:

- `PlaybackServiceSmokeTest.crossfadeEnabledStillAdvancesQueue` enables a 1s
  crossfade and asserts the session advances from the first generated track to
  the second. It checks the session-level handoff, not audible blend quality or
  decoder cleanup.
- `QueueRestoreTest.restoresRemoteQueueFromRoomInSavedOrder` seeds `QueueStore`
  ids and matching `song` rows, creates a fresh ViewModel, and asserts the saved
  order, current track and index. It does not kill a process: a real process
  death remains unverified.

Still not automated: audible crossfade quality, secondary-player cleanup
assertion, audio focus, Bluetooth, lock-screen notification controls, keystore
invalidation, live stream expiry, and a true `am kill` restore.

## 3. Phase 7 visual review (Phase C)

Static review only. No screenshot or device observation was made.

### Lyrics screen (`ui/screens/LyricsScreen.kt`)

- **Artwork / fallback.** Backdrop loads through Coil with `.size(512)`, cropped
  and blurred 52dp. If `artworkUri` is null the backdrop is omitted and the
  scrim remains over the theme surface, so no broken-image state is possible.
  The small track artwork uses `Artwork()`, which draws a `MusicNote` icon on
  `surfaceVariant` when there is no URI — a working fallback.
- **Blur / memory.** Requesting 512px bounds the source bitmap; the blur is a
  RenderEffect on modern Android. It is one full-screen image, not per-line.
  52dp full-screen blur is a plausible GPU cost but no profiling evidence was
  collected, so no change is justified.
- **Scrim.** Vertical gradient from `surface` alpha 0.88 → 0.62 → 0.96. It uses
  theme colours, so it adapts to light/dark. At the 0.62 midpoint a bright
  artwork may reduce contrast for `onSurfaceVariant` text; device check needed.
- **States.** Loading shows a spinner; `track == null` shows `EmptyState`;
  synced, plain, no-local-lyrics, and no-lyrics branches are all explicit.
  Fetch failure leaves `lyrics == null`, so it falls to the no-lyrics message
  rather than an error banner — acceptable, but not an explicit error state.
- **Accessibility.** Icon buttons have content descriptions; the decorative
  `AsyncImage` correctly uses `contentDescription = null`. Text contrast over
  artwork is unverified.
- **Layout.** `Column(fillMaxSize)` with a weighted lyrics area should adapt to
  screen size. Status-bar insets are not applied here; whether the view sits
  inside the Scaffold content area or under system bars needs a device look.
- **Recomposition.** `LyricsScreen` takes `positionMs`, so it recomposes on the
  250 ms tick. Coil caching and modifier equality should keep the backdrop
  stable, but this is an unmeasured risk, not a proven regression.

### Mini player (`ui/components/MiniPlayer.kt`)

- **Artwork / fallback.** Same pattern with `.size(256)`, crop, 28dp blur; no
  backdrop when URI is null. No broken-image state.
- **Scrim.** Horizontal gradient `0.7 → 0.92 → 0.7` alpha over `surface`;
  bounds are reasonable for short title/artist text, but contrast over very
  light artwork at the edges needs a device check.
- **Recomposition.** Also receives `positionMs` every 250 ms; the blurred
  `AsyncImage` is in the same recomposition scope. No profiling evidence; no
  change made.
- **Theme.** Colours come from `MaterialTheme.colorScheme`; both themes should
  work, but no visual confirmation exists.

No UI was redesigned in this phase.

## 4. Release preparation (Phase D)

- Recommend `versionName = 1.0.17`. The next tag would be `v1.0.17`.
- `versionCode` comes from `git rev-list --count HEAD`. `v1.0.16` had `143`;
  `main` (`207d15a`) has `147`. Every commit on the release-prep branch raises
  it by one, so the exact value is read from the built artifact rather than
  written here. The prerelease APK from the final run verifies as
  `versionName=1.0.17` with a versionCode equal to that commit count. Only CI
  with `fetch-depth: 0` reports this correctly.
- Signing: four `TUNEPLAYER_*` secrets exist. Both current `main` prerelease APK
  and published v1.0.16/v1.0.15 APKs verify with the same signer
  (`CN=Afrizal, OU=Dev, O=TunePlayer`, SHA-256
  `7828c095135c512bf1b6c36079e5c5c6a438bf20f67a1b2041f11ad86426e32c`).
  Release signing is therefore configured correctly.
- No tag and no release were created in this phase.

## 5. Performance and technical debt (Phase E)

No change to UI state structure or navigation. No profiling evidence exists for
the 78-field state or the blurred backdrops; splitting either would be a
stylistic change, not a measured fix.

Deferred to owner decision: R-7 folder browsing/incremental MediaStore scan,
and R-8 `LICENSE`.

## 6. Unverified

No physical device was used. Unverified: crossfade audio quality, audio focus,
Bluetooth transport, notification buttons on a lock screen, Keystore key
invalidation, queue restore across a real process death, live YouTube URL
expiry, and the visual contrast/insets of the Phase 7 UI. Emulator runs verify
compilation, logic, database migrations, credential round-trip, a real playback
path, the crossfade session handoff, and remote queue id resolution — not these
items.

## 7. CI verification for this phase

| Run | Head | Result |
| --- | --- | --- |
| 47749688106 / 47749770644 | `283a5a8` | instrumentation failed to compile: `onCleared()` is protected on `AndroidViewModel` |
| 47751301704 | `96c78c2` | debug `tests=160 failures=0 errors=0 skipped=0 suites=26`; instrumentation `tests=21 failures=0 errors=0 skipped=0 classes=6` |
| 47751333805 | `96c78c2` | same debug and instrumentation results; pre-release `assembleRelease` success through R8; release job skipped because no tag was pushed |
| 47752811884 / 47752841042 | `af775b5` | debug and instrumentation green, instrumentation `tests=21 failures=0 errors=0 skipped=0 classes=6`; pre-release R8 success; APK `versionName=1.0.17` |

The compile failure is recorded because it is the reason the fix exists. No
plugin-resolution retry occurred in any of these runs.
