# Android Subsystem for Windows (ASW)

> Repository: `https://github.com/irulune/WinDroid` · Android package: `io.github.irulune.windroid` (preserved for backwards compatibility)

**Android Subsystem for Windows (ASW)** is a native Android application for importing, installing, managing, and running individual Windows desktop applications (`.exe` / `.msi`) on ARM64 Android devices — designed as a per-application subsystem runner rather than a full Windows Explorer desktop replacement.

ASW targets mid-range ARM64 hardware, with **6 GB RAM MediaTek (`aarch64`)** devices as a first-class reference target rather than assuming Qualcomm Adreno / Turnip drivers, and adapts cleanly across phones and tablets (`NavigationRail` at `>= 600 dp`, split-pane Library + Inspector at `>= 840 dp`).

---

## Key Architecture & Features

- **Core Pure-JVM Engine ([`core/`](core/))**: Zero Android framework dependencies so core logic is fast to unit-test in CI:
  - **PE & MSI Inspection & Icon Extraction (`PeInspector`, `PeResourceExtractor`)**: Identifies PE / PE32+, x86 vs x64 vs ARM64, `.NET` assemblies, console/GUI subsystems, NSIS / Inno Setup / InstallShield installers, and extracts `.rsrc` `RT_ICON` PNG/ICO icons.
  - **Windows Installer & Per-App Wine Prefixes (`InstallerCoordinator`, `WinePrefixManager`, `PrefixExecutableScanner`)**: Confirmation-gated `.exe` (Wine direct) and `.msi` (`msiexec /i`) installer execution into isolated per-app prefixes (`drive_c`), optional explicit opt-in prefix sharing, post-install executable discovery & ranking, manual executable switching, live/saved logs, cancellation/timeout recovery, and safe uninstall.
  - **Import & Duplicate Protection (`ExecutableImporter`, `ImportCoordinator`, `JsonAppLibrary`)**: Copies `.exe` / `.msi` installers or portable binaries into app-private storage, checks free space, detects filename & SHA-256 duplicates, and atomically persists profiles with corrupt-library backup recovery.
  - **Honest Compatibility Assessment (`KnownApps`, `CompatibilityAssessor`)**: Evaluates CPU/ABI (x86/x64 emulation requirements, missing 32-bit host ABI / WoW64 considerations), Vulkan & OpenGL ES capabilities, `.NET` dependencies, and 6 GB RAM pressure without overclaiming unverified compatibility.
  - **Runtime Lifecycle & Reproducible Provisioning (`RuntimeLifecycle.kt`, `RuntimeProvisioner.kt`)**: Manages `RuntimeDirectoryLayout` (`filesDir/runtime/{wine,box64,box86,mesa_gl,dxvk,x11_server}`, `filesDir/prefixes/<id>`, `filesDir/tmp`, `filesDir/logs`), MediaTek/Mali-safe provisioning plans, SHA-256 / Zip-Slip / ELF `EM_AARCH64` `.zip` package validation, and `ManagedWindowsRuntime` multi-session launch/focus/termination. See [docs/RUNTIME_INTEGRATION.md](docs/RUNTIME_INTEGRATION.md).
  - **Automatic Runtime Setup (`core/.../deps/`)**: Finds, downloads, verifies and installs a Hangover runtime (ARM64 Wine with built-in x86 emulation) from Termux's signed repositories: OpenPGP-checked package lists with a pinned key, freshness and rollback checks, resumable SHA-256-verified downloads, hardened `.deb` extraction, atomic install with rollback, a `wine --version` start-up check and explicit version switching. Manual Setup stays available. See [docs/DEPENDENCY_MANAGER.md](docs/DEPENDENCY_MANAGER.md). **Early phone testing: Wine starts, but programs that need a window cannot run yet.**
  - **macOS-Inspired Window Manager (`DesktopWindowManager`)**: Tracks multi-window bounds, Z-order, focus, dark/light theme support, fixed aspect-ratio vs free-resize modes, minimize/restore state preservation, and process-exit cleanup.
  - **Unified Desktop Input Pipeline (`InputModels.kt`, `InputDispatcher`)**: Single event stream unifying physical keyboard/mouse and virtual controls (`DesktopKey` with X11 keysyms & Win32 VK codes, modifier locking & release-all, focus-loss safety reset, double-click/drag/scroll, and auto-hide floating ball arbitration).
  - **Thermometer-Style Adaptive RAM Manager (`AdaptiveRamManager`)**: Models 6 GB headroom continuously across `NORMAL`, `ELEVATED`, `HIGH`, and `CRITICAL` levels with `Battery Saver`, `Balanced`, and `Performance` profiles, responding to Android `ComponentCallbacks2` memory trims without allocating artificial RAM.
  - **Performance & Graphics Advisor (`PerformanceEngine.kt`)**: Selects `DXVK 2.x`, `DXVK 1.10`, `WineD3D (Vulkan)`, `WineD3D (OpenGL ES)`, or software fallback based on real Vulkan/BC-compression and OpenGL ES probes; sets 30 FPS (general) / 60 FPS (creative) goals; scales resolution under thermal/RAM pressure; and tracks only real observed frame timestamps via `FpsTracker`.
  - **Shortcut Validation (`ShortcutValidator`)**: Validates pinned shortcut profile IDs and executable presence (both portable `.exe` and installed prefix executables) before launch.

- **Native Android App ([`app/`](app/))**:
  - **Material 3 Compose & Tablet UI (`MainActivity`, `ui/screens/`, `AswTheme`)**: Monochrome obsidian dark/light palette, adaptive `NavigationRail` (`>= 600 dp`) and split-pane Library + App Details (`>= 840 dp`), SAF `.exe`/`.msi` installer workflow, per-app installation progress & logs, runtime `.zip` importer, live Hardware & RAM Thermometer monitor, and Diagnostics & Error Log viewer.
  - **Desktop Workspace & Floating Input Ball (`DesktopWindowCard`, `FloatingInputOverlay`, `SystemOverlayBallController`)**: Draggable rounded windows with macOS-inspired traffic-light controls (close/minimize/maximize), resizable/aspect-locked frames, and an `ASW` floating ball showing a minimized-window counter badge and `Apps` switcher alongside Keyboard, Trackpad, Special Keys, and Quick Settings.
  - **Physical Input & Workspace Capture (`AndroidInputBridge`, `SessionWorkspaceScreen`)**: USB/Bluetooth keyboard (`F1–F12`, modifiers, arrows, shortcuts), mouse hover/buttons/double-click/drag/wheel scroll, optional Android API 26+ pointer capture, and `InputManager.InputDeviceListener` hot-plug tracking.
  - **Hardware, GPU & Thermal Telemetry (`AndroidHardwareMonitor`, `VulkanProbe` JNI)**: Live sampling of `ActivityManager.MemoryInfo`, app PSS, `Process.getElapsedCpuTime()`, API 29+ `PowerManager` thermal status & `/sys/class/thermal` temperature fallback, SoC/CPU ABI properties, EGL10/GLES20 offscreen GPU probe, and native Vulkan 1.1/1.3 & BC-compression JNI probing.
  - **Home-Screen Shortcuts (`ShortcutHelper`)**: Pins individual Windows app profiles via `ShortcutManagerCompat` and surfaces clear diagnostic dialogs if a pinned app or its executable was removed.
  - **Runtime Setup Screen (`RuntimeSetupScreen`, `setup/`)**: Automatic Setup or Manual Setup choice in Settings, plan review with sizes and trust levels, progress with cancel and resume, a foreground service so downloads survive leaving the app, and installed-version management.

- **Project Website & Branding ([`docs/`](docs/))**:
  - Responsive GitHub-Pages-ready ASW site (`docs/index.html`, `docs/styles.css`, `docs/app.js`) with a blue, near-black and white identity and an interactive draggable, resizable and minimizable window and floating-ball simulation (labelled as a simulation; no Windows code runs on the page). The monochrome emblem stays in `docs/assets/asw-monochrome.jpg`.
  - Launched on GitHub Pages by [`.github/workflows/pages.yml`](.github/workflows/pages.yml): pull requests build and check the site, and pushes to `main` that touch the site files deploy it. Only `docs/index.html`, `docs/styles.css`, `docs/app.js`, and `docs/assets/` are published; the Markdown docs stay in the repository. One-time setup: **Settings → Pages → Build and deployment → Source: GitHub Actions**. The live URL is shown on the workflow's deploy job (expected: <https://irulune.github.io/WinDroid/>).

---

## Requirements & Build

- **Tooling**: Gradle Wrapper, Android Gradle Plugin `9.5.3`, Kotlin `2.4.21`, Java `21`.
- **Android SDK Levels**: `compileSdk = 37.1`, `minSdk = 26` (Android 8.0), `targetSdk = 28` (Android 9 Pie — see [docs/adr/0001-target-sdk-28.md](docs/adr/0001-target-sdk-28.md) for W^X execution rationale).

Run tests, Android Lint, and debug APK build:

```bash
./gradlew :core:test :app:lintDebug :app:assembleDebug --continue --stacktrace
```

---

## Documentation Index

- [PROJECT_STATUS.md](PROJECT_STATUS.md) — Verified feature matrix, CI coverage, and compatibility verification honesty ledger
- [HANDOFF.md](HANDOFF.md) — Current technical handoff, verified checkpoints, limitations, and next steps
- [CHANGELOG.md](CHANGELOG.md) — Milestone history across development accounts
- [AGENTS.md](AGENTS.md) — Architectural rules and AI agent guidelines for this repository
- [docs/RUNTIME_INTEGRATION.md](docs/RUNTIME_INTEGRATION.md) — Wine / Box64 / Box86 / Mesa / DXVK / X11 directory & integration contract
- [docs/DEPENDENCY_MANAGER.md](docs/DEPENDENCY_MANAGER.md) — Automatic runtime setup: flow, trust model, safety rules, version management, limitations
- [docs/DEPENDENCY_SOURCES.md](docs/DEPENDENCY_SOURCES.md) — Where each runtime component comes from, alternatives compared, licenses
- [docs/adr/0001-target-sdk-28.md](docs/adr/0001-target-sdk-28.md) — ADR explaining `targetSdk = 28`
