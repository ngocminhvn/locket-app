# Architecture

LocketX is a single Gradle module (`:app`) organised feature-first
(modular monolith). There are no extra Gradle modules, no Hilt/Koin and no
mechanical Clean Architecture layers; dependencies are wired manually with
constructor injection where a component needs collaborators.

## Layers

| Layer | Responsibility |
| --- | --- |
| `app/` | Application entry points that are not a feature: root navigation (`RootNavigation`), session/account state, the `LocketXViewModel` facade. |
| `core/` | Shared infrastructure with no feature knowledge: network transport and API groups, Room database, storage/session persistence, models, media encoding, the Rust JNI bridge, common helpers. |
| `designsystem/` | Theme, shared components, motion, local glass surfaces, ambient palette, icons. No business logic and no network requests. |
| `feature/` | One package per product feature: auth, camera, capture, moment, caption, upload, feed, chat, history, rollcall, streak, friends, profile, settings. |
| `integration/` | Android-platform integrations: home-screen widget, push notifications, in-app update. |

`MainActivity` stays at `com.locket.app.MainActivity` so launcher aliases,
deep links and upgrade identity are unchanged.

## Key components

- `app/LocketXViewModel.kt` is a facade: it owns all authoritative
  `StateFlow`s and the `init` hydration sequence. Feature logic lives in
  extension files next to each feature (`FeedSync`, `ChatSync`,
  `SocialSync`, `ProfileSync`, `StreakSync`, `MomentActivityActions`,
  `SessionActions`), so there is exactly one source of truth per state and
  no duplicated cache, listener or request.
- `feature/upload/UploadCoordinator.kt` owns the durable upload queue:
  journal restore, foreground drain, retry/discard and upload preview
  state. `MomentUploadStore` (journal) and `MomentOutboxJob` (WorkManager)
  remain authoritative across process death.
- `core/network/LocketXApiClient.kt` is the transport core (OkHttp pool,
  token refresh, session state). Endpoint groups are extension files in the
  same package: `AuthApi`, `FeedApi`, `ChatApi`, `GroupChatApi`,
  `SocialApi`, `ProfileApi`, `RollcallApi`, `StreakApi`, `MediaUploadApi`,
  `PushApi`, `RealtimeApi`, plus `ApiTransport` and `ProfileNameCache`.
  Call sites did not change.
- `app/navigation/RootNavigation.kt` holds the root composition that used
  to live in `MainActivity.installUi`: scaffold, pager, tab state, chat
  route, dialogs and overlays. `MainActivity` keeps lifecycle, intents,
  permissions and account switching.
- Caption picker, artwork and rendering are concentrated in
  `feature/caption/`; shared caption overlay/upload models live in
  `core/model/` so the network and moment model stay feature-free. The
  app and the widget share the same renderer (`WidgetCaptionRenderer`).
- Shared image requests/cache keys live in `core/media/PhotoRequests.kt`;
  generic `JsonObject` helpers and diagnostic redaction live in
  `core/common/`; `SessionManager` lives in `core/storage/`.

## Documents

- `SOURCE_MAP.md` — every Kotlin file by package.
- `DEPENDENCY_RULES.md` — allowed dependency directions.
- `DATA_FLOW.md` — how data moves between API, cache, state and UI.
- `MEDIA_PIPELINE.md` — capture, encoding, upload and widget rendering.
- `REFACTOR_REPORT.md` — what changed in the 2026-12-17 refactor, the
  compatibility risks and the verification results.
