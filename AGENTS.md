# Agent & Contributor Guidelines for Android Subsystem for Windows (ASW)

These rules apply to AI agents and human contributors working on `https://github.com/irulune/WinDroid`.

## 1. Product Scope & Hardware Target
- **App-first runner**: ASW (Android package `io.github.irulune.windroid`) installs and runs individual Windows `.exe`/`.msi` apps directly; do not build a full Windows Explorer/desktop shell clone.
- **Reference device**: ARM64 Android (`aarch64`) with **MediaTek processor** and **6 GB RAM** (often `arm64-v8a`-only without native 32-bit Zygote).
- **Tablet & Phone support**: Support phones (`NavigationBar`) and tablets (`NavigationRail` at `>= 600 dp`, master-detail split panes at `>= 840 dp`, and centered readable cards).
- **No Adreno/Turnip assumptions**: Never hardcode Turnip/Adreno defaults or force DXVK without probing actual Vulkan version & BC texture compression support; always preserve safe `WineD3D` (OpenGL ES / Vulkan) fallbacks.

## 2. Module Boundaries & Build Constraints
- **`:core` is pure Kotlin/JVM**: Never import `android.*` or `androidx.*` inside `core/`. All business logic (`PeInspector`, `PeResourceExtractor`, `InstallerCoordinator`, `WinePrefixManager`, `DesktopWindowManager`, `RuntimeProvisioner`, `InputDispatcher`, `AdaptiveRamManager`, `PerformanceAdvisor`, `RuntimeLifecycle`, `ShortcutValidator`, `ImportCoordinator`) belongs in `:core` with JUnit unit tests.
- **`:app` SDK & Dependency Rules** (`app/build.gradle.kts`):
  - `compileSdk = 37.1`, `minSdk = 26`, **`targetSdk = 28`** (pinned intentionally for W^X compatibility — read [docs/adr/0001-target-sdk-28.md](docs/adr/0001-target-sdk-28.md) before changing).
  - `lint.abortOnError = true` — do not leave Android Lint errors or use `@RestrictTo` APIs such as `ComponentActivity.dispatchKeyEvent`. Use Compose `Modifier.onPreviewKeyEvent` or standard `View` callbacks instead.
  - Only `androidx.compose.material:material-icons-core` is included — do not reference `material-icons-extended` symbols.
  - Avoid recursive Kotlin property type inference in `WinDroidContainer` by specifying explicit types on mutually referencing singletons.

## 3. Honesty & Verification Standards
- **Never fabricate telemetry or test results**:
  - `FpsTracker` must return `null` (unmeasured) until real rendered surface frames are recorded.
  - `AdaptiveRamManager` must never allocate fake memory to inflate free-RAM figures.
  - Never change an entry in `KnownApps.kt` to `CONFIRMED_WORKING` or `PARTIALLY_WORKING` unless actually tested on ASW on physical Android hardware.
- **Verify via Gradle / GitHub Actions CI**:
  Every code change pushed to `main` must pass:
  ```bash
  ./gradlew :core:test :app:lintDebug :app:assembleDebug --continue --stacktrace
  ```
- **Documentation Sync**: Whenever public interfaces, features, permissions, or verification states change, update `PROJECT_STATUS.md`, `HANDOFF.md`, `CHANGELOG.md`, and `README.md` alongside the change.
- **Security**: Never commit GitHub tokens, keys, or personal credentials.

## 4. Runtime Dependency Manager Rules

- `core/.../deps/` is pure JVM. Android-specific work (notifications, package installs, device probing) lives in `app/.../setup/`.
- Trust anchors (signing keys) are compiled into `TrustedKeys`. Never load them from the catalog or any file an update could replace.
- Never unpack, execute or load a download before its SHA-256 has been checked against a verified index. No maintainer scripts and no downloaded scripts.
- Keep Manual Setup working. Automatic and manual share `DependencyRegistry`; switching must never delete either.
- Tests must not use the network: use `FakeHttp`, `TestRepo` and the fixtures in `core/src/test/resources/fixtures/`.
- Do not call a component working until it has run on a device. Mark it unavailable instead.
