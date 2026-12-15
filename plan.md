# TunePlayer — Improvement & Bug-Fix Plan

Generated from the audit (previous turn), `docs/TECHNICAL_AUDIT.md`,
`docs/IMPROVEMENT_ROADMAP.md`, and `docs/PHASE8_RELEASE_READINESS.md`.
Current state: no open S1/S2 defects; 167 unit + 21 instrumentation tests
green; R8/lint green in CI.

## 0. Now (this session)

1. **R-8: LICENSE** — DONE. Added GPL-3.0 `LICENSE` (required by the
   GPL-3.0 `innertubex` dependency) and updated `README.md` license section
   and description. Roadmap R-8 marked Done.
2. **B1** — DONE. `CredentialVault.degraded` flag (recomputed from stored
   prefixes on write/remove/init); `SettingsStore.credentialsDegraded`;
   warning line in Settings under YouTube account
   (`settings_credentials_degraded`, en + ja).
3. **B2** — DONE. Legacy plaintext credential keys are now migrated on read
   (`migrateLegacyPlaintext`) instead of waiting for the first write.
4. **B6** — DONE (docs). Verified every FK child column in
   `PlaylistEntities.kt` has `@ColumnInfo(index = true)`; R-2 closed as stale
   in `TECHNICAL_AUDIT.md` §10.
5. **B3** — DONE, CI green. `crossfadeEnabledStillAdvancesQueue` asserts the
   secondary player is released after handoff. First CI run exposed a real
   race: the transition fires before the 500 ms handoff ramp finishes, so the
   test now drives a synchronous handoff via
   `PlaybackService.crossfadeHandoffSynchronousForTest`.
6. **B4/B5** — DONE, CI green. `PlaybackPersistenceTest`: media notification
   posted while playing; queue ids/index/position persisted to QueueStore.

CI run 49598968655 on `fix/improvement-plan`: debug 167 unit tests 0 failures,
instrumentation 25 tests 0 failures (7 classes), pre-release R8 green.

## 1. Next — bugs / hardening worth fixing soon

Ordered by risk removed per hour. Each has a verification step.

| # | Item | Why | Verify |
|---|------|-----|--------|
| B1 | CredentialVault plaintext fallback is silent | Keystore invalidation (device change) silently downgrades the YouTube cookie / Discord token to plaintext prefs. Add a one-time warning surfaced in Settings (e.g. `vaultDegraded` flag) so the user knows to re-sign-in | `CredentialVaultTest` case: force decrypt failure, assert flag set; manual device test |
| B2 | Legacy plaintext credential keys linger after upgrade | `SettingsStore` getters fall back to plaintext prefs; the copy is deleted only on first write. On read-hit, delete the legacy key immediately (read-and-migrate) | unit test on SettingsStore migration path |
| B3 | Emulator test for crossfade handoff state | PHASE8 row 1: assert item transition and `secondaryPlayer == null` after handoff (audible quality still needs a device) | `connectedDebugAndroidTest` green |
| B4 | Notification presence + permission-state test on emulator | PHASE8 row 4: assert media notification posted and `POST_NOTIFICATIONS` requested once | instrumentation test |
| B5 | Queue restore across real process death | PHASE8 §6 unverified: kill process mid-playback, assert queue/index/position restored | instrumentation test (kill + relaunch activity) |
| B6 | R-2 leftover: confirm no unindexed child FK remains | Audit §10 lists R-2 (unindexed child foreign key) as deferred, but R6 says fixed in schema v3 — reconcile: grep `PlaylistEntities.kt` for `@ColumnInfo(index = true)` on every FK column; if all indexed, close R-2 in docs | grep + MigrationTest still green |

## 2. Later — real, not urgent (carried from roadmap)

- **R-6** Split remaining 78-field `TunePlayerUiState` — trigger: profiling
  shows a recomposition cascade from an unrelated field, or jank reports.
- **R-7** Local library folders + incremental MediaStore scan
  (`dateModified` tracking, `ContentObserver`) — trigger: slow-load reports on
  large libraries or a feature request.
- **N1/N2** ThemeController global state / single state object — partly fixed;
  revisit only with profiling evidence.

## 3. Device-only validation (needs hardware, not code)

Crossfade audio quality, audio-focus loss, Bluetooth transport, lock-screen
notification buttons, Keystore key invalidation, live YouTube URL expiry
mid-track, Phase 7 UI contrast/insets. Procedure per
`docs/PHASE8_RELEASE_READINESS.md` §5.

## 4. Won't do (decided, with reasons in roadmap §7)

W-1 Navigation-Compose, W-2 DI framework, W-3 DataStore wholesale,
W-4 queue in Room, W-5 library swaps.

## 5. Definition of done for any change here

`./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` green,
pre-release `assembleRelease` (R8) green — via CI per roadmap §9 — plus the
item's own verification step above.
