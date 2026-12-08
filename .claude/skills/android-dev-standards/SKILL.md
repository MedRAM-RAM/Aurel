---
name: android-dev-standards
description: Baseline for every Android, Kotlin, Java, Jetpack Compose, Gradle, APK, test, UI or service change in Jellyarr. Load it first on any code task in this repository; it says which installed skill to load next, which rules win when skills disagree, and what to run before calling the work done.
---

# Jellyarr: Android standards

Load this before any change to `app/`, `jellyfin-plugin/`, `terminal-*`, `termux-shared`, Gradle files or
`.github/workflows/apk.yml`. `CLAUDE.md` and `design-system/` outrank everything here; this file outranks the
third-party skills.

## The stack is fixed

| Area | What the project uses | Rule |
|---|---|---|
| UI | Android Views + `UiKit` for most screens; Jetpack Compose + Material 3 in `discover/` (Compose BOM 2025.08) | New Compose code goes where Compose already is (or a new self-contained screen). Do not migrate working View screens to Compose without a reason the owner agreed to. |
| Language | Java + Kotlin | New code may be Kotlin; do not convert working Java just to convert it. |
| Async | Threads/executors in services; `kotlinx-coroutines-android` 1.8.1 in Compose/Discover | All blocking work (Sonarr/Radarr/Prowlarr/Transmission/Jellyfin HTTP, file IO, process control) off the main thread. |
| Images | Coil 2.7 (`io.coil-kt:coil-compose`) | Coil 3 advice (package `coil3`) does not apply until a deliberate upgrade. |
| DI | Manual construction | Do not add Hilt, Koin or Dagger. |
| Storage | `SharedPreferences` (`DiscoverPrefs`, `AutomationPrefs`, ...), files under the media root | Keep every preference key and path. No DataStore/Room migration without a designed, tested migration. |
| Tests | JUnit 4.13.2 + Robolectric 4.17 + org.json, JVM only | Prefer fakes. No Mockito/MockK unless a fake is impractical and the owner agrees. |
| Build | AGP 8.13.x, Gradle 9.5.x, Kotlin 2.1.x + Compose compiler plugin, debug APK (arm64-v8a) in CI | Version bump + `release_notes.txt` on every published build (see `CLAUDE.md`). |

## Architecture (MVVM / Clean, where it pays)

- **Services** (`services/`, `MediaServiceManager`, `AutoImport`, `NetworkRecovery`): lifecycle, processes, schedules. No view code.
- **Logic and data** (`MediaNameParser`, `OrganizePlanner`, `OrganizeExecutor`, `SubtitleSync`, `DiscoverRepository`,
  API clients): plain classes with no `Activity`/`View`/`@Composable` dependency, testable on the JVM. A repository is the
  error boundary: it turns HTTP/IO failures into a sealed result the UI can render.
- **Compose screens**: one immutable `UiState` per screen, produced by a state holder (an `androidx.lifecycle.ViewModel`
  when adding `lifecycle-viewmodel-compose` is justified, otherwise a remembered plain state-holder class) and rendered by
  a stateless content composable that takes the state and callbacks. Durable things (an error to show) are state;
  fire-once things (snackbar, navigation) are effects. See `compose-state-and-effects`.
- **View screens**: build from `UiKit`, render one state object; move logic out of the view into the logic layer.
- Do not create interfaces, use cases or modules with a single caller "for architecture".

## Which skill to load

| Task | Load |
|---|---|
| Any UI screen, layout, control | `design-system/` first; `android-ux` for M3 rules and the 10-category audit; `unslop-anything` to review a screen that looks generic; `ui-ux-pro-max` for palette/type research |
| Compose state, effects, hoisting | `compose-state-and-effects` |
| Reusable composable API | `compose-component-design` |
| Compose motion | `compose-animations` |
| Compose jank, recomposition, stability | `jetpack-compose-performance` (primary); `optimizing-lazy-layouts` for grids/lists |
| Insets, system bars, IME | `edge-to-edge` (Compose); same principles by hand for Views |
| Threads, executors, coroutines, Flow | `kotlin-concurrency-and-flow`; `anr-audit-and-fix` for anything on the main thread |
| Kotlin branching / API shape | `kotlin-control-flow`, `kotlin-api-design` |
| Crash, ANR, wrong state, R8 stack trace | `android-debugging` (root cause first), `anr-audit-and-fix` for ANR dumps |
| Writing or fixing tests | `choosing-what-to-test` → `picking-test-doubles` → `configuring-junit4-on-android` / `using-robolectric-correctly`; `testing-coroutines-with-runtest` for suspend code; `compose-ui-testing-patterns` for Compose UI tests; `testing-setup` for strategy-level work |
| Manifest, exported components, PendingIntent, tile, receivers, addon loading | `android-intent-security`, `android-permissions-security` |
| `terminal-emulator` JNI / `termux.c` | `android-jni-security` |
| Slow build, CI time | `gradle-build-performance` |
| APK size, keep rules | `r8-analyzer` |
| Dependabot or manual AGP/Gradle/Kotlin bump, AGP 9 | `agp-9-upgrade` (read it; apply only with the tests green) |
| Website or landing page | `scrolltide-ai-studio` (the site itself lives in MedRAM-RAM.github.io) |

## When skills disagree

1. `CLAUDE.md` → `design-system/` → this file → the third-party skill.
2. Performance: `jetpack-compose-performance` is the primary checklist; `optimizing-lazy-layouts` adds list detail. Measure
   before and after; do not add `@Stable`/`@Immutable` without a stability reason.
3. `android-ux` colours and spacing yield to the project's design tokens; its 48dp touch target and accessibility rules stand.
4. Skills that suggest Hilt, Room, Retrofit, DataStore, Koin, Coil 3, Navigation 3 or new modules: note the idea, do not
   adopt it in a routine task.
5. `scrolltide-ai-studio` is for websites only. It never changes the app's look.

## Before saying it is done

- `./gradlew :app:compileDebugJavaWithJavac` (needs `sdk.dir` in `local.properties`).
- `./gradlew :app:testDebugUnitTest`; keep `MediaNameParserTest`, `OrganizePlannerTest`, `OrganizeExecutorTest`,
  `ParallelDownloaderTest` and the subtitle-sync tests green. Add a JVM test for any new logic class.
- Check light/dark, Arabic RTL (strings in `assets/i18n_ar.json`, edited with a JSON tool), compact width, touch targets
  ≥ 48dp, content descriptions on icon-only controls.
- Publishing an APK: follow `CLAUDE.md` (version bump, release notes, wait for the release, then update the site).
  Commits that change only tooling or docs end with `[skip ci]` so no build with an unchanged version is published.
- Report what you ran and what you could not run. Never claim a visual or device check you did not do.
