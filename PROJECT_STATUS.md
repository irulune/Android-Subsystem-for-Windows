# WinDroid Project Status

- **Repository**: `https://github.com/irulune/WinDroid` (`main`)
- **Starting Checkpoint (Account 2)**: `07d944d7451f731a2329dc8abe4e2a272eb0bc74` (`main`, CI run `48007794929` — passed)
- **Latest Verified CI Build (Account 3)**: `2e112857db976cbcb4ebe9131b3b332fb9b211bb` (CI run [`48029329270`](https://github.com/irulune/WinDroid/actions/runs/48029329270) — `conclusion=success`)

---

## Verification Matrix

| Subsystem | Source Location | Verification State | Notes |
| :--- | :--- | :--- | :--- |
| PE / MSI Inspection (`PeInspector`) | `core/.../executable/PeInspector.kt` | **Implemented & unit-tested** (`:core:test`) | 5 unit tests (`PeInspectorTest.kt`) |
| App Import, Storage & Duplicate Check (`ExecutableImporter`, `ImportCoordinator`, `JsonAppLibrary`) | `core/.../importing/`, `core/.../library/` | **Implemented & unit-tested** (`:core:test`) | 6 unit tests across `ImporterAndLibraryTest.kt` (5) & `ImportCoordinatorAndShortcutTest.kt` (1) |
| Compatibility Assessor & Database (`KnownApps`, `CompatibilityAssessor`) | `core/.../compat/` | **Implemented & unit-tested** (`:core:test`) | 4 unit tests (`CompatibilityTest.kt`); MediaTek/Mali-safe, no apps marked confirmed |
| Runtime Lifecycle Abstraction (`RuntimeLifecycle.kt`, `ManagedWindowsRuntime`) | `core/.../runtime/RuntimeLifecycle.kt` | **Core implemented & unit-tested; native binaries absent** | 2 unit tests (`RuntimeLifecycleTest.kt`); launches & streams logs for mock/real scripts, cleanly returns `RuntimeUnavailable` when Wine/Box64 tarballs are absent |
| Unified Input Dispatcher (`InputModels.kt`, `InputDispatcher`) | `core/.../input/InputModels.kt` | **Core implemented & unit-tested** (`:core:test`) | 4 unit tests (`InputDispatcherTest.kt`) |
| Adaptive RAM Manager (`AdaptiveRamManager`) | `core/.../memory/AdaptiveRamManager.kt` | **Core implemented & unit-tested** (`:core:test`) | 5 unit tests (`AdaptiveRamManagerTest.kt`) |
| Performance & Backend Advisor + `FpsTracker` | `core/.../performance/PerformanceEngine.kt` | **Core implemented & unit-tested** (`:core:test`) | 4 unit tests (`PerformanceEngineTest.kt`) |
| Shortcut Validator (`ShortcutValidator`) | `core/.../shortcut/ShortcutValidator.kt` | **Core implemented & unit-tested** (`:core:test`) | Tested in `ImportCoordinatorAndShortcutTest.kt` |
| Physical Input Bridge (`AndroidInputBridge`, `SessionWorkspaceScreen`) | `app/.../input/AndroidInputBridge.kt`, `app/.../ui/screens/SessionWorkspaceScreen.kt` | **Implemented; CI compiled & linted; unverified on device** | Handles USB/BT keyboards, mice, hover, wheel, double-click, drag, API 26+ pointer capture, Compose `onPreviewKeyEvent`; 0 Android UI/instrumented tests |
| Floating Input Ball, Keyboard, Trackpad, Special Keys | `app/.../ui/input/`, `app/.../overlay/SystemOverlayBallController.kt` | **Implemented; CI compiled & linted; unverified on device** | In-workspace draggable translucent Compose ball + 5-tab panel + optional `SYSTEM_ALERT_WINDOW` system ball |
| Hardware, GPU, Thermal & Vulkan JNI Probes | `app/.../hardware/`, `app/src/main/cpp/vulkan_probe.cpp` | **Implemented; CI compiled & linted; unverified on device** | Uses real Android APIs (`ActivityManager`, `PowerManager`, EGL10/GLES20, Vulkan JNI) |
| Library, Details, Monitor & Settings Screens + Preferences | `app/.../ui/screens/`, `app/.../data/AppPreferencesRepository.kt` | **Implemented; CI compiled & linted; unverified on device** | Jetpack Compose Material 3 + DataStore persistence |
| Home-Screen Pinned Shortcuts (`ShortcutHelper`, `MainActivity`) | `app/.../shortcut/ShortcutHelper.kt`, `app/.../MainActivity.kt` | **Implemented; CI compiled & linted; unverified on device** | `ShortcutManagerCompat` pin + launch + missing-profile error dialog |
| Native Runtime Component Packages (`Wine`, `Box64`, `Box86`, `Mesa`, `DXVK`, `X11`) | `docs/RUNTIME_INTEGRATION.md` | **Missing / Not bundled** | Directory & environment architecture ready; binary archives and X11-to-Android surface bridge remain to be integrated |

---

## CI Breakdown (`./gradlew :core:test :app:lintDebug :app:assembleDebug`)

- **`:core:test`**: **30 unit tests** passing on JVM in CI.
- **`:app:lintDebug`**: Passing with `abortOnError = true` (including NDK/CMake native build for `vulkan_probe`).
- **`:app:assembleDebug`**: Passing in CI; APK builds cleanly.
- **`:app` unit / instrumented tests**: **0** tests currently in `app/src/test` or `app/src/androidTest`.
- **On-device runtime / hardware runs**: **Not yet executed** — no physical Android APK install, Wine/Box64 launch, physical peripheral testing, or home-screen shortcut pinning test has been performed in this repository cycle.

---

## KnownApps Honesty Ledger

- **Confirmed working (`CONFIRMED_WORKING`)**: **0** applications.
- **Unsupported (`UNSUPPORTED`)**: `Visual Studio`, `OBS Studio` (recorded in `KnownApps`).
- **Not tested (`NOT_TESTED`)**: All other **14** cataloged profiles (`Notepad++`, `7-Zip`, `SumatraPDF`, `PuTTY`, `Visual Studio Code`, `Android Studio`, `IntelliJ IDEA`, `PyCharm`, `Obsidian`, `GIMP`, `Paint.NET`, `Krita`, `VLC Media Player`, `Microsoft Office`).
