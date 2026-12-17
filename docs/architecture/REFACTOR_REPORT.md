# Refactor report — 2026-12-17

Baseline: `88fbb51cf6a59bc8ce2b20ae8046c73032673f26` (remote main at start).
Scope: feature-first architecture + modular monolith in one Gradle module
`:app`, plus renaming the brand `Locket` to `LocketX` in identifiers, UI
strings and file names. Package names (`com.locket.app`, `com.locket.Locket`),
application ID, signing, API contract, database schema and persisted keys
are unchanged.

## Before / after

| | Before | After |
| --- | --- | --- |
| Kotlin files | 163 (47,736 lines) | 224 (206 main) |
| Largest file | `LocketViewModel.kt` 4,121 | `CameraScreen.kt` 2,726 (single composable) |
| ViewModel | 4,121-line class | 615-line facade + feature extension files + `UploadCoordinator` 618 |
| API client | 3,802-line class | ~210-line transport core + 13 endpoint-group files |
| MainActivity | 1,461 lines incl. root composition | 467 lines + `RootNavigation` 1,230 |
| Packages | `ui/`, `api/`, `model/`, `storage/`, `widget/`, `push/`, `rust/` | `app/`, `core/`, `designsystem/`, `feature/`, `integration/` |

## What moved where

- Phase 1: every file classified into the target structure; package and
  import rewrites; manifest, ProGuard/R8 keeps, `baseline-prof.txt` and
  Rust JNI symbols updated to the new fully qualified names.
- Phase 2: theme, components, motion, Liquid Glass, ambient palette and
  icons gathered in `designsystem/` with identical values; the
  header/navbar sync with the moving Moment palette is untouched.
- Phase 3: caption picker, artwork and renderer concentrated in
  `feature/caption/`; shared caption overlay/upload models live in
  `core/model/` so `core/network`, the Rust bridge and the moment model do
  not depend on a feature. JSON wire format and bitmap cache budget
  unchanged; app and widget share the renderer.
- Phase 4: upload logic extracted from the ViewModel into
  `feature/upload/UploadCoordinator.kt` (journal restore, drain,
  retry/discard, previews, streak recovery). Pending Send snapshot,
  recipients/group/self-only, account isolation, durable journal,
  checkpoint, anti-duplicate-post, retry/reconciliation, server-ack
  spinner and auto-resume behaviour are the original code, moved verbatim.
  No new periodic WorkManager job, polling or service.
- Phase 5: `LocketXApiClient` split into endpoint groups as extension
  functions in `core/network`; shared OkHttp pool, token-refresh
  coordinator and session state stay in the core class. Endpoint, body,
  header, timeout, validation and retry behaviour unchanged; call sites
  unchanged.
- Phase 6: ViewModel decomposed into feature extension files
  (`FeedSync`, `MomentPrefetch`, `ChatSync`, `SocialSync`, `ProfileSync`,
  `StreakSync`, `MomentActivityActions`, `SessionActions`) over one
  authoritative state facade. No new ViewModel, scope, cache, listener or
  request was created.
- Phase 7: camera helpers split (`CameraXSupport`, `Camera2Support`),
  review UI renamed to `MomentReviewSlots`/`MomentReviewComponents`;
  both engines, quality, FPS, encoding and pipeline unchanged.
- Phase 8: root composition extracted to `app/navigation/RootNavigation`;
  `MainActivity` keeps its FQCN, lifecycle, intents, permissions and
  account switching. Tab state, scroll, animation, predictive back and
  gesture arbitration unchanged.
- Phase 9: `SocialBrowseDialogs` split into `GroupsBrowseDialog`,
  `RollcallBrowseDialog`, `GroupMessageBubble`, `SocialJson` (generic
  `JsonObject` helpers split down to `core/common/JsonObjectExtensions`);
  History
  split into `HistoryScreen`, `RewindHistory`, `MemoryCalendar`,
  `PendingMomentPreviews`; Mod Center update logic moved to
  `integration/update/UpdateManager`; widget rendering split into
  `LocketXWidgetUpdater` + `WidgetFrameRenderer`; Room split into
  `LocketXDatabase` / `LocketXEntities` / `LocketXDao` with the same
  schema (version 8, same tables and indices). Shared image requests moved
  to `core/media/PhotoRequests`, the moment video player to
  `feature/moment/MomentVideo`, `SessionManager` to `core/storage`,
  diagnostic redaction to `core/common`, and update download into
  `integration/update/UpdateManager`. A final dependency audit removed 119
  bogus generic-extension imports (`string`/`obj`/`rows`/`now`/`overlay`
  and similar names that matched member functions); after the cleanup
  `core/` has no `feature/` imports.
- Rename: `Locket` → `LocketX` in code, resources, file names, workflow
  and scripts, including the app label and `Theme.LocketX`. Exceptions
  kept deliberately: package names, domains (`locket.camera`,
  `api.locketcamera.com`), Firebase project/bucket names, preference and
  database keys/file names, `LOCKET_*` environment/secret names, the repo
  name/URLs, the Rust crate name `locket-core`/`locket_core`, the upstream
  API spec `docs/api/locket-api.json`, the photobooth catalog data and
  `app/google-services.json`.

## Compatibility risks (consequences of the rename/move)

1. Home-screen widgets must be re-added after updating:
   `LocketWidgetProvider` became
   `com.locket.app.integration.widget.LocketXWidgetProvider`.
2. Persisted WorkManager jobs reference worker class names; jobs saved by
   the old version under old class names will not run. The upload journal
   is authoritative and startup recovery re-enqueues the outbox, so no
   queued moment is lost; transient push/widget jobs may be lost once.
3. The updater artifact is now `LocketX-<version>.apk` everywhere (app
   validation, CI, Pages scripts). Old app versions checking a new
   manifest will reject the new file name; one manual install bridges the
   transition.
4. Photo export folder changed from `Pictures/Locket` to
   `Pictures/LocketX`; old exports stay in the old folder.
5. The literal rename also changed upstream-service references in UI text
   (for example "LocketX Gold", invite text). This follows the instruction
   to rename everything except the package name; revert specific strings
   if that was not intended.
6. Gradle property renamed: `-PlocketXProfileCapture=true`
   (was `locketProfileCapture`).

## Verification (2026-12-17 to 2026-12-18, this VM)

- Baseline `compileDebugKotlin` at `88fbb51c`: PASS (13m06, pre-existing
  deprecation warnings only).
- After refactor `compileDebugKotlin`: PASS, including a final run after
  the dependency/import cleanup.
- Unit tests: 30/30 PASS, run with JUnitCore directly because the Gradle
  test executor crashes on this VM (`resultProcessor` NPE) — the same
  failure occurs on the unmodified baseline, so it is an environment
  issue, not a refactor regression. CI runs `testDebugUnitTest` normally.
- `cargo test --manifest-path rust-core/Cargo.toml --locked`: 32/32 PASS.
- pushDisabled/profile-capture source set compile
  (`-PlocketXProfileCapture=true compileDebugKotlin`): PASS.
- JNI: 11 Kotlin `external fun`s match 11 Rust
  `Java_com_locket_app_core_nativebridge_RustLocketXCore_*` symbols.
- Logic-preservation audit: 39,309 normalized baseline code lines vs
  39,400 current; 160 baseline-only lines, all explained by package-path
  changes, nested-type de-qualification and the new
  RootNavigation/UploadCoordinator wiring. No logic line was lost.
- Declaration inventory: no baseline declaration missing after the move.
- `git diff --check`: clean. Manifest components, Room schema
  (version 8), WorkManager unique-work names/tags and persisted keys
  verified unchanged.
- Release compile + R8 (`compileReleaseKotlin minifyReleaseWithR8`):
  PASS on the final tree (BUILD SUCCESSFUL in 21m38 on this VM).
- Not verified: on-device behaviour (no device in this task). Compile and
  unit tests do not prove runtime behaviour; the consolidated device-test
  list from 1.0.296dev still applies, plus re-adding the widget.

## Unfinished / deliberately left

- Large single-composable files remain: `CameraScreen` (2,726),
  `RollcallBrowseDialog` (1,524), `GroupsBrowseDialog` (1,384),
  `Camera2Backend` (1,240), `RootNavigation` (1,230),
  `MomentReviewSlots` (1,012), `FriendsScreen` (894),
  `LocketXWidgetUpdater` (781). Splitting these further means extracting
  sub-composables, which risks behaviour change for no structural gain;
  left for a separate, device-tested pass.
- `app/di` was not created: there is no DI container to put in it, and
  empty abstractions were explicitly out of scope.
- The ViewModel facade is transitional by design; state ownership is
  already single-source, so further holder extraction is optional.
- Two dependency exceptions remain by design for now:
  `LocketXApplication.instance` is still used as a service locator by a
  few core/designsystem files, and shared appearance state
  (`feature/settings/AppearancePrefs`) is read by the ambient palette,
  widget and push appearance because it also triggers widget refresh.
  Both are documented in `DEPENDENCY_RULES.md`; fixing them needs wiring
  changes, not package moves.

## Bugs found but not fixed (out of scope)

- Pre-existing deprecation/unnecessary-safe-call warnings at baseline
  (unchanged).
- Gradle test executor crash on this VM (also at baseline).
