# Automatic runtime setup (dependency manager)

Automatic Setup finds, downloads, verifies, installs, tests and (with your consent) activates a compatible Windows
runtime, so nobody has to hunt for Wine, Box64, graphics and display files. **Manual Setup is unchanged and stays
available.** Both use the same registry, and switching between them deletes nothing.

> **Status:** implemented and unit-tested in CI, and tried once on a phone (see [Limitations](#limitations)). The display server cannot be
> started from WinDroid yet, so programs that need a window are not usable. See [Limitations](#limitations).

Where each component comes from, and the alternatives that were rejected, is in
[DEPENDENCY_SOURCES.md](DEPENDENCY_SOURCES.md).

## What Automatic Setup installs

| Component | Source | Notes |
| --- | --- | --- |
| Wine (Hangover) | Termux `x11` repository | ARM64 Wine with FEX built in for 64-bit x86 programs |
| Path mapping (`proot`) | Termux `main` repository | Makes Termux's hard-coded folders work inside an app. Wine cannot run without it |
| Box64 (`wowbox64`) | Termux `x11` repository | Box64 as a Wine DLL, for 32-bit x86 programs |
| Mesa (software OpenGL) | Termux `main` repository | Drawn by the CPU. The only graphics path offered |
| Supporting libraries | Termux repositories | The dependency closure: 120 packages today, about 350 MB to download and 2.7 GB installed |
| Display server | Termux:X11 app, GitHub release | A separate Android app. Needs your explicit consent and Android's own install prompt |
| Box86 | none | Not needed: 32-bit x86 runs through Wine's WoW64 mode. You can still import it manually |
| DXVK, Turnip | none | Not offered. Turnip is Adreno-only and DXVK needs per-prefix setup plus BC textures |

Termux's own packages are built for Android's C library, which is why they are used instead of generic Linux builds.

## The flow

1. **Scan the device** (`DeviceFacts`): Android API, ABIs, memory page size, RAM, free storage, GPU family and name,
   Vulkan version and BC-texture support, OpenGL ES version, MediaTek or not, and the app's own `targetSdk`.
2. **Check the sources.** For each repository the signed `InRelease` file is fetched and its OpenPGP signature is
   verified against a key compiled into the app. Then the date is checked, the architecture is checked, and
   `Packages.gz` is fetched and compared with the size and SHA-256 listed in the signed file.
3. **Resolve.** One compatible set is chosen (see below). Nothing large has been downloaded yet.
4. **Review.** The screen lists every component with its version, size, license and trust level, plus warnings and
   blockers, the total download and the storage needed.
5. **Confirm.** Nothing is downloaded until you press the button. You choose whether to switch to the new version
   afterwards, and whether to also fetch the display app.
6. **Download** each package: HTTPS only, resumable, retried with backoff, limited in size, checked against its
   SHA-256. A foreground notification keeps the process alive.
7. **Install.** The set is built in a staging folder, every package hash is checked again, archives are unpacked with
   the safety rules below, the files each component needs are checked, every program must be built for ARM64, and
   only then is the folder renamed into place.
8. **Register** the set and its components (versions, sources, licenses, sizes, hashes, trust level, install time).
9. **Start-up check.** `wine --version` is run from the new set. If it fails, the set is marked broken and cannot be
   activated.
10. **Activate** only if the check passed *and* you agreed. A working runtime is never replaced without consent.

## How a compatible set is chosen

The resolver does not take "the newest of everything".

- It follows `Depends` through both Termux repositories, handling alternatives (`a | b`), virtual packages
  (`Provides`) and version constraints (`libllvm (<< 22)`), preferring `vulkan-loader-android`.
- The four Hangover packages must have the same version; a repository caught mid-update is refused.
- Only `aarch64` and `all` packages are considered.
- Blockers stop the install: not an ARM64 phone, Android 8.0 or older, the app targeting API 29 or newer (Android then
  forbids running downloaded programs), too little free storage, an unresolvable dependency.
- Warnings do not: under 4 GB of RAM, memory pages larger than 4 KB.
- **GPU rules.** Turnip is never installed on Mali or MediaTek devices, and is not installed on Adreno either until
  it is integrated. Mesa software OpenGL is used everywhere, and the screen says so.

## Trust model

| Download | Checks | Strength |
| --- | --- | --- |
| Termux packages | Signature on `InRelease` with the pinned key (`CC72 CF8B A7DB FA01 8287 7D04 5A89 7D96 E57C F20C`), then SHA-256 of `Packages.gz`, then SHA-256 of each `.deb` | Strong |
| Termux:X11 APK | SHA-256 digest that GitHub reports for the release file | Weaker. The APK is signed with a public test key, so its signature proves nothing. Shown on screen, opt-in, and Android asks again |

Index freshness: an index dated in the future, older than `maxReleaseAgeDays` (180), or past `Valid-Until` is refused.
The newest accepted date per source is stored, and an older index than one seen before is refused as a possible
replay.

The pinned key is compiled into `TrustedKeys` and is never read from the catalog. If Termux rotates its key, the app
needs an update. Package scripts (`postinst`) are **never run**, and nothing downloaded is executed before it has
been verified. The only program run is the start-up check, after install and verification.

## Safe extraction

`PrefixExtractor` refuses, before writing anything:

- names containing `..`, NUL or backslashes, and paths outside the Termux prefix;
- writing through a link that leaves the install folder;
- links pointing outside the folder (only `/system`, `/vendor` and `/apex` are allowed as link targets);
- special files (devices, FIFOs);
- single files over 1 GiB, more than the allowed total, more than 500,000 entries;
- unsupported compression (only xz and gzip).

Termux's absolute prefix in link targets is rewritten to relative links. Headers, manuals, static libraries and
`pkg-config` files are skipped; `copyright` files are kept for license notices.

## Where things live

```
files/runtime/
  registry.json        installed sets, manual records, newest index date per source
  active-set           one line: the id of the set in use (absent = manual files)
  sets/<id>/           one self-contained runtime (opt/hangover-wine, lib, etc, share, windroid-set.json)
  downloads/           verified .deb files until the install succeeds, partial files (.part) for resuming
  staging/<id>/        a set being built; deleted if anything fails
  wine/ box64/ ...     manually imported components: never touched by Automatic Setup
```

Auto Backup excludes `runtime/sets`, `runtime/downloads` and `runtime/staging`.

## Saved lists, interruptions and resuming

- **Saved package lists.** Verified package lists are kept for 7 days (`listCacheDays` in the catalog), so a scan does not
  need the network. They are verified again every time they are used (signature, dates, checksums); a saved copy that
  fails any check is ignored and the network is asked instead. **Refresh lists** fetches new ones now. If a package in
  the saved lists is gone from the server, the saved lists are cleared and you are told to scan again.
- **Killed in the background.** Android can close an app that works in the background. Setup runs under a foreground
  notification with a wake lock, and the service is sticky: if the process is killed, Android restarts it and the
  unfinished install carries on. Nothing that already finished is repeated: downloads continue from their partial files,
  verified downloads are reused, packages that were fully unpacked are skipped, and a complete set already on disk is
  recognised instead of installed again. A record of the unfinished install is kept, so the screen also offers **Resume
  setup**. Automatic restarts are limited to three attempts, so a crash loop cannot repeat forever.
- **Same plan, same folders.** A set's id comes from its package list (the Wine version plus a hash of the exact
  packages), so an interrupted install and its retry use the same staging folder. Leftover staging folders and
  downloads from other runs are removed when an install starts.
- **Cancel** stops on purpose and forgets the unfinished-install record, but keeps downloaded and unpacked files, so the
  next run continues from them.

## Version management

- **Installed versions** are listed with size and health; **Use this version** switches by rewriting `active-set`
  atomically. **Remove** deletes an inactive version. The active one cannot be removed.
- **Check for updates** runs the scan again and compares the offered Wine with the active one. Installing it does not
  switch to it unless you choose to.
- **Use manually imported files instead** clears `active-set`. Nothing is deleted; switching back is one tap.
- A failed set cannot be activated. To reinstall, remove it and run Automatic Setup again.
- Manual imports are recorded in the same registry (`ManualRecord`).

## How the runtime uses it

- `RuntimeDirectoryLayout.activeHangover()` returns the active set if its `wine` is executable, else `null`.
- `WineEnvironmentBuilder.build` and `buildInstaller` default to the active set. With one active the command is just
  `wine <exe> <args>` (no Box64), `BOX64_*` variables are dropped, and `LD_LIBRARY_PATH`, `LIBGL_ALWAYS_SOFTWARE`,
  `LIBGL_DRIVERS_PATH`, `FONTCONFIG_PATH` and `SSL_CERT_FILE` point into the set, because Termux builds look for
  their libraries under Termux's own folder. Profile environment variables are applied last. With none active,
  behaviour is exactly as before.
- `ManagedWindowsRuntime` reports component status from the set and requires only Wine (plus Box64 for 32-bit x86).
- Wine prefixes are shared between modes. A prefix first created by one Wine build is updated by the other; if a
  program misbehaves after switching, create a fresh profile.

## The catalog

`core/src/main/resources/dependency-catalog.json` lists sources, components, packages, required files and limits, so
sources can change without code changes. It is validated on load: https only, known signing keys, no unsafe paths,
a reason for anything unavailable.

## Tests

87 new tests (75 for the `deps` package, 12 for the runtime integration), none touching the network. They use the real Termux `InRelease` and package-index fixtures and a
fake signed repository: signature checks (real index, tampering, wrong key, weak hash), parsers, hostile and valid
archives, catalog validation, resolver rules against the real 120-package closure, downloader drops/resume/retry/
cancel/limits, atomic install and rollback, registry switching, the whole pipeline, and the Hangover launch path.

## What the first phone run showed

The first run on a real phone (MediaTek, 2026-12-15) installed and activated the runtime, and Hangover's `wine` started
from app storage, so the loader, the libraries and the library path work. It then stopped with
`wine: chdir to /data/data/com.termux/files/usr/tmp/.wine-<uid>/server-...: Permission denied`.

Termux patches Wine so that its server directory is `@TERMUX_PREFIX@/tmp/.wine-<uid>` (the same string is in `wineserver`),
which the Termux build fills in as a path inside Termux's private folder. `TMPDIR` is ignored. An app can neither create nor
enter that folder, and every Termux-built program has paths like this compiled in, so the fix is path mapping rather than a
Wine setting. Automatic Setup now also installs Termux's `proot` (about 160 KB with its two small libraries) and every Wine
program runs as `proot -b <set>:/data/data/com.termux/files/usr -b <our tmp>:/data/data/com.termux/files/usr/tmp wine ...`.
The start-up check now also starts and stops a Wine server, which is exactly the step that failed, and retries without
proot's seccomp acceleration on phones that need that. Sets installed before this change have no proot: they are shown as
out of date and a launch is refused with a message to run Automatic Setup again. **This fix has not been confirmed on a phone yet.**

## Limitations

- **Only one phone, one run.** Unverified: proot on a device, the live repositories, the GitHub lookup, the foreground service and the APK hand-off. Paths compiled into Termux binaries other than the ones proot maps (certificate store, fonts) may still not resolve; HTTPS inside Windows programs may fail.
- **No display yet.** Starting Termux:X11's server from WinDroid and pointing Wine at it is not implemented. With proot, Termux's X libraries should find their socket in the mapped temp folder (`<runtime>/tmp/.X11-unix/X0`), but that is untested. The status shows Termux:X11 as present but not usable.
- **Graphics are software only.** No Mali or MediaTek acceleration, no DXVK.
- Android 12 and later may kill apps with many child processes.
- The foreground service, wake lock and automatic restart have not been exercised on a device, and some phone makers close apps despite them. Setting WinDroid's battery usage to Unrestricted helps; resuming still works afterwards.
- Memory pages larger than 4 KB are warned about and untested.
- GitHub's unauthenticated API is rate limited; if the lookup fails the display app is shown as unavailable.
- A wrong phone clock can make a valid index look future-dated.
- Text files are not relocated; only environment variables redirect Termux paths.
