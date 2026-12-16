# Android Subsystem for Windows (ASW) — Technical Handoff

## 1. Repository & Checkpoint Summary

- **Repository**: `https://github.com/irulune/WinDroid` (Owner: `irulune`, Public, Branch: `main`)
- **Android Package**: `io.github.irulune.windroid` (kept intact for upgrade/shortcut compatibility; UI & docs rebranded to **Android Subsystem for Windows (ASW)**)
- **Prior Baseline Checkpoint**: `b9e81f27ea7da499cc8e87e41234a256a2cb4a05` (CI run `48030179597`)
- **Latest Verified Code, Asset & CI Commit**: `69d42cf2f7e439a97a06a6f2bb412508de0a0088`
  - **CI Run**: [`48061872028`](https://github.com/irulune/WinDroid/actions/runs/48061872028) (`status=completed`, `conclusion=success`)
  - **Prior `:core:test` Full Report**: CI run [`48042940675`](https://github.com/irulune/WinDroid/actions/runs/48042940675) (`ace9639` — `:core:test` **43** unit tests passed, 0 failures, 0 skipped; `:app:lintDebug` 0 issues; `:app:assembleDebug` built cleanly)

---

## 2. Features Completed (Code & CI Status)

### 2.1 Windows Installers, Per-App Prefixes & Executable Discovery
- **`WinePrefixManager`, `PrefixExecutableScanner`, `InstallerCoordinator`, `PeResourceExtractor`** (`:core`):
  - Supports confirmation-gated `.exe` (Wine direct), `.msi` (`msiexec /i`), and portable `.exe` imports.
  - Creates isolated per-app prefixes under `filesDir/prefixes/<id>` with `.asw-prefix.json` ownership metadata; supports explicit opt-in prefix sharing (`PrefixSharingMode.SHARED_EXPLICIT`) and safe uninstall preserving shared/unrelated prefixes.
  - Captures live installer logs (persisted to `filesDir/logs/`), supports cancellation (`CoroutineStart.LAZY` + startup handshake + process teardown) and timeouts, blocks duplicate concurrent installs, preserves imported files on failure/cancel, scans `drive_c` post-install to rank candidate executables (deprioritizing uninstallers/crash reporters), extracts PE `.rsrc` icons, and allows manual executable switching.

### 2.2 macOS-Inspired Desktop Window Manager & Floating Ball Switcher
- **`DesktopWindowManager`** (`:core`) & **`DesktopWindowCard`** (`:app`):
  - Rounded desktop window frames with dark (`obsidian`) and light (`clean slate`) themes persisted via DataStore.
  - macOS-inspired traffic-light titlebar buttons (red close/terminate, yellow minimize-to-ball, green maximize/restore).
  - Titlebar drag, fixed-aspect-ratio vs free-resize handles, multi-window focus & Z-order bringing clicked windows to front, and synchronization with `ManagedWindowsRuntime.sessions`.
- **`FloatingInputOverlay` & `SystemOverlayBallController`**:
  - `ASW` badge with minimized-window counter pill.
  - `Apps` tab (`MinimizedAndRunningAppsPanel`) lists open and minimized windows with restore/focus/minimize/close actions without losing running session state, while preserving `Keyboard`, `Trackpad`, `Special`, `Settings`, and `Hide Ball`.

### 2.3 Reproducible Runtime Provisioning & Tablet / Settings UI
- **`RuntimeProvisioner`** (`:core`) & **`SettingsAndDiagnosticsScreen`** (`:app`):
  - MediaTek/Mali-aware provisioning plan (ARM64 Wine WoW64 + Box64 + Mesa/GL + X11 bridge; DXVK marked optional/skip unless Vulkan + BC texture compression are supported).
  - Imports runtime `.zip` packages via Android SAF with SHA-256 checksum calculation, Zip-Slip traversal rejection, and ELF `EM_AARCH64` binary checks.
  - Fixed `Settings` tab nested-scroll crash (`IllegalStateException`) by making `InputQuickSettingsPanel(..., scrollable = false)` inside the scrollable Settings screen and running `buildProvisioningPlan` on `Dispatchers.IO`.
- **Responsive Tablet UI (`MainActivity.kt`)**:
  - `NavigationRail` on screens `screenWidthDp >= 600`.
  - Master-detail two-pane `LibraryScreen` + `AppDetailsScreen` inspector on `screenWidthDp >= 840`.
  - Centered `840 dp` max-width settings layout on tablets.

### 2.4 Branding & Professional Website (`docs/`)
- Website redesign (proposed in a PR from `site/windroid-redesign`, not merged): one primary call to action, blue / near-black / white identity with dark mode, a pixel-art droid, and a five-step installer walkthrough whose tags mirror `PROJECT_STATUS.md`. The window desk is explicitly a browser simulation; no Windows code runs on the page. It goes live only through the Pages workflow after a merge to `main`.
- Generated monochrome obsidian emblem (`docs/assets/asw-monochrome.jpg` + `ic_launcher_foreground.xml`).
- Built responsive GitHub-Pages-ready site (`docs/index.html`, `docs/styles.css`, `docs/app.js`) with dark/light toggle and interactive draggable/minimizable window & floating-ball preview.
- Added `.github/workflows/pages.yml` to launch the site on GitHub Pages (PRs: build + local-reference check; `main` and manual runs: deploy via `actions/deploy-pages@v5`). **Unverified until the first successful deploy**; the repository's Pages source must be set to **GitHub Actions** once (Settings → Pages).

---

### 2.5 Automatic Runtime Setup (PR #4, branch `feat/auto-setup`)
- **What exists**: see [docs/DEPENDENCY_MANAGER.md](docs/DEPENDENCY_MANAGER.md). `core/.../deps/` (verification, resolver, downloader, installer, registry, `SetupManager`), the Hangover integration in `core/.../runtime/`, and `RuntimeSetupScreen` plus `setup/` in the app.
- **Verified in CI** (run `48982534477`): `:core:test`, `:app:lintDebug`, `:app:assembleDebug`.
- **Tried on one phone (2026-12-15)**: the runtime installed, activated and Wine started from app storage; Wine then failed on its Termux-hard-coded server directory. Fixed by running Wine under `proot` (see docs/DEPENDENCY_MANAGER.md, "What the first phone run showed"), **not yet re-tested**. Still unverified: proot itself on a device, the foreground service, the APK hand-off.
- **Interruptions**: package lists are saved for 7 days (`PackageListCache`, re-verified on use); set ids are derived from the plan; `SetInstaller` keeps per-package progress in `staging/<id>/.windroid-progress`; `SetupManager` keeps `setup-pending.json` until an install finishes, fails or is cancelled. A killed process leaves it behind, and `SetupService` (sticky) resumes it up to three times. Still untested on a device.
- **Not implemented**: starting Termux:X11's server from WinDroid and pointing Wine at it; DXVK; Turnip and hardware graphics; relocating Termux paths inside text files.
- **Next steps**: (1) re-run Automatic Setup on the phone (the old set has no proot) and read the start-up check message; (2) design the display path (the server is built with TCP support, but Termux's X libraries look in Termux's own socket folder); (3) only then widen the catalog.

## 3. What Remains Missing or Unverified

1. **Bundled Native Runtime Binaries & Live X11 Surface Bridge**:
   - Wine WoW64, Box64, Mesa/GL, and X11 Android display bridge archives are not shipped inside the APK yet (users/developers can import `.zip` packages via **Settings -> ARM64 Runtime Integration**).
   - Once real ARM64 X11/Wine display components are imported, connect the real surface presenter (`SurfaceView` + Choreographer) to `FpsTracker.recordFrame(...)` and attach an `InputEventSink` from X11/Wine IPC to `InputDispatcher`.
2. **Physical Android Hardware Verification & `:app` Tests**:
   - **No physical Android hardware tests were executed** in this workspace. Verify on real hardware: Settings tab stability, Tablet `NavigationRail` & two-pane Library, physical keyboard/mouse + floating ball ergonomics, `WindowManager` overlay mode, Wine installer execution, and Vulkan/GLES probes on MediaTek Mali.
   - `:app` has **0** unit or instrumented tests (`:core` has **43** JVM unit tests).

---

## 4. Known Constraints

- **`targetSdk = 28` MUST remain pinned** for W^X native execution from app-private storage (see [docs/adr/0001-target-sdk-28.md](docs/adr/0001-target-sdk-28.md)).
- **`material-icons-core` only**: Do not use `material-icons-extended` symbols in `:app`.
- **Compose nested scrolling**: Never place an unbounded `.verticalScroll(...)` child inside a vertically scrolling `Column` without bounded height or `scrollable = false`.
- Automatic Setup downloads about 350 MB and installs about 2.7 GB. It needs HTTPS access to `packages.termux.dev` and `api.github.com`, and a correct phone clock (index dates are checked).
- The pinned Termux signing key is compiled into `TrustedKeys`; a key rotation needs an app update.
