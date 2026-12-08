# WinDroid Technical Handoff (Post-Account 3)

## 1. Repository & Checkpoint Summary

- **Repository**: `https://github.com/irulune/WinDroid`
- **Owner / Visibility**: `irulune` / Public
- **Branch**: `main`
- **Starting Checkpoint (Account 2)**: `07d944d7451f731a2329dc8abe4e2a272eb0bc74` (CI run `48007794929`)
- **Latest Verified Code & CI Commit (Account 3)**: `2e112857db976cbcb4ebe9131b3b332fb9b211bb`
  - **CI Run**: [`48029329270`](https://github.com/irulune/WinDroid/actions/runs/48029329270) (`status=completed`, `conclusion=success`)
  - **Checks Passed in CI**: `:core:test` (30 tests), `:app:lintDebug` (`lint.abortOnError = true`), `:app:assembleDebug`
  - *(Note: The documentation commit containing these updated Markdown files sits directly on top of `2e11285`.)*

---

## 2. Features Completed (Code & CI Status)

### 2.1 Core Foundation & Runtime Architecture (`:core`)
- **`ImportCoordinator`, `ExecutableImporter`, `JsonAppLibrary`, `PeInspector`**: PE/PE32+/MSI inspection, `.NET` & installer toolkit detection, SAF import staging, free-space check, SHA-256 and filename duplicate detection, atomic JSON library save, corrupt-file backup (`core:test`: 11 tests).
- **`RuntimeLifecycle.kt` (`RuntimeDirectoryLayout`, `WineEnvironmentBuilder`, `SystemRuntimeProcessStarter`, `ManagedWindowsRuntime`)**: Manages Wine prefix & component directory checks (`wine`, `box64`, `box86`, `mesa_gl`, `dxvk`, `x11_server`), builds MediaTek/Mali-aware environment variables (`WINEDLLOVERRIDES`, WoW64 paths, Box64 Dynarec flags), spawns/stops processes, captures process logs, tracks forwarded input count, and returns structured `WinDroidError.RuntimeUnavailable` when native binaries are absent (`core:test`: 2 tests).
- **`KnownApps` & `CompatibilityAssessor`**: Assesses 64-bit vs 32-bit WoW64 ABI support, MediaTek/Mali GPU notes (explicitly avoiding Adreno/Turnip assumptions), Vulkan/OpenGL ES availability, and 6 GB RAM headroom (`core:test`: 4 tests).

### 2.2 Physical Keyboard & Mouse Input System
- **`InputDispatcher` & `InputModels.kt`** (`:core`): Unified event stream (`DesktopInputEvent`), full `DesktopKey` enum with X11 keysyms & Win32 VK codes (`Ctrl`, `Alt`, `Shift`, `Win`, `Esc`, `Tab`, `Enter`, `Backspace`, `Del`, `Ins`, `Home`, `End`, `PgUp`, `PgDn`, arrows, `F1–F12`, alphanumeric/punctuation), modifier one-shot & locked state, `releaseAll()`, focus-loss reset, double-click/drag/scroll (`core:test`: 4 tests).
- **`AndroidInputBridge` & `SessionWorkspaceScreen` & `MainActivity`** (`:app`): `InputManager.InputDeviceListener` USB/Bluetooth hot-plug discovery, physical keyboard mapping (`KEYCODE_DEL` -> Backspace vs `KEYCODE_FORWARD_DEL` -> Delete, modifiers, `F1–F12`), Compose `Modifier.onPreviewKeyEvent` + `WorkspaceInputSurfaceView` key fallbacks, mouse hover/buttons/drag/wheel/double-click via `dispatchGenericMotionEvent` & view touch, API 26+ `OnCapturedPointerListener` pointer capture toggle.

### 2.3 Floating Input Ball & Virtual Controls
- **Floating Input Ball (`FloatingInputOverlay`, `SystemOverlayBallController`)**:
  - Draggable, translucent, size-adjustable (`36–72 dp`), opacity-adjustable (`0.25–1.0`), position-persisted circular ball.
  - Auto-hides cleanly inside the workspace when both physical keyboard & mouse are connected (user-toggleable).
  - Hideable and reopenable inside the workspace via a minimal restore pill.
  - Optional Android `SYSTEM_ALERT_WINDOW` system overlay ball synced with Activity lifecycle (`onStart`/`onStop`/`onDestroy`) and `Settings.canDrawOverlays(context)`.
  - Tap opens a compact 5-section control panel: **Keyboard**, **Trackpad**, **Special**, **Settings**, **Hide Ball**.
- **Virtual Keyboard (`VirtualKeyboardPanel`)**: Interactive QWERTY layout, number row, Space, punctuation, Enter, Backspace, Delete, Tab, Esc, arrows, and modifier keys with tap-to-toggle / long-press-to-lock visual state and **Release Mods**.
- **Virtual Mouse & Trackpad (`VirtualTrackpadPanel`)**: Relative pointer movement scaled by configurable trackpad sensitivity, tap-to-click toggle, drag-lock toggle (`L-Down`), dedicated L/M/R/2x buttons, and vertical scroll strip synced into the exact same cursor/event stream as physical mice.
- **Special Keys Panel (`SpecialKeysPanel`)**: `Ctrl`, `Alt`, `Shift`, `Win`, `Esc`, `Tab`, `Ins`, `Del`, `Home`, `End`, `PgUp`, `PgDn`, `F1–F12`, arrow cluster, quick combo presets (`Ctrl+C`, `Ctrl+V`, `Ctrl+Z`, `Ctrl+S`, `Alt+F4`, `Ctrl+Alt+Del`), modifier locking, and release-all button.

### 2.4 Adaptive RAM Manager
- **`AdaptiveRamManager`** (`:core`) + **`WinDroidApplication` & `AndroidHardwareMonitor`** (`:app`):
  - Thermometer-style pressure gauge (`NORMAL`, `ELEVATED`, `HIGH`, `CRITICAL`) calibrated for 6 GB devices.
  - Three selectable profiles persisted in DataStore (`Battery Saver`, `Balanced`, `Performance`).
  - Responds dynamically to real `ActivityManager.MemoryInfo`, app PSS, and Android `ComponentCallbacks2` trim callbacks (`onTrimMemory` / `onLowMemory`), notifying registered cache trim listeners without allocating artificial/fake RAM (`core:test`: 5 tests).

### 2.5 CPU, GPU, Thermal Monitoring & Performance Optimization
- **`AndroidHardwareMonitor` & `VulkanProbe` JNI**: Samples `ActivityManager` RAM/PSS, CPU process elapsed time & SoC/ABI specs, API 29+ `PowerManager` thermal status + `/sys/class/thermal` temperature fallback, EGL10/GLES20 offscreen renderer/version check, and native C++ Vulkan API/BC-compression detection.
- **`PerformanceAdvisor` & `FpsTracker`**:
  - Chooses `DXVK 2.x`, `DXVK 1.10`, `WineD3D (Vulkan)`, `WineD3D (OpenGL ES)`, or software fallback based on actual device capabilities (never forcing Adreno/Turnip or broken DXVK on MediaTek Mali GPUs).
  - Enforces default FPS goals (**30 FPS** general apps, **60 FPS** creative apps, or user override) and scales resolution + frame-pacing intervals under `MODERATE`/`SEVERE`/`CRITICAL` thermal states or `HIGH`/`CRITICAL` RAM pressure.
  - `FpsTracker` computes real cadence only from actual frame timestamps (`null` / unmeasured when no frames arrive — never fabricated) (`core:test`: 4 tests).

### 2.6 Android Home-Screen Shortcuts
- **`ShortcutHelper`, `ShortcutValidator`, `MainActivity`**: Pins individual Windows app profiles to the Android launcher via `ShortcutManagerCompat`, launches directly into the app's Workspace via `ShortcutHelper.ACTION_LAUNCH_SHORTCUT`, and shows a structured diagnostic dialog + `ErrorLog` entry if the profile or executable no longer exists (`core:test`: 1 test).

---

## 3. What Remains Missing or Unverified

1. **Bundled Native Runtime Binaries (Wine, Box64, Box86, Mesa, DXVK, X11 Server)**:
   - `RuntimeDirectoryLayout` and `docs/RUNTIME_INTEGRATION.md` define the exact expected layout under `filesDir/runtime/`. Those native ARM64 binaries are **not yet packaged or downloaded** in the app, so launching an imported `.exe` cleanly shows `WinDroidError.RuntimeUnavailable` while keeping the input sandbox interactive.
2. **Real X11 / Android Display & Live Process Input IPC**:
   - `ManagedWindowsRuntime` forwards `DesktopInputEvent` lines over stdin/IPC when a process runs and increments `forwardedEventsCount`, and tracks rendered frames when wired to `FpsTracker`. Once an X11 server / Wine Android driver bridge is integrated, connect:
     - XTEST / Win32 input socket consumer to consume `DesktopInputEvent`s from `InputDispatcher.registerSink(...)`.
     - Choreographer / surface swap callback to `WinDroidContainer.fpsTracker.recordFrame(...)` and display surface resolution changes from `PerformancePlan.resolutionScale`.
3. **Physical Device Testing & `:app` Test Suite**:
   - **No physical Android hardware tests were executed** in this workspace. Touch ergonomics of the floating ball, virtual keyboard, trackpad, `SYSTEM_ALERT_WINDOW` behavior, physical USB/Bluetooth mice/keyboards, Vulkan/GLES/thermal probes on MediaTek Mali, and home-screen shortcut pinning must all be verified on a real Android device.
   - `:app` currently has **0** Robolectric or Android instrumented tests (`:core` has 30 JVM unit tests).

---

## 4. Known Issues & Constraints

- **`targetSdk = 28` MUST remain pinned** unless native execution architecture changes (Android 10+ W^X restrictions block loading/executing downloaded binaries from writable app-private storage; see [docs/adr/0001-target-sdk-28.md](docs/adr/0001-target-sdk-28.md)).
- **`androidx.compose.material:material-icons-core` only**: Extended Material icons dependency is intentionally absent to keep APK size small; stick to core icons or inline vector/text labels.
- **32-bit Windows apps on 64-bit-only Android phones**: Many newer MediaTek SoCs ship `arm64-v8a` only (`has32BitSupport = false`). 32-bit Windows binaries therefore depend on Wine WoW64 (`box64`) rather than assuming `box86` can run natively on-device.

---

## 5. Exact Next Steps for Account 4 / Contributors

1. Package or implement an in-app runtime downloader for verified ARM64 builds of **Wine (WoW64)**, **Box64**, **Mesa/Vulkan/OpenGL ES wrappers**, and an **X11 server (e.g., Xwayland/libX11 Android surface bridge)** into `RuntimeDirectoryLayout` paths.
2. Wire an X11 / Win32 input daemon bridge as an `InputEventSink` on `WinDroidContainer.inputDispatcher` so `DesktopInputEvent`s drive the active X11/Wine window directly.
3. Attach the real rendering surface (`SurfaceView` / X11 display presenter) into `SessionWorkspaceScreen` and feed its actual frame swaps into `FpsTracker.recordFrame(System.nanoTime())`.
4. Add `:app` unit/Robolectric tests (`AndroidInputBridge`, `ShortcutHelper`, `AppPreferencesRepository`) and run on-device verification against real Win32 candidates (`Notepad++`, `7-Zip`, `SumatraPDF`) before changing any `KnownApps` status from `NOT_TESTED`.
