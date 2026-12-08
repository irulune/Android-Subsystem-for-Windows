# Changelog

All notable repository changes are documented below. Commit hashes refer to `https://github.com/irulune/WinDroid` (`main`).

## Unreleased (Account 3 Documentation Sync)

- Updated `README.md` and `PROJECT_STATUS.md` to reflect Account 3 milestones and verified CI results.
- Added `CHANGELOG.md`, `HANDOFF.md` updates, and `AGENTS.md` developer/agent guidelines.

## `2e11285` — Lint & Physical Keyboard Focus Fix (CI Run `48029329270` Passed)

- Removed `@RestrictTo(LIBRARY_GROUP_PREFIX)` override `ComponentActivity.dispatchKeyEvent` from `MainActivity.kt` (resolved 3 `RestrictedApi` lint errors).
- Wired `FocusRequester`, `focusable()`, and `Modifier.onPreviewKeyEvent` on `SessionWorkspaceScreen`'s root container plus `onKeyDown` / `onKeyUp` fallbacks on `WorkspaceInputSurfaceView` to forward physical USB/Bluetooth keyboard events to `AndroidInputBridge`.
- Suppressed `SetTextI18n` lint warning on `SystemOverlayBallController` `"IN"` badge label.
- Cleaned Kotlin compiler null-safety and redundant-branch warnings in `PerformanceEngine.kt`.

## `d9905ab` & `6a1ae07` — Jetpack Compose UI Workspace, Input Overlays & Navigation

- Added `WinDroidTheme` palette and Material 3 color schemes (`Theme.kt`).
- Added `FloatingInputOverlay`, `VirtualKeyboardPanel` (QWERTY + modifiers + lock/release), `VirtualTrackpadPanel` (relative trackpad, tap-to-click, drag lock, scroll strip, L/M/R/double-click), and `SpecialKeysPanel` (`Ctrl`, `Alt`, `Shift`, `Win`, `Esc`, `Tab`, `F1–F12`, navigation & arrows).
- Added `SystemOverlayBallController` for optional `SYSTEM_ALERT_WINDOW` overlay ball synced with `MainActivity` lifecycle.
- Added Compose screens: `LibraryScreen`, import modal & `AppDetailsScreen` (`LibraryAndImportScreens.kt`), `SessionWorkspaceScreen`, `HardwareMonitorScreen`, and `SettingsAndDiagnosticsScreen`.
- Wired `MainActivity` Compose root navigation, shortcut launch intent handling, and generic motion forwarding.

## `6743b0f` — Android Hardware, Input, Overlay Permissions, Persistence & Lifecycle Bridges (CI Run `48025642617` Passed)

- Updated `AndroidManifest.xml` with `SYSTEM_ALERT_WINDOW` permission and desktop-friendly `configChanges`.
- Added `AndroidHardwareMonitor` (`ActivityManager.MemoryInfo`, `/proc/<pid>/statm`, CPU elapsed time, API 29+ `PowerManager` thermal status & `/sys/class/thermal` temp fallback, SoC info, EGL10/GLES20 probe, `VulkanProbe` JNI integration).
- Added `AndroidInputBridge` (`InputDeviceListener`, physical keyboard `KEYCODE_MAP`, mouse motion/scroll/double-click/drag, API 26+ `OnCapturedPointerListener`).
- Added `AppPreferencesRepository` (DataStore) for persisting `InputSettings` and `PerformanceConfig`.
- Added `ShortcutHelper` (`ShortcutManagerCompat` pinned shortcuts + missing-profile error reporting) and `WinDroidApplication` `ComponentCallbacks2` memory trim integration.
- Fixed `RuntimeLifecycle.kt` `ComponentStatus` constructor invocation.

## `47490fc` — Core Runtime Lifecycle, Unified Input Pipeline & Shortcut Validation

- Added `InputModels.kt` and `InputDispatcher` (unified physical/virtual key & pointer pipeline, modifier state/locking, focus-loss reset, auto-hide floating ball arbitration).
- Added `RuntimeLifecycle.kt` (`RuntimeDirectoryLayout`, `WineEnvironmentBuilder`, `SystemRuntimeProcessStarter`, `ManagedWindowsRuntime`) and `docs/RUNTIME_INTEGRATION.md`.
- Added `ShortcutValidator.kt`.
- Added 7 unit tests (`InputDispatcherTest.kt`, `RuntimeLifecycleTest.kt`, `ImportCoordinatorAndShortcutTest.kt`).

## `0915721` — Adaptive RAM Manager, Performance Engine, Compatibility Status & Duplicate Detection (CI Run `48023493717` Passed)

- Added `AdaptiveRamManager` (`BATTERY_SAVER` / `BALANCED` / `PERFORMANCE`, thermometer reading, cache trim callbacks).
- Added `PerformanceAdvisor` and non-fabricating `FpsTracker` with MediaTek/Mali fallback rules and 30/60 FPS goals.
- Added `OpenGlEsInfo` to `HardwareProfile.kt`, `TargetFpsMode` & `dynamicResolution` to `AppProfile.kt`, `CompatibilityStatus` & expanded `KnownApps` entries (marked `NOT_TESTED` / `UNSUPPORTED`), and `ImportCoordinator` SHA-256 duplicate checks.
- Added 9 unit tests (`AdaptiveRamManagerTest.kt`, `PerformanceEngineTest.kt`).

## `07d944d` — Confirmed Baseline (Accounts 1 & 2, CI Run `48007794929` Passed)

- Established `:core` and `:app` Gradle build with AGP `9.5.3`, Kotlin `2.4.21`, `compileSdk 37.1`, `minSdk 26`, `targetSdk 28` (`docs/adr/0001-target-sdk-28.md`), CI workflow, `PeInspector`, `ExecutableImporter`, `JsonAppLibrary`, `CompatibilityAssessor`, `HardwareProfile`, `VulkanProbe` C++/JNI, and 14 core unit tests.
