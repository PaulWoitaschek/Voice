---
name: architecture
description: Voice module boundaries and wiring. Use before adding or moving code between modules, creating a module, changing Gradle project dependencies, Metro DI wiring, or Navigation3 destinations.
---

# Voice architecture

Background and diagram: `docs/architecture.md`. Module inventory: `settings.gradle.kts`.

## Where code goes

- `:features:*`: user-facing screens and flows (Compose UI and presentation logic).
- `:core:*`: reusable services and contracts: data, playback, scanning, search, logging, strings, shared UI.
- `:app`: DI graph and product flavor wiring (`foss` / `play`). `:navigation`: `Destination` and navigation abstractions.
  Keep both thin.
- New functionality starts in a feature module. Extract to `:core` once a second feature needs it.

## Dependency rules

- Features depend on `:core:*` and `:navigation`, never on other features. The only exception is a feature's own `:api`
  module (e.g. `:features:support:api`).
- Core never depends on features.
- A contract with several implementations is split into `:api` plus implementation modules (`noop`, `firebase`, `play`,
  `foss`, `impl`). Consumers depend on `:api` only; `:app` picks the implementation, often per flavor
  (`playImplementation` / `fossImplementation`).
- The build fails when a module breaks these rules: `plugins/src/main/kotlin/checkModuleDependencies.kt`. It treats every
  nested module other than `:api` (e.g. `:core:data:impl`) as an implementation. Tests may depend on implementations.
- Reference modules via type-safe accessors (`implementation(projects.core.data.api)`) and libraries via
  `gradle/libs.versions.toml` aliases. No hardcoded versions.

## New module

1. `./scripts/new_module.ts :features:<name>` creates `build.gradle.kts`, the `src/{main,test}/kotlin/voice/...`
   folders, and registers the module in `settings.gradle.kts`. Features get `voice.feature`, other modules
   `voice.library`.
2. Add it to `app/build.gradle.kts` so its DI contributions reach the graph.

Convention plugins live in `plugins/src/main/kotlin`. Don't declare in a module what they already set up:

- `voice.library` and `voice.app`: Metro, kotlinx.serialization with its JSON library, coroutines, core-ktx and
  `:core:logging:api`. A library turns on Android resources when it has `src/main/res`.
- `voice.compose`: Compose and its test libraries.
- `voice.feature`: `voice.library` and `voice.compose`, plus `:core:common`, `:core:strings`, `:core:ui` and
  `:navigation`. Use it for features with UI.

## DI (Metro)

- Constructor injection with `@Inject`; bind implementations with `@ContributesBinding(AppScope::class)`.
- Providers go in `@BindingContainer @ContributesTo(AppScope::class) object …`.
- A feature flag is a class in the module that reads it, delegating to `FeatureFlagFactory` and contributed with
  `@ContributesIntoSet` to `Set<FeatureFlag<*>>` for the developer settings (e.g. `SurveyUrlFeatureFlag`). Readers
  inject the class; tests wrap a `MemoryFeatureFlag`. A flag read by several features goes in the core module they
  share. `:core:featureflag` holds no flags.
- A new A/B test that Voice assigns itself uses a boolean flag in `Experiment` (e.g. `FreeBooksExperiment`). It stores
  the group once, only from a remote answer, and `ExperimentUserProperties` reports it as `<key>_group`.
- Inject a typed store such as `SeekTimeStore`. Keep it in the module that owns the data.
  Delegate to `Store<T>` from `StoreFactory` and use `@SingleIn(AppScope::class)`.
  Contribute it to `Set<Store<*>>` for startup. For internal types, use a public binding container.
  Collect `data` for changes. Read `value` for synchronous callbacks. The first read can block until the file loads.
  Use `updateData` for atomic writes. Preserve file names and formats.
  Use `:core:store:api` in consumers. Only `:core:store:impl` uses AndroidX DataStore directly.
- The graph is assembled in `app/src/main/kotlin/voice/app/di`.

## Navigation

1. Add the destination to `Destination` in `:navigation`.
2. In the feature, provide a `NavEntryProvider<Destination.X>` `@IntoSet` from a binding container. Example:
   `BookmarkProvider` in `features/bookmark/src/main/kotlin/voice/features/bookmark/BookmarkScreen.kt`.
3. Navigate through the injected `Navigator`.
