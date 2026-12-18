# AGENT.md — LocketX Android development rules

Repository: [ngocminhvn/locket-app](https://github.com/ngocminhvn/locket-app)

This is the authoritative guide for AI coding agents and developers working on this repository. Read it before changing code. The latest explicit owner request and the actual current source take precedence over historical assumptions. Never treat this guide as proof that a feature works on a device.

## 1. Mission and priorities

LocketX is an unofficial native Android client for the existing LocketX service. It uses Kotlin, Jetpack Compose, CameraX and a selective Rust/JNI core. The goal is a responsive, reliable, efficient Android experience that preserves the intended LocketX-style interface.

In order of priority:

1. Correctness, user privacy, account isolation and data integrity.
2. Preserve existing features, image/video quality, UI behavior, realtime delivery and update compatibility.
3. Reduce unnecessary work, latency, memory, storage, network usage and battery drain.
4. Keep source and architecture simple, maintainable and consistent.

Do not trade correctness or visual quality for an unmeasured optimization. Do not silently expand the scope of a requested fix.

## 2. Required workflow

- Inspect the latest `main`, this file, the relevant source and recent commits before editing. Record the actual base SHA. Never overwrite changes made by another agent.
- For local work, inspect `git status` first, preserve uncommitted user changes, and fetch the latest remote state. Do not reset, force-push, rebase shared history or delete unrelated files.
- Trace the complete affected path: UI, state, lifecycle, API, persistence, cache, widget and background work where applicable. Fix the root cause rather than hiding symptoms.
- Keep changes focused. Reuse existing components and abstractions instead of creating parallel implementations. Do not introduce dependencies, services, branches or infrastructure without a demonstrated need and owner approval for material changes.
- Work on `main` unless the owner explicitly asks for another branch. If committing remotely, use the inspected parent SHA and a non-force update; stop and reconcile if the head changes.
- Separate plans, implementation, compilation, APK publication and device verification in the final report. State what actually happened, not what is expected to happen.
- Never start a GitHub Actions run, publish an APK, change secrets, rename the repository, change the package ID, or change release infrastructure merely because a source change was requested.
- A requested commit should contain the completed, scoped change. Report the commit SHA, meaningful changed files, checks performed, known limitations and remaining risks.

## 3. Non-negotiable data and security rules

- No fake users, friends, photos, conversations, messages, recommendations, badges, streaks, account status, API results or success states. User-visible data must originate from genuine input, the authenticated backend or a previously verified local cache.
- Show honest loading, empty, stale and error states. Missing data is not an empty successful response; distinguish unknown from known-empty.
- Existing account login only. Keep registration disabled in `WelcomeScreen`.
- Never log or commit access/refresh tokens, passwords, cookies, signing keys, service-account credentials, Firebase registration tokens, raw private messages or other personal data. Redact diagnostics before display, copy, issue reporting or sharing.
- Respect the user's authenticated account, service authorization and privacy boundaries. Never bypass server access controls or invent permissions; a rejected operation is a failure until the actual contract is verified.
- Do not add third-party analytics, tracking, external data collection or unrelated network traffic without explicit approval.
- Cancel or invalidate account-owned requests/listeners when switching accounts or logging out; late results from a previous session must not update current-account state.

## 4. Source map and technology

Source of truth for dependency versions: `app/build.gradle.kts`, root Gradle files, `gradle/wrapper/`, `rust-core/Cargo.toml`, `Cargo.lock` and `.github/workflows/build.yml`. Do not upgrade them as a side effect of feature work.

| Area | Current architecture |
| --- | --- |
| Android | minSdk 26, targetSdk 34, compile SDK 37.1; JDK 17 |
| UI | Kotlin, Jetpack Compose, Material 3 Expressive, Liquid Glass |
| Capture / playback | CameraX, AndroidX Media3 |
| Network | OkHttp, Gson, Firestore REST and full Protobuf/gRPC Listen |
| Local storage | Room / SQLite, account-scoped preferences, disk and memory image cache |
| Native core | Rust/JNI, bounded LKT1 wire format |
| Push | Firebase messaging via configured build source set; push-disabled fallback |
| Distribution | Manual GitHub Actions, R8 APK signed with the repository key and patched by SignatureKiller, GitHub Pages |

Main paths (relative to `app/src/main/java/com/locket/app/`):

| Path | Responsibility |
| --- | --- |
| `MainActivity.kt` | Activity lifecycle, intents, permissions, account switching (FQCN kept stable) |
| `app/navigation/RootNavigation.kt` | Root routes, shared navigation scaffold, deep links, widget entry |
| `app/LocketXApplication.kt` | Application-level initialization |
| `app/LocketXViewModel.kt` | State ownership facade; feature logic in `feature/*/*Sync.kt` extension files |
| `app/session/` | Account switching and session actions (`SessionManager` itself is in `core/storage/`) |
| `core/network/` | Transport core (`LocketXApiClient`) plus endpoint groups (`AuthApi`, `FeedApi`, `ChatApi`, `GroupChatApi`, `SocialApi`, `ProfileApi`, `RollcallApi`, `StreakApi`, `MediaUploadApi`, `PushApi`, `RealtimeApi`) |
| `core/database/`, `core/storage/` | Room database, account cache, preferences |
| `core/model/`, `core/media/`, `core/common/` | Shared models (including caption overlay/upload models), photo/video preparation and image requests, shared helpers |
| `core/nativebridge/RustLocketXCore.kt` | Kotlin/native boundary |
| `designsystem/` | Theme, components, motion, Liquid Glass, ambient palette, icons |
| `feature/` | auth, camera, capture, moment, caption, upload, feed, chat, history, rollcall, streak, friends, profile, settings |
| `feature/upload/UploadCoordinator.kt` | Durable upload queue, journal restore, retry/discard, upload previews |
| `feature/feed/MomentIndex.kt`, `MomentDelta.kt`, `MomentPrefetchPlan.kt` | Incremental indexes, deltas and prefetch |
| `integration/widget/` | Home-screen widget rendering, configuration and refresh |
| `integration/push/` | Notification routing and shared push jobs |
| `integration/update/` | In-app update check, download and install |

Architecture documents live in `docs/architecture/` (README, SOURCE_MAP,
DEPENDENCY_RULES, DATA_FLOW, MEDIA_PIPELINE, REFACTOR_REPORT). The brand
name in identifiers, UI strings and file names is LocketX; package names,
application ID and persisted keys keep their original values.

Other paths: `app/src/pushDev/` and `app/src/pushDisabled/` provide the configured and no-FCM variants; `rust-core/src/` contains the native core; `scripts/` contains native build and publication helpers.

## 5. API contracts and mutations

The existing API client communicates with the LocketX service, Firebase authentication, Firestore and media storage. Inspect the actual endpoint implementation and authorized request/response evidence before changing its contract. Preserve existing authentication configuration and secure transport; do not modify identity headers or package/certificate configuration casually.

- Callable requests commonly use a `data` envelope, with a `result` response. Unwrap the actual result before validation.
- HTTP 200 is transport success, not necessarily business success. A result can contain a failure status or errors inside HTTP 200.
- Do not require `result.status == 200` universally: some verified successful operations return data or target identifiers without a status field. Validate the operation-specific acknowledgement and reject ambiguous responses.
- Preserve the distinction between ordinary chat messages and replies to moments: inspect whether the contract requires an explicit null `moment_uid` versus a real moment UID.
- For group operations, verify the specific operation name, group ID, membership, payload and returned acknowledgement. Never assume that an operation for direct messages has identical group semantics.
- Resolve names and avatars from real profiles and caches; use the existing fallback logic. Never replace a missing identity with a fabricated user.
- Keep token refresh single-flight and bounded. Distinguish authentication failures from malformed requests and permission/business errors. Avoid retry storms and duplicated listeners.
- Retry reads only when appropriate; never blindly repeat non-idempotent mutations. For ambiguous publish/delete/send results, reconcile with server state and the local journal before retrying.
- Do not mark a deleted moment, cancelled request, removed friend or retracted message successful before a valid acknowledgement. Then update the relevant state, persistent cache, indexes, displayed content and widget if affected. Never resurrect a confirmed deletion from a stale snapshot.
- A self-only moment must remain self-only; preserve the verified audience contract and do not broaden recipients on failure or retry.
- Live contract verification must use authorized accounts and non-destructive reads whenever possible. Ask for explicit authorization before a real mutation used solely for testing.

## 6. Camera, capture, preview and upload

Primary files: `feature/camera/CameraScreen.kt`, `feature/capture/MomentReviewSlots.kt`, `core/media/MomentPhotoEncoding.kt`, `core/media/AdaptiveVideoEncoding.kt` and the media upload store/recovery path in `feature/upload/`.

### Camera lifecycle

- Keep CameraX as the production capture/preview implementation. Keep Android media operations in Kotlin unless measured evidence supports a safe alternative.
- Open camera hardware only for the active or intentionally approaching camera page. Do not keep offscreen or covered camera/video sessions alive as a prewarming technique.
- When Rollcall covers Home, stop/unbind the camera use cases, not merely hide the preview. Restore the prior lens and zoom when returning to the active camera. Avoid opening Rollcall during capture, recording or review transitions.
- Camera disposal, modal dismissal, lifecycle changes and lens switching must not cancel an already transferred durable upload.
- Keep permission handling, tap focus, zoom, exposure, recording and supported camera extensions intact. Avoid repeated binds and preserve selected lens settings.

### Image preparation

- Show the captured frame immediately; prepare the upload payload asynchronously, then replace the preview with the decoded exact upload bytes without a loading overlay or unnecessary layout jump.
- Allow interaction and an early send request while preparation runs when other send prerequisites are satisfied. Network upload must wait for a valid prepared payload, not upload an unprocessed or mismatched image. Do not show fake success.
- Use the current Android encoder. Preserve eligible original JPEG/PNG/WebP bytes when size, orientation, crop and mirror rules permit. Keep original export separate from the upload representation.
- Current photo limits: original eligibility below or within the exact limit defined by `MomentPhotoEncoding.kt` (1,048,576 bytes); encoded target 1,040,000 bytes; working side cap 4096 px. Lossless WebP is attempted on eligible smaller frames (up to 2048 px on supported Android versions), followed by the existing high-quality adaptive search. Reduce resolution only when necessary; never upscale.
- Do not add a redundant JPEG conversion, unconditional re-encoding, repeated decoding or extra Bitmap copies. Reuse successful preparation when Send is pressed.
- Do not lower image resolution, quality floor or change encoder policy to make a benchmark look faster. Rust encoder experiments were not accepted as production replacements without comparable Android measurements.

### Upload ownership

- Persist media jobs and account ownership before transferring work out of review. Keep retry/recovery safe across process death, logout and uncertain server acknowledgements.
- Stream media instead of buffering complete large files repeatedly. Preserve existing video limits, codec/thumbnail behavior and upload policy; read the active constants before modifying them.
- Use a single authoritative upload status; errors must remain actionable without discarding the captured media unnecessarily.

## 7. UI, navigation and interaction contracts

- The fixed dark palette, portrait layout, Liquid Glass tabs and shallow route state are product choices. Material 3 supplies controls and semantic theme roles. Preserve the measured spacing and corner radii, including values outside an 8 dp grid.
- Retain the existing route timings and selective springs. Compose transitions follow system animator scale. Gate decorative frame loops separately where Compose does not apply that scale.

- Keep one persistent `LocketXScaffold` in `MainActivity` for Camera, Feed, Grid, History and Chat. Shared top/bottom/overlay slots must remain outside changing pager content. Grid is content-only.
- Use one native horizontal pager for the three primary tabs, with the independent vertical `HomePagerScreen` for camera and moments. Keep gesture arbitration for nested scrolling, pinch zoom and review.
- Home camera: leading horn opens Rollcall. Photo viewer: hide the leading Back/horn action and preserve the centered title with an equal-size empty slot. Enter the grid using its bottom action. Grid: leading Back returns to Home camera; opening a photo or returning to the previously viewed photo through other intended actions must retain its own semantics.
- Friends is a standalone full-screen scrollable page with `LocketXBackButton`, no drag handle and no bottom Close button. Keep lazy list behavior and a stable header.
- Use canonical `LocketXTopBar`, `LocketXBackButton`, `FeedBottomBar`, `LocketXProfileAvatar`, `FeedFriendPopup` and shared caption/avatar/error components. Do not duplicate the whole header just to reuse a button.
- Preserve the upstream Liquid Glass 1.0.0 Calm navigation material and its held-lens drag/release behavior. Keep the 54 dp bar, 4 dp content padding and 4 dp pill inset unless the owner requests a design change. Side buttons use the same optical preset with restrained illumination, not selector drag.
- Keep the selector on the committed route, not a transient pager index. Use alpha-only Fade Through for fixed-size icon changes and the established 85–100% scale/fade for appearing or disappearing chrome. No extra spring, bounce, haptics, window scaling or overscroll stretch.
- Regression guard for Grid/Share: Liquid Glass 1.0.0 ordinary glassEffect entries render in a separate overlay and ignore ancestor alpha; scaling their ancestor can also clip the circle. Compose these side actions directly in GlassOverlay, retain the 54 dp surface and original hit target, reserve 8 dp around it for optical outsets, and apply the header fade/scale to the padded drawing layer. Do not change the central bar. Verify the full lower arc and opacity at intermediate swipe positions in both directions on a device.
- Do not force 120 Hz, a fixed refresh rate or a display mode.
- Preserve image aspect ratios, caption styling, animation timing, keyboard behavior, selection state and scroll anchors. Avoid whole-screen recomposition from frame-by-frame motion; defer rapidly changing progress to drawing/graphics layers.
- Sunghyun Sans is the reference for UI typography and spacing. Preserve its nominal sizes, line-height ratios and layouts across the other selectable fonts. Fit compact labels to available width with bounded sizing, not global font shrinking or forced wrapping; allow long user content and explanatory text to wrap naturally. Verify all four fonts with Vietnamese diacritics and system font scaling on narrow screens.
- Use the verified Android LocketX static palette in `Color.kt` for shared surfaces and controls (2.4.1; older chat alpha where explicitly documented). Keep custom themes, image/avatar-derived ambient tint, Liquid Glass optics, caption presets and geometry separate. Do not restore baseline Material purple or globally remap colors. Preserve contrast and the press-feedback regression guard.
- Use real semantic color pairs for foreground/background. Error banners must use a readable opaque surface, explicit matching text/icon colors, readable expanded diagnostic text and contrast-aware actions. Preserve retry, copy and swipe-up dismissal; redact sensitive data.
- Reuse avatar fallback across app and widget. Derive up to two Unicode-aware initials from actual names, uppercase initials without changing the displayed name or losing diacritics, handle single-word/single-character names and use a safe fallback if no usable letters exist. Do not invent an avatar image.
- Do not hardcode personal names or sample records into production UI.

### Press feedback and ripple regression guard

- Never allow a default rectangular ripple, pressed-state overlay or focus/hover highlight to spill outside the visible shape of a custom control. In particular, a circular icon/avatar with a separate text label must never flash a rectangular background over the entire Column or Row.
- Keep the existing layout, dimensions, spacing, typography, colors, selected borders and full touch target (including the label). Do not move the click handler to the smaller icon just to hide a ripple.
- For composite icon/label controls, share a remembered MutableInteractionSource between the outer clickable/selectable (indication = null) and the visible inner surface. Reuse Modifier.locketXPressScale(interaction) from LocketXMotion.kt for restrained 100% → 96% → 100% draw-layer feedback. Preserve existing selection animations and avoid stacking duplicate press animations.
- If ripple is appropriate for a visibly shaped control, clip to its actual CircleShape or rounded shape before clickable/selectable/combinedClickable; clipping a child does not constrain its parent's indication. Keep intentional list-row feedback and existing Liquid Glass gestures/material unchanged. Never disable ripple globally.
- Preserve accessibility roles, selected/enabled semantics, click labels, keyboard/focus accessibility, long-press callbacks, and scroll/gesture cancellation. Do not replace semantic click modifiers with raw pointer handlers merely to suppress ripple.
- Review every new or modified clickable, combinedClickable, selectable, toggleable, or custom press indication for modifier ordering and matching visible bounds. Regression examples: CameraCircleOption (filters, adjustments, effects, timer), recipient avatars, share actions, appearance previews, camera gallery/flip/history, Photobooth, chat bubbles and camera engine options.
- On device, verify tap, held press, release, drag cancellation, label taps and disabled/selected states. No rectangular flash, clipped content, changed idle appearance or smaller hit target. A source review or successful build alone does not prove this visual regression is resolved.

## 8. Cache, realtime, background work and widgets

- Cloud backup and device transfer restore only appearance, camera, playback and video encoder preferences. Session state, Room data, permission prompts, widget bindings and private media stay device-local. Keep the two backup rule resources in sync.

- Render cached account-scoped data first; reconcile with network results using stable IDs and incremental updates. Keep existing paging, indexes and Room migrations intact.
- Share image request/cache infrastructure where practical. Use stable cache identity, correctly sized bitmaps and bounded memory/disk budgets. Revisiting a cached image should not require an avoidable network download.
- Prioritize visible media over prefetch. Keep prefetch bounded, cancellable and adaptive to scroll direction and lifecycle. Do not enlarge offscreen pager counts or keep a large feed of decoded bitmaps in RAM to disguise jank.
- Do not clear all caches or reload all pages for a single changed or deleted item. Update affected records and invalidate the corresponding rendered data.
- Keep Firestore subscriptions lifecycle/account-owned, deduplicated, and scoped to needed targets. Preserve reconnect behavior, cancellation, bounded backoff and cache reconciliation. Do not replace working realtime with rapid polling.
- Preserve configured FCM behavior, token registration, account ownership, rotation/re-registration and logout cleanup. No new persistent socket, wake lock, foreground service, periodic alarm or aggressive worker merely to make updates appear immediate.
- Keep widget refresh primarily event/push-driven with the existing bounded fallback and screen-on behavior. Inspect the current refresh code and configured interval rather than guessing. No forced wakeups or new background polling without owner approval.
- Widget rendering, captions, initials, sender identity, badge and theme must stay consistent with the app. The widget may use its own Android renderer; share semantics, not necessarily Compose.
- A widget tap must resolve the actual currently displayed moment, not a stale captured ID. Reload/push/deletion must update widget content and click target consistently. Skip redundant renders/downloads when state is unchanged.
- Preserve safe behavior without a configured Firebase project; do not fabricate successful push registration or notifications.

## 9. Rust and performance rules

- Rust is for selected bounded parsing, validation and business computation. Kotlin owns Android UI, CameraX, Media3, Room/SQLite, HTTP, widgets, secure storage and installation.
- Do not migrate a Kotlin path to Rust simply because Rust is assumed faster. Measure real workload, allocations, JNI transfer, CPU, latency and memory on comparable builds. Avoid extra serialization and JNI crossings.
- Preserve versioned LKT1 contracts and JNI symbols; invalid input must return a controlled error, not panic or become a successful empty response.
- Build native libraries only through `scripts/build-rust-android.sh`. Preserve all four supported ABIs. Never commit generated binaries or Cargo target directories.
- Do not migrate Room to rusqlite without comparable measurements, explicit approval and a migration/rollback design. Preserve transaction boundaries and account isolation.
- Preserve current R8, resource shrinking, Gson/Room/JNI keep rules and full Protobuf/gRPC reflection requirements. Never disable R8 globally to hide a release crash.
- Keep `app/src/main/baseline-prof.txt`: it is a production startup profile seed, not a removable test or proof of measured performance.
- Report before/after performance only if actually measured under comparable conditions. Distinguish host measurements from physical-device measurements and debug from signed release builds.

## 10. Build, validation and publication

### Local checks

Use JDK 17, the repository Gradle wrapper, the configured SDK/NDK, and Rust toolchain. Relevant commands:

```sh
git diff --check
cargo check --manifest-path rust-core/Cargo.toml --locked
./scripts/build-rust-android.sh
./gradlew compileDebugKotlin
./gradlew assembleDebug
```

Run the checks relevant to the change when the environment supports them. Do not claim compilation success when Gradle, Android SDK, Rust, credentials or device access is unavailable.

The Build Dev workflow runs the Android JVM regression suite. Keep tests for pure logic in `app/src/test` and shared component previews with their components. Keep generated reports and device captures outside tracked source.

For device-dependent fixes, verify the affected path on a real device when available: signed/minified startup, navigation, camera binding/rebinding, capture, preview and send, realtime and push, widget updates or account switching as applicable. Compilation alone is not runtime verification.

### CI and updates

- `.github/workflows/build.yml` is manual-only. Ordinary commits must not trigger builds. The existing explicit marker mechanism uses `.github/manual-build-request.txt` and its commit-message guard.
- Start a build only on explicit owner request. Do not cancel existing runs unless requested. A verification-only run checks compilation, R8 and packaging; it does **not** sign/publish a downloadable APK or advance the update index.
- Dev: `release=false`, `verify_only=false`; version `1.0.<run>dev`.
- Release: `release=true`, `verify_only=false`; version `1.0.<run>R`.
- Do not create GitHub Releases, git tags, automatic triggers or alternate distribution channels without instruction.
- Published APKs default to `com.locket.app`; the FIS `X-Android-Package` header is patched to `com.locket.Locket` so the original LocketX sender still issues FCM tokens. The APK is signed with the established persistent repository certificate (`c25ce...`) and then patched by `scripts/sigkiller` so Firebase Installations reads the original LocketX certificate (`187A27D3...`) at runtime. Keep the signing-certificate pin, package check and integrity checks in CI; SignatureKiller is an intentional, owner-approved exception for the original-sender build.
- Build the original `com.locket.Locket` identity explicitly with `LOCKET_APPLICATION_ID=com.locket.Locket`. The committed `app/google-services.json` already contains client entries for both `com.locket.app` and `com.locket.Locket`, so no config edit is needed. Do not mix a different project's config with these entries.
- The committed `app/google-services.json` belongs to `locket-4252a`. It contains a public Firebase API key, not a secret. CI validates it and does not overwrite it from `LOCKET_FCM_CONFIG`.
- FIS sends `X-Android-Package` from the installed package name, so a renamed `applicationId` is rejected by the original project even with the right certificate. `sigkiller.py --fis-package com.locket.Locket` rewrites only that header; the certificate header still uses the real (spoofed) `PackageInfo`. `--package` must stay the real installed package so the `PackageInfo` spoof matches. If no FIS header is found, the script fails rather than shipping a build that cannot register.
- CI patches the signed APK with `scripts/sigkiller/sigkiller.py --cert scripts/sigkiller/origin-cert.pem --fis-package com.locket.Locket`, derives `--package` from the built APK, and re-signs with the repository key. By default it embeds the repository-signed APK and spoofs the Java certificate (the layer Firebase Installations reads). Set the `LOCKET_ORIGIN_APK_URL` secret to embed the original signed APK for the native hook as well.
- Local and CI gold-style APKs are not interchangeable: local builds use the bundled debug key, CI uses the persistent repository key, and the version names differ. Uninstall before switching between them.
- The in-app updater compares the runtime certificate (original, spoofed) with the update APK certificate (repository key), so it may reject repository-signed updates. Install new gold-style builds manually with the same key.
- Publication uses GitHub Pages at `https://ngocminhvn.github.io/locket-app/`, with independent Dev and Release entries in `update.json` and corresponding APK/XZ files. Retain the unaffected channel when publishing.
- In Mod Center, tap the version for Release, long-press for Dev. The silent check runs once on entering the authenticated main UI and checks Release only. No automatic Dev fallback, repeated background check or automatic download.
- Keep manifest/schema, file names, hashes, sizes, channel/version validation, certificate checks and APK installer behavior consistent across publisher and updater.
- A successful compile or workflow is not proof of publication. Verify the publish/deploy step and actual manifest channel before reporting a new update as available.
- The owner approved the migration from locket to locket-app and, separately, the original-sender build. Builds using the old Pages URL may require one manual in-place update; no legacy mirror is planned. Preserve the persistent repository signing key and existing release snapshots. The default application ID is intentionally `com.locket.app`, while the FIS header stays `com.locket.Locket`; do not change either without owner approval.
- Never commit APKs, keystores, credentials, generated native libraries, mapping outputs, caches or build outputs. The vendored `scripts/sigkiller` tree is an intentional source dependency and contains no signing keystore; CI passes `LOCKET_DEBUG_KEYSTORE_B64`. `app/google-services.json` is a committed public Firebase configuration, not a credential.

## 11. Reporting and completion

Give a short, factual completion report in the owner's language:

- What was changed and why, including the user-visible behavior.
- Commit SHA and link, if a commit was actually pushed.
- Checks performed and their real outcomes; separate source review, local compile, CI, publication and device validation.
- Any intentional tradeoffs, unverified assumptions, blockers and remaining regressions.
- Whether a new APK was requested, built and published, or whether the user still needs a new build.

Do not say "fixed", "tested", "published", "faster" or "saves battery" as a verified result unless the corresponding evidence exists. A code change can be committed while device verification remains pending; say so.

## 12. Repository hygiene and licensing

Keep the repository focused on source and necessary build assets. Preserve README, this guide, production profiles, legal notices required by dependencies, and build/publishing scripts.

The project's own licensable source is GPL-3.0-only. Keep `LICENSE` as verbatim GNU GPL v3 text; do not add custom license restrictions or recreate a supplemental NOTICE unless requested. Respect third-party licenses, existing copyright notices, and rights already granted under previous licenses.

Do not claim this is an official LocketX application or that the project owns third-party trademarks, assets or services.

## 13. Experimental phase: no legacy burden (owner, 2026-12-18)

The app is still in its experimental phase and its users are testers, so
backward compatibility with old versions is not a priority. Prefer deleting
legacy code, resources, aliases, migrations and fallback paths over keeping
them "just in case" — do not add new compatibility shims for old installs
unless the owner asks. When a cleanup is staged for safety (for example the
56 old `LauncherIcon` aliases kept one release so nobody loses their launcher
entry), finish the removal in the next release instead of letting it linger.
Breaking changes for testers (re-adding a widget, re-picking an icon, cache
resync) are acceptable; still never break signing identity, package name or
stored credentials, which would lock testers out entirely.
Scope of that cleanup (owner, 2026-12-18): remove only old leftovers from
previous versions that are no longer used. Code/features that exist but have
not been used yet (not yet wired up or not yet released) stay untouched —
unused-because-new is not legacy.
