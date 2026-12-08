# WinDroid Project Status

Last verified remote baseline before Account 3 work: `07d944d7451f731a2329dc8abe4e2a272eb0bc74` (`main`, CI run `48007794929` passed).

## Module & Feature Matrix

| Area | Status | Details |
| :--- | :--- | :--- |
| PE / MSI Inspection (`PeInspector`) | Present & unit-tested | Parses PE/PE32+/MSI headers, `.NET` flag, NSIS/Inno/InstallShield markers. |
| App Import & Library (`ExecutableImporter`, `JsonAppLibrary`, `ImportCoordinator`) | Implemented & unit-tested | Atomic JSON storage, corrupt backup, SAF streaming copy, SHA-256 duplicate detection. |
| Compatibility Database (`KnownApps`, `CompatibilityAssessor`) | Implemented & unit-tested | Honest statuses (`CONFIRMED_WORKING`, `PARTIALLY_WORKING`, `EXPERIMENTAL`, `UNSUPPORTED`, `NOT_TESTED`); no apps marked confirmed without device testing. |
| Runtime Abstraction & Lifecycle (`Runtime.kt`, `RuntimeLifecycle.kt`) | Core implemented & unit-tested; native binaries not bundled | `RuntimeDirectoryLayout`, `WineEnvironmentBuilder`, `ManagedWindowsRuntime` (`ProcessBuilder` + input forwarding + log capture). Real Wine/Box64/Mesa/X11 binaries still require on-device runtime package integration. |
| Input Pipeline (`InputModels.kt`, `InputDispatcher`) | Core implemented & unit-tested; `:app` UI/bridge pending | Unified physical & virtual key/mouse/scroll/modifier state, locking, release-all, focus-loss reset, floating ball auto-hide arbitration. |
| Adaptive RAM Manager (`AdaptiveRamManager`) | Core implemented & unit-tested; `:app` telemetry hook pending | Thermometer-style pressure monitor for 6 GB devices; `Battery Saver` / `Balanced` / `Performance`; trim callbacks; never allocates fake RAM. |
| Performance & Backend Advisor (`PerformanceEngine`) | Core implemented & unit-tested; `:app` probes pending | MediaTek/Mali-safe backend selection, 30 FPS (general) / 60 FPS (creative) goals, thermal scaling, non-fabricated `FpsTracker`. |
| Shortcut Validation (`ShortcutValidator`) | Core implemented & unit-tested; Android pin flow pending | Validates profile existence and binary presence before launch. |
| Android UI, Floating Ball, Hardware Probes, Home Shortcuts (`:app`) | Pending (Milestone 2–4) | Currently placeholder `MainActivity` + native `VulkanProbe`. |

## Honest Verification Legend

- **Tested via CI (`:core:test`)**: Pure JVM unit tests in `:core` executed in GitHub Actions.
- **On-device runtime execution**: **Not yet verified** — Wine/Box64/X11 native component archives are not yet packaged into `app` or verified on physical MediaTek hardware.
