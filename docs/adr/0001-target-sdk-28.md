# ADR 0001: target SDK 28

- Status: accepted, **not yet verified on a device**
- Date: 2026-12-08

## Context

WinDroid has to run native programs (Wine, an x86 translator, helper tools) that are
unpacked into its private storage. Android 10 (API 29) introduced a W^X rule: apps that
target API 29 or higher may not `exec()` files from their writable app-data directory.
Apps that target API 28 or lower are exempt from that rule.

## Options considered

1. **`targetSdk = 28`** (chosen for now). Binaries can be unpacked into `filesDir` and
   executed there. This is the approach Winlator is known to rely on.
2. **Ship executables as `lib*.so` in `jniLibs`.** Files in the native library directory
   stay executable at any target SDK. It needs `extractNativeLibs`, it only suits a small
   set of binaries (a Wine prefix and its DLLs are thousands of files), and the APK grows.
   A hybrid is possible: keep a small loader in `jniLibs` and everything else as data.
3. **Run everything through a proot-style user-space loader.** Slower and still needs an
   executable loader from option 2.

## Decision

Target API 28 while `minSdk` stays 26 and `compileSdk` follows the newest stable release.
Distribute outside Google Play, which requires a recent target SDK.

## Consequences

- Android's on-device install block only rejects apps below API 23 (Android 14) or API 24
  (Android 15, 16 and 17), so API 28 still installs on current releases. Re-check this for
  each new Android release.
- Lint rules `ExpiredTargetSdkVersion` and `OldTargetApi` are disabled in
  `app/build.gradle.kts` for this reason.
- WinDroid reads user files through the Storage Access Framework and never asks for broad
  storage access, so legacy storage behaviour does not change what the app can reach.
- If a future Android release raises the install floor above 28, or removes the exemption,
  fall back to option 2 (and treat the runtime layout as the thing to redesign).
- **Open item:** executing a binary from `filesDir` has not been tested on the target
  MediaTek device. The runtime layer must report a clear error rather than assume it works.
