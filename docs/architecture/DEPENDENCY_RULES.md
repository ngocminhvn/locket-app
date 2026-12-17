# Dependency rules

These rules describe the intended direction of dependencies inside the
single `:app` module. They are conventions for review, not enforced by the
build (there is one module on purpose).

1. `core/` never depends on `feature/`, `designsystem/` or `integration/`.
   Infrastructure must not know product features. Known exception: a few
   core files still reach app services through the
   `LocketXApplication.instance` service locator (avatar profiles, session,
   image loader); removing that needs constructor wiring through the
   Application, not a package move.
2. `designsystem/` never performs network requests and contains no
   business logic. It may depend on `core/common`, `core/model`,
   `core/media` and `core/storage` helpers and on its own
   theme/motion/glass/ambient packages. Known exceptions: the
   account-aware avatar components and ambient palette read app services
   through `LocketXApplication`, and `AmbientPalette` reads the shared
   appearance state in `feature/settings/AppearancePrefs`.
3. `feature/` packages may depend on `core/` and `designsystem/`.
   Cross-feature calls go through the `LocketXViewModel` facade state or
   through a feature's public entry composables; avoid importing another
   feature's internal sync files.
4. `integration/` (widget, push, update) may depend on `core/`,
   `designsystem/`, the caption renderer in `feature/caption/`
   (shared app/widget rendering) and the shared appearance state in
   `feature/settings/AppearancePrefs`. It must not depend on feature
   screens. `AppearancePrefs` stays in `feature/settings` for now because
   it also triggers widget refresh; moving it to `core/` without splitting
   that side effect would create a core-to-integration dependency.
5. `app/` wires everything: `RootNavigation` composes feature screens,
   the ViewModel facade owns state, `app/session` owns account switching
   actions, and `core/storage/SessionManager` owns persisted session data.
6. No circular dependencies between packages. If two features need the
   same helper, move it down to `core/common` or `designsystem/`.
7. Manual dependency injection only: constructor parameters and lambdas.
   Do not add Hilt, Koin or a new Gradle module without a measured need.
8. One authoritative source per state. Feature extension files operate on
   the facade's `StateFlow`s; do not create a second cache, listener,
   `StateFlow` or network request for the same data.
9. Coroutine ownership stays with `viewModelScope` (exposed to feature
   files as `scope`). Do not create independent scopes per feature.
10. Android entry points keep stable fully qualified names where moving
    them would break the manifest, widgets, WorkManager jobs or upgrade
    compatibility. `MainActivity` is the canonical example.
