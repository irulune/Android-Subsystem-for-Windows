# Changelog

All notable repository changes are documented below. Commit hashes refer to `https://github.com/irulune/WinDroid` (`main`).

## Unreleased (PR #4) — Automatic runtime setup

- Added **Automatic Setup** beside the existing **Manual Setup** in Settings. It scans the device, checks Termux's signed package lists, shows what it will download (versions, sizes, trust level) and, after confirmation, downloads, verifies, installs, tests and (with consent) activates a Hangover runtime. Manual import is unchanged; both share one registry.
- New `core/.../deps/` package: `DebianVersion`, an OpenPGP clear-sign verifier with a pinned Termux key, `Release`/`Packages`/`Depends` parsers, a JSON source catalog, a device-aware resolver (no Turnip on Mali; ARM64, API 29+ and storage blockers), a resumable `Downloader` (HTTPS only, Range resume, backoff, size and storage limits, mandatory SHA-256), a hardened `.deb` extractor, an atomic `SetInstaller` with rollback, `DependencyRegistry` and `SetupManager`.
- Runtime: `RuntimeDirectoryLayout.activeHangover()`, a Hangover-aware `WineEnvironmentBuilder` (default parameter, so manual layouts behave as before), `HangoverSelfTest` (`wine --version`), status and required components follow the active set.
- App: `RuntimeSetupScreen`, `AutomaticSetupController`, `SetupService` (foreground notification), APK hand-off through `FileProvider`, `INTERNET` / `FOREGROUND_SERVICE` / `REQUEST_INSTALL_PACKAGES`; Auto Backup excludes `runtime/sets`, `downloads` and `staging`.
- Setup survives interruptions: verified package lists are saved for a week (and verified again on every use, with a Refresh option); the set id is derived from the plan so an install killed in the background resumes from its downloaded files and unpacked packages; a complete set already on disk is adopted instead of installed again; the foreground service is sticky, holds a wake lock and resumes automatically (three attempts); cancel keeps progress; stale staging and download files are cleaned up.
- **First phone run, and the fix**: the runtime installed and Hangover Wine started from app storage, then failed on its Termux-hard-coded server directory. Automatic Setup now installs `proot` and runs Wine through it (Termux's prefix bound to the installed set, Termux's temp folder bound to ours). The start-up check starts and stops a Wine server and retries without seccomp acceleration if needed. Sets installed earlier are marked out of date and refused with a clear message, and "same Wine, different components" is offered as an update. Not yet re-tested on a phone.
- Docs: `docs/DEPENDENCY_SOURCES.md` (research) and `docs/DEPENDENCY_MANAGER.md`.
- Verification: CI run `48982534477` (`:core:test`, `:app:lintDebug`, `:app:assembleDebug`) passed on `dc6494c`. **Tried once on a phone (see above); the display server cannot be started from WinDroid yet.**

## Unreleased — Launch the ASW website on GitHub Pages

- Added `.github/workflows/pages.yml`: stages `docs/index.html`, `docs/styles.css`, `docs/app.js`, and `docs/assets/` into `_site/`, checks that every local `src`/`href` in `index.html` resolves, uploads the Pages artifact (`actions/upload-pages-artifact@v5`), and, on `main` and manual runs only, deploys it with `actions/deploy-pages@v5` (least-privilege permissions, serialized deployments).
- Pull requests that touch the site files run the build and check job only; they never deploy.
- Requires the one-time repository setting **Settings → Pages → Source: GitHub Actions**. Live deployment is **not yet verified**: it can only be confirmed by the first successful deploy job after merge.
- Redesigned the website (`docs/index.html`, `docs/styles.css`, `docs/app.js`): one primary call to action, a blue / near-black / white identity with a coherent dark mode, a small pixel-art droid, and the demo rebuilt as a five-step installer walkthrough (import, inspect and confirm, isolated prefix, runtime, launch). Every step carries a tag (*Implemented, unit-tested*, *Implemented, unverified on a device* or *Not bundled*) that mirrors `PROJECT_STATUS.md`, and the desk is labelled as a browser simulation. Drag, focus and stacking, maximize, minimize to the ASW ball, restore and close are preserved, and every window now has a corner grip for resizing with mouse, pen or touch. Still plain HTML, CSS and JS; nothing under `docs/assets/` changed.

## `69d42cf` & `ccc1445` & `aca6dd5` — Tablet UI, Settings Crash Fix & Monochrome Brand Asset (CI Run `48061872028` Passed)

- Fixed `Settings` tab crash (`IllegalStateException` from nesting `InputQuickSettingsPanel`'s `verticalScroll` inside `SettingsAndDiagnosticsScreen`'s scrollable `Column`) by introducing `scrollable: Boolean = true`, bounding scrollable quick-settings height inside the floating ball (`300 dp`), guarding `Settings.canDrawOverlays`, and moving runtime provisioning refresh onto `Dispatchers.IO`.
- Added responsive Tablet UI in `MainActivity.kt` (`NavigationRail` at `screenWidthDp >= 600`, master-detail split-pane `LibraryScreen` + `AppDetailsScreen` at `screenWidthDp >= 840`) and centered max-width (`840 dp`) settings cards.
- Uploaded optimized monochrome ASW emblem asset to `docs/assets/asw-monochrome.jpg`.

## `d7a742d` — ASW Website (`docs/`)

- Added responsive dark/light monochrome ASW website (`docs/index.html`, `docs/styles.css`, `docs/app.js`) with an interactive draggable/minimizable window & floating-ball preview.

## `ace9639` & `284840e` & `bcd0f1a` & `c572466` — ASW Rebrand, Window Manager, Floating Ball Switcher & Runtime Provisioner (CI Run `48042940675` Passed)

- Rebranded app UI, adaptive launcher icon (`ic_launcher_foreground.xml`), `AswTheme` dark/light obsidian palette (with DataStore persistence), and `SystemOverlayBallController` badge to **Android Subsystem for Windows (ASW)**.
- Added `DesktopWindowManager` (`:core`) and `DesktopWindowCard` (`:app`) with macOS-inspired traffic-light controls, aspect-ratio vs free-resize modes, multi-window focus/Z-order, and minimize/restore state preservation (`WindowManagerAndBallTest.kt`, 6 unit tests).
- Extended `FloatingInputOverlay` with minimized counter badge and `Apps` switcher hosting active/minimized windows alongside Keyboard, Trackpad, Special Keys, and Quick Settings.
- Added `RuntimeProvisioner` (`:core`) and Settings `.zip` runtime importer enforcing SHA-256, Zip-Slip, and ELF `EM_AARCH64` verification with MediaTek/Mali-safe plans (`RuntimeProvisionerTest.kt`, 2 unit tests).
- Fixed recursive Kotlin type inference in `WinDroidContainer` and startup/cancellation synchronization in `InstallerCoordinator`.

## `61b63e5` — Windows Installer, Per-App Wine Prefixes & Post-Install Discovery (CI Run `48034144257` Passed)

- Added `WinePrefixManager`, `PrefixExecutableScanner`, `InstallerCoordinator`, and `PeResourceExtractor` for confirmation-gated `.exe` / `.msi` installer execution, isolated per-app prefixes (plus opt-in explicit shared prefixes), `.rsrc` icon extraction, live/persisted logs, cancellation/timeout handling, duplicate install prevention, and multi-session `ManagedWindowsRuntime`.
- Added 5 unit tests in `InstallerAndDiscoveryTest.kt`.

## `b9e81f2` & `2e11285` — Account 3 Phase 1 Baseline (CI Runs `48030179597` & `48029329270` Passed)

- Completed physical/virtual input pipeline, `FloatingInputOverlay`, `AdaptiveRamManager`, `PerformanceAdvisor`, `FpsTracker`, hardware/Vulkan JNI probes, home-screen shortcuts, and initial documentation sync (`30` `:core:test` unit tests).

## `07d944d` — Confirmed Baseline (Accounts 1 & 2, CI Run `48007794929` Passed)

- Established `:core` and `:app` Gradle build with AGP `9.5.3`, Kotlin `2.4.21`, `compileSdk 37.1`, `minSdk 26`, `targetSdk 28`, CI workflow, and initial `:core` foundation.
