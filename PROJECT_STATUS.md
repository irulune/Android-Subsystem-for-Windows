# Android Subsystem for Windows (ASW) — Project Status

- **Repository**: `https://github.com/irulune/WinDroid` (`main`)
- **Prior Verified Checkpoint**: `b9e81f27ea7da499cc8e87e41234a256a2cb4a05` (CI run `48030179597` — passed)
- **Latest Verified CI Build (Code + Tablet UI + Settings Fix + Monochrome Asset)**: `69d42cf2f7e439a97a06a6f2bb412508de0a0088` (CI run [`48061872028`](https://github.com/irulune/WinDroid/actions/runs/48061872028) — `conclusion=success`)
- **Verified `:core:test` Report Inspection**: CI run [`48042940675`](https://github.com/irulune/WinDroid/actions/runs/48042940675) (`ace9639` — **43** `:core:test` unit tests passed, 0 failures, 0 skipped; **0** lint issues)

---

## Verification Matrix

| Subsystem | Source Location | Verification State | Notes |
| :--- | :--- | :--- | :--- |
| PE / MSI Inspection (`PeInspector`) | `core/.../executable/PeInspector.kt` | **Implemented & unit-tested** (`:core:test`) | 5 unit tests (`PeInspectorTest.kt`) |
| PE `.rsrc` Icon Extraction (`PeResourceExtractor`) | `core/.../executable/PeResourceExtractor.kt` | **Implemented & unit-tested** (`:core:test`) | Tested in `InstallerAndDiscoveryTest.kt` |
| App Import, Storage & Duplicate Check (`ExecutableImporter`, `ImportCoordinator`, `JsonAppLibrary`) | `core/.../importing/`, `core/.../library/` | **Implemented & unit-tested** (`:core:test`) | 6 unit tests across `ImporterAndLibraryTest.kt` (5) & `ImportCoordinatorAndShortcutTest.kt` (1) |
| Windows Installer, Wine Prefix Manager & Prefix Discovery | `core/.../installer/` | **Implemented & unit-tested** (`:core:test`) | 5 unit tests (`InstallerAndDiscoveryTest.kt`); covers confirmation gating, `.exe`/`.msi`, live logs, cancel/non-zero exit, shared prefix uninstall safety |
| macOS-Inspired Desktop Window Manager (`DesktopWindowManager`) | `core/.../window/DesktopWindowManager.kt` | **Implemented & unit-tested** (`:core:test`) | 6 unit tests (`WindowManagerAndBallTest.kt`); focus/Z-order, aspect-ratio vs free resize, minimize/restore, exit cleanup |
| Reproducible Runtime Provisioning (`RuntimeProvisioner`) | `core/.../runtime/RuntimeProvisioner.kt` | **Implemented & unit-tested** (`:core:test`) | 2 unit tests (`RuntimeProvisionerTest.kt`); MediaTek/Mali plan + SHA-256 / Zip-Slip / ELF `EM_AARCH64` validation |
| Automatic Runtime Setup: signed index check, resolver, downloader, installer, registry (`SetupManager`) | `core/.../deps/` | **Implemented & unit-tested** (`:core:test`, CI run `48982534477`) | 75 tests against a fake signed repository and the real Termux index and closure fixtures; **never run against the live repositories from a device** |
| Hangover runtime integration (`HangoverRuntime`, launch, status, start-up check) | `core/.../runtime/HangoverRuntime.kt`, `RuntimeLifecycle.kt` | **Implemented & unit-tested; unverified on device** | 12 tests (`HangoverRuntimeTest.kt`); the manual layout behaves exactly as before |
| Automatic / Manual setup screen, foreground service, APK hand-off | `app/.../ui/screens/RuntimeSetupScreen.kt`, `app/.../setup/` | **Implemented; CI compiled & linted; unverified on device** | Starting the display server is **not implemented** |
| Compatibility Assessor & Database (`KnownApps`, `CompatibilityAssessor`) | `core/.../compat/` | **Implemented & unit-tested** (`:core:test`) | 4 unit tests (`CompatibilityTest.kt`); MediaTek/Mali-safe, no apps marked confirmed |
| Runtime Lifecycle Abstraction (`RuntimeLifecycle.kt`, `ManagedWindowsRuntime`) | `core/.../runtime/RuntimeLifecycle.kt` | **Core implemented & unit-tested; native binaries absent** | 2 unit tests (`RuntimeLifecycleTest.kt`); multi-session launch/focus/stop, cleanly returns `RuntimeUnavailable` when Wine/Box64 archives are absent |
| Unified Input Dispatcher (`InputModels.kt`, `InputDispatcher`) | `core/.../input/InputModels.kt` | **Core implemented & unit-tested** (`:core:test`) | 4 unit tests (`InputDispatcherTest.kt`) |
| Adaptive RAM Manager (`AdaptiveRamManager`) | `core/.../memory/AdaptiveRamManager.kt` | **Core implemented & unit-tested** (`:core:test`) | 5 unit tests (`AdaptiveRamManagerTest.kt`) |
| Performance & Backend Advisor + `FpsTracker` | `core/.../performance/PerformanceEngine.kt` | **Core implemented & unit-tested** (`:core:test`) | 4 unit tests (`PerformanceEngineTest.kt`) |
| Shortcut Validator (`ShortcutValidator`) | `core/.../shortcut/ShortcutValidator.kt` | **Core implemented & unit-tested** (`:core:test`) | Tested in `ImportCoordinatorAndShortcutTest.kt` & `InstallerAndDiscoveryTest.kt` |
| Desktop Window Cards, Floating Input Ball & Minimized App Switcher | `app/.../ui/window/DesktopWindowCard.kt`, `app/.../ui/input/FloatingInputOverlay.kt`, `app/.../overlay/` | **Implemented; CI compiled & linted; unverified on device** | Traffic-light controls, drag/resize, dark/light themes, `ASW` counter badge, `Apps` tab restore/close |
| Tablet Responsive UI & Settings Tab Fix | `app/.../MainActivity.kt`, `app/.../ui/screens/SettingsAndDiagnosticsScreen.kt` | **Implemented; CI compiled & linted; unverified on device** | `NavigationRail` (`>= 600 dp`), split-pane Library + Details (`>= 840 dp`), centered settings (`840 dp`), nested-scroll crash resolved (`scrollable = false`) |
| Physical Input Bridge & Hardware/GPU/Thermal Probes | `app/.../input/`, `app/.../hardware/`, `app/src/main/cpp/vulkan_probe.cpp` | **Implemented; CI compiled & linted; unverified on device** | Real Android APIs + Vulkan JNI; 0 `:app` tests |
| Project Branding, Monochrome Emblem & Website | `app/src/main/res/`, `docs/index.html`, `docs/styles.css`, `docs/app.js`, `docs/assets/asw-monochrome.jpg` | **Published to `main` (`69d42cf`)** | Interactive dark/light site + launcher icon rebrand; a redesign of the site is proposed in an open PR (not merged) |
| Website Hosting (GitHub Pages workflow) | `.github/workflows/pages.yml` | **Added in a PR; live deploy unverified** | Builds and checks the site on PRs, deploys from `main`. Needs **Settings → Pages → Source: GitHub Actions**; counts as verified only once the first deploy job succeeds |
| Native Runtime Component Archives (`Wine`, `Box64`, `Mesa`, `X11`) | `docs/RUNTIME_INTEGRATION.md` | **Not bundled in APK** | Provisioning pipeline & `.zip` importer ready; verified ARM64 runtime archives are imported/provisioned by user or follow-up pipeline |

---

## CI Breakdown (`./gradlew :core:test :app:lintDebug :app:assembleDebug`)

- **`:core:test`**: **43 unit tests** passing on JVM in CI (`0` failures, `0` skipped).
- **Automatic runtime setup (PR #4)**: 87 additional `:core:test` cases; CI run `48982534477` passed `:core:test`, `:app:lintDebug` and `:app:assembleDebug` on `dc6494c`. First phone run (2026-12-15): installed, activated, Wine started, then failed on its server directory; the proot fix is pushed and **not yet re-tested**.
- **`:app:lintDebug`**: Passing with `abortOnError = true` (`0` issues, including NDK/CMake native build for `vulkan_probe`).
- **`:app:assembleDebug`**: Passing in CI; APK artifact builds cleanly (~14.97 MB).
- **`:app` unit / instrumented tests**: **0** tests currently in `app/src/test` or `app/src/androidTest`.
- **On-device runtime / hardware runs**: **Not yet executed** — no physical Android APK install, Settings tab runtime verification, Tablet UI inspection, Wine/Box64 launch, or Windows installer execution has been performed on physical hardware in this repository cycle.

---

## KnownApps Honesty Ledger

- **Confirmed working (`CONFIRMED_WORKING`)**: **0** applications.
- **Unsupported (`UNSUPPORTED`)**: `Visual Studio`, `OBS Studio` (recorded in `KnownApps`).
- **Not tested (`NOT_TESTED`)**: All other **14** cataloged profiles (`Notepad++`, `7-Zip`, `SumatraPDF`, `PuTTY`, `Visual Studio Code`, `Android Studio`, `IntelliJ IDEA`, `PyCharm`, `Obsidian`, `GIMP`, `Paint.NET`, `Krita`, `VLC Media Player`, `Microsoft Office`).
