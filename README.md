# WinDroid

**WinDroid** is a native Android application for importing and running individual Windows desktop applications (`.exe` / `.msi`) on ARM64 Android devices — designed as an application runner rather than a full Windows desktop replacement.

WinDroid targets mid-range ARM64 hardware, with **6 GB RAM MediaTek (`aarch64`)** devices as a first-class reference target rather than assuming Qualcomm Adreno / Turnip drivers.

---

## Key Architecture & Features

- **Core Pure-JVM Engine ([`core/`](core/))**: Zero Android framework dependencies so core logic is fast to unit-test in CI:
  - **PE & MSI Inspection (`PeInspector`)**: Identifies PE / PE32+, x86 vs x64 vs ARM64, `.NET` assemblies, console/GUI subsystems, and NSIS / Inno Setup / InstallShield installers.
  - **Import & Duplicate Protection (`ExecutableImporter`, `ImportCoordinator`, `JsonAppLibrary`)**: Copies `.exe` / `.msi` binaries into app-private storage, checks free space, detects filename & SHA-256 duplicates, and atomically persists profiles with corrupt-library backup recovery.
  - **Honest Compatibility Assessment (`KnownApps`, `CompatibilityAssessor`)**: Evaluates CPU/ABI (x86/x64 emulation requirements, missing 32-bit host ABI / WoW64 considerations), Vulkan & OpenGL ES capabilities, `.NET` dependencies, and 6 GB RAM pressure without overclaiming unverified compatibility.
  - **Runtime Lifecycle Abstraction (`RuntimeLifecycle.kt`)**: Manages `RuntimeDirectoryLayout` (`filesDir/runtime/{wine,box64,box86,mesa_gl,dxvk,x11_server}`, `filesDir/prefixes/<id>`, `filesDir/tmp`, `filesDir/logs`), builds `WineEnvironmentBuilder` environment variables (MediaTek/Mali-aware renderer selection, WoW64, Box64 Dynarec flags), checks binary readiness cleanly, and isolates launch/output/exit handling in `ManagedWindowsRuntime`. See [docs/RUNTIME_INTEGRATION.md](docs/RUNTIME_INTEGRATION.md).
  - **Unified Desktop Input Pipeline (`InputModels.kt`, `InputDispatcher`)**: Single event stream unifying physical keyboard/mouse and virtual controls (`DesktopKey` with X11 keysyms & Win32 VK codes, modifier locking & release-all, focus-loss safety reset, double-click/drag/scroll, and auto-hide floating ball arbitration).
  - **Thermometer-Style Adaptive RAM Manager (`AdaptiveRamManager`)**: Models 6 GB headroom continuously across `NORMAL`, `ELEVATED`, `HIGH`, and `CRITICAL` levels with `Battery Saver`, `Balanced`, and `Performance` profiles, responding to Android `ComponentCallbacks2` memory trims without allocating artificial/fake RAM.
  - **Performance & Graphics Advisor (`PerformanceEngine.kt`)**: Selects `DXVK 2.x`, `DXVK 1.10`, `WineD3D (Vulkan)`, `WineD3D (OpenGL ES)`, or software fallback based on real Vulkan/BC-compression and OpenGL ES probes; sets 30 FPS (general) / 60 FPS (creative) goals; scales resolution under thermal/RAM pressure; and tracks only real observed frame timestamps via `FpsTracker`.
  - **Shortcut Validation (`ShortcutValidator`)**: Validates pinned shortcut profile IDs and executable presence on disk before launch.

- **Native Android App ([`app/`](app/))**:
  - **Material 3 Compose UI (`ui/screens/`)**: Library search & category filters, `.exe`/`.msi` SAF importer & compatibility preview, per-app configuration details, live Hardware & RAM Thermometer monitor, Diagnostics & Error Log viewer, and an active Session Workspace.
  - **Physical Input & Workspace Capture (`AndroidInputBridge`, `SessionWorkspaceScreen`)**: USB/Bluetooth keyboard (`F1–F12`, modifiers, arrows, shortcuts), mouse hover/buttons/double-click/drag/wheel scroll, optional Android API 26+ pointer capture, and `InputManager.InputDeviceListener` hot-plug tracking.
  - **Floating Input Ball & Overlays (`FloatingInputOverlay`, `SystemOverlayBallController`)**: Draggable, translucent, resizable, opacity-adjustable, hideable/reopenable floating ball opening a 5-action panel (Virtual QWERTY Keyboard, Virtual Trackpad with tap-to-click/drag lock/scroll, Special Keys grid, Input Quick Settings, Hide Ball) plus optional `SYSTEM_ALERT_WINDOW` system overlay mode.
  - **Hardware, GPU & Thermal Telemetry (`AndroidHardwareMonitor`, `VulkanProbe` JNI)**: Live sampling of `ActivityManager.MemoryInfo`, app PSS, `Process.getElapsedCpuTime()`, API 29+ `PowerManager` thermal status & `/sys/class/thermal` temperature fallback, SoC/CPU ABI properties, EGL10/GLES20 offscreen GPU probe, and native Vulkan 1.1/1.3 & BC-compression JNI probing.
  - **Home-Screen Shortcuts (`ShortcutHelper`)**: Pins individual Windows app profiles via `ShortcutManagerCompat` and surfaces clear error dialogs if a pinned app or its executable was removed.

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
- [docs/adr/0001-target-sdk-28.md](docs/adr/0001-target-sdk-28.md) — ADR explaining `targetSdk = 28`
