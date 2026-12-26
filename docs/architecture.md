# Architecture

## Overview

Voice is built on a **modular, layered architecture**. The design separates infrastructure, shared domain logic, and user-facing features.
This modularization improves build times, testability, and maintainability, while keeping feature ownership clear.

At a high level:

* **Infrastructure modules** provide the app entry point, build tooling, and navigation.
* **Core modules** encapsulate reusable domain and service logic (playback, scanning, data, logging, etc.).
* **Feature modules** implement user-facing screens, composed from core logic and UI components.
* **Feature flags** are defined per-feature and implemented via `:core:featureflag`, sourced through remote config.

### Infrastructure

* `:app` – Application entry point, dependency injection graph, and product flavor wiring (`foss` / `play`)
* `:navigation` – Navigation abstractions and route definitions
* `plugins/` – Included Gradle build with convention plugins
* `scripts/` – Build and utility scripts

### Core (Shared Logic)

`:core:*` modules hold reusable services and abstractions: data and storage, playback, scanning, search, logging, analytics, remote config,
feature flags, localized strings, and shared Compose UI and theming.

See [Playback and sync](playback.md) for command rules, live state and progress from other devices.

### User settings

[`:core:settings:api`](../core/settings/api/src/main/kotlin/voice/core/settings) exposes preferences through `Setting<T>`.
Inject the type for the preference, such as [SeekTimeSetting](../core/settings/api/src/main/kotlin/voice/core/settings/Settings.kt).
Only [`:core:settings:impl`](../core/settings/impl/src/main/kotlin/voice/core/settings) depends directly on AndroidX DataStore.
It owns the files, defaults and migrations.

Each [file setting](../core/settings/impl/src/main/kotlin/voice/core/settings/FileSettings.kt) contributes its singleton to `Set<Setting<*>>`.
[SettingsInitializer](../core/settings/impl/src/main/kotlin/voice/core/settings/SettingsInitializer.kt) starts the reads in parallel when the app starts.

- Observe `flow` on screen. Its value is null until the first read or edit.
- Use `await()` when a command needs a value before the first read completes.
- After loading, read and assign `value` directly. Changes take effect immediately.
  Voice saves each setting in the background. Rapid changes can share a single write.
- In tests, use `Setting(initialValue)` for a setting that already has a value.

### Atomic updates

Use a dedicated store for data with its own write rules.
For example, [CurrentBookStore](../core/data/api/src/main/kotlin/voice/core/data/store/CurrentBookStore.kt) checks the selected book before it clears a selection.
Its methods can check and change the latest value in one transaction.
They wait for the write and pass failures to the caller.
Keep the generic store and its factory inside `:core:settings:impl`.
Preserve file paths and formats on upgrades. Only delete legacy data after a successful migration.

[Audiobookshelf](../core/settings/impl/src/main/kotlin/voice/core/settings/impl/FilePreferencesStore.kt) stores both download choices with the device ID.
Its contribution starts both reads. Each write preserves the other fields.
Voice only switches folders after the save succeeds.

### Features

`:features:*` modules are screen- or flow-based. Each owns its UI (Compose) and presentation logic and delegates to `:core` modules for data
and services.

### API / Implementation Splits

When a contract has several implementations, it is split into an `:api` module plus implementation modules (for example `noop`,
`firebase`, `play`, `foss`, or `impl`). Consumers depend only on `:api`; `:app` picks the implementation, often per product flavor.

## Dependency Flow

* Features depend **only on `:core` and `:navigation`**, never on other features.
* `:core` modules depend on each other as needed, but never on features.
* Only `:app` depends on implementation modules. Everything else depends on the `:api` module, tests may use
  implementations.
* `:app` wires everything together at runtime.

The build fails when a module breaks these rules, see `plugins/src/main/kotlin/checkModuleDependencies.kt`.

This ensures **unidirectional dependency flow**:

```
:app → Features → :navigation → Core
```

## Diagram

````mermaid
flowchart LR
  subgraph Infrastructure
    app(":app")
    navigation(":navigation")
  end

  subgraph Core
    core(":core")
  end

  subgraph Features
    features(":features")
  end

  app --> navigation
  app --> features
  app --> core
  features --> core
  features --> navigation
  navigation --> core
````

## Tech Decisions

* **Compose (UI)** – Declarative UI with Material 3 for consistency and accessibility
* **Metro (DI)** – Lightweight dependency injection across modules
* **Navigation3** – Type-safe, modular navigation
* **ExoPlayer (Media3)** – Robust audio playback engine
* **Room** – Persistent storage
* **Kotlin Serialization** – JSON parsing and object serialization
* **Coil** – Efficient image loading

## Module Lifecycle

1. **Add new functionality as a feature module.**
2. **Extract reusable logic into `:core` modules** once multiple features need it.
3. **Keep infrastructure minimal** — mainly for wiring and build configuration.
