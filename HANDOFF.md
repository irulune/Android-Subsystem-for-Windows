# WinDroid handoff

Repository: https://github.com/irulune/WinDroid (branch `main`)

## Status: Account 2 in progress (checkpoint 1)

This file is rewritten at every checkpoint. `PROJECT_STATUS.md` will hold the full table.

### What Account 2 found at the start

- The previous `HANDOFF.md` was stale. It described only the scaffold, but `main` already
  contained the `:core` sources and tests (commit `72420c9`).
- CI was **red on both existing commits**. Cause: `:app:checkDebugAarMetadata`. Compose
  1.13.1 needs `compileSdk` 37.1 or newer and the app used 37.0.
- `:core:test` had **never executed** in CI, because the build stopped earlier. The core
  tests were therefore unverified.
- `app/build.gradle.kts` pointed to `docs/adr/0001-target-sdk-28.md`, which did not exist.
- `:app` was a placeholder (`Text("WinDroid")`) plus a native Vulkan probe.

### Done in this checkpoint

- `compileSdk` raised to 37.1, CI now runs with `--continue` and prints every test result.
- `docs/adr/0001-target-sdk-28.md` written.

### Next

1. Confirm CI is green and read the `:core` test results.
2. Finish `:core` (duplicate detection, import coordinator, compatibility database,
   runtime lifecycle, graphics backend selection, diagnostics).
3. Build the `:app` screens.
4. Runtime integration research and abstractions.
