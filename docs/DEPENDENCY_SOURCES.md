# Runtime dependency sources

Researched 2026-12-08/09. Versions move quickly; the app resolves current versions from the
repositories at setup time, so the numbers below are a snapshot.

## What was selected

| Component | Selected source | Version seen | Verification | Usable |
| --- | --- | --- | --- | --- |
| Wine | Termux x11 repo: `hangover-wine`, `hangover-libarm64ecfex`, `hangover-libwow64fex` plus dependencies | 11.16 | Signed repository | Yes |
| Box64 | Termux x11 repo: `hangover-wowbox64` (Box64 as a Wine DLL) | 11.16 | Signed repository | Yes |
| Box86 | None | n/a | n/a | Not needed |
| Graphics | Termux `mesa` (software OpenGL) | 26.3.1 | Signed repository | Yes, software only |
| DXVK | None yet | 3.2.1 upstream | n/a | Not integrated |
| Display server | Official Termux:X11 app, plus Termux `xkeyboard-config` | nightly 20261208 | GitHub digest only (weaker) | Yes |

None of this has been run on a physical device yet.

## Why Hangover from Termux

WinDroid starts programs directly on Android (no root, no Linux container). That needs
programs built for Android's C library (bionic). Hangover is Wine running natively on ARM64,
with emulation applied only to the Windows program: FEX for 64-bit x86 (default) and Box64
(`wowbox64.dll`) for 32-bit x86. Termux builds it for Android and signs its repository.
Ordinary x86-64 Linux Wine builds and upstream Box64 binaries are made for glibc Linux and
cannot start this way.

## Wine

| Source | Kind | Artifacts | License | Verdict |
| --- | --- | --- | --- | --- |
| [Termux x11 repo](https://github.com/termux/termux-packages/tree/master/x11-packages/hangover-wine) | Maintained Android build | ARM64 `.deb`, 11.16 | LGPL-2.1 | **Selected** |
| [Hangover upstream](https://github.com/AndreRH/hangover) | Official project | Debian/Ubuntu ARM64 only | LGPL-2.1 | glibc, not usable directly |
| [WineHQ Android](https://dl.winehq.org/wine-builds/android/) | Official upstream | APKs, newest is 7.0 | LGPL-2.1+ | Outdated, no x86 emulation |
| [WineHQ GitLab](https://gitlab.winehq.org/wine/wine) | Official upstream | Source | LGPL-2.1+ | Would need our own build |
| [Kron4ek Wine-Builds](https://github.com/Kron4ek/Wine-Builds) | Community | x86-64 Linux `.tar.xz`, 11.23, checksums | MIT scripts, LGPL Wine | Needs glibc and Box64 userland |
| Termux x11 `wine-stable` | Maintained Android build | ARM64, 11.0 | LGPL-2.1+ | No x86 emulator among its dependencies |
| [TUR](https://github.com/termux-user-repository/tur) | Community repo | `hangover` 10.0, `wine-devel` 12.0 rc | LGPL | Older Hangover, third-party key |
| [winebox64/winlator](https://github.com/winebox64/winlator) | Community fork | APK, v10.2 (March 2025) | Says Apache-2.0; upstream Winlator is LGPL-2.1 | Not used: stale, license conflict |
| [Winlator](https://github.com/brunodev85/winlator) | Established project | APK only | LGPL-2.1 | Components are bundled in its APK; not redistributed |

## Box64

| Source | Artifacts | Verdict |
| --- | --- | --- |
| `hangover-wowbox64` (Termux) | Windows DLL used by Wine for 32-bit x86 | **Selected** |
| [ptitSeb/box64](https://github.com/ptitSeb/box64) (MIT, official) | v0.4.4 release carries x86 library bundles only, no Android binary | Source only for us |
| Termux glibc `box64-glibc` 0.4.4 | Needs Termux's glibc prefix | Alternative for a future glibc runtime |
| [Pi-Apps box64-debs](https://github.com/Pi-Apps-Coders/box64-debs) | glibc Linux `.deb`, no license file | Not usable |

## Box86

[ptitSeb/box86](https://github.com/ptitSeb/box86) (MIT) publishes no binaries (latest tag
v0.3.8, December 2024) and requires a 32-bit ARM userland that many current phones lack.
32-bit x86 programs run through Wine's WoW64 mode with `wowbox64`, so automatic setup never
downloads Box86. Manual import still accepts it.

## Graphics

| Option | GPUs | Status |
| --- | --- | --- |
| Termux `mesa` software OpenGL (MIT) | All, including Mali | **Selected** safe default. 3D is slow |
| Termux `virglrenderer-android` (MIT) | Uses Android's own GPU driver; the likely Mali path | Not integrated: needs a server process |
| Termux `mesa-vulkan-icd-freedreno` (Turnip) | **Adreno only** | Never offered on Mali; not integrated |
| [nihui Turnip build](https://github.com/nihui/mesa-turnip-android-driver) (MIT) | **Adreno only** | For apps that load Android drivers; not usable by this Wine |
| Termux `pipetto-crypto-vulkan-icd-wrapper` | Wraps Android's Vulkan driver | Experimental (0.0.2), not integrated |
| [Vortek](https://github.com/brunodev85/vortek) (LGPL-2.1) | Mali and others | Source only, built around Winlator |
| [DXVK](https://github.com/doitsujin/dxvk) (zlib) | Needs Vulkan 1.3 and BC textures; Mali usually lacks BC | Not integrated: needs per-app DLL deployment |
| Zink (part of Mesa) | Needs a working Vulkan driver | Not available on Mali here |
| WineD3D | Any OpenGL | Used by default through Mesa |

## Display server

| Option | Notes | Verdict |
| --- | --- | --- |
| [Termux:X11](https://github.com/termux/termux-x11) (GPL-3.0, official) | Separate app; its README documents starting the server with `app_process` | **Selected** |
| Winlator X server (Java, LGPL-2.1) | Part of the Winlator app, not a downloadable component | Would have to be vendored as source |
| Wayland | The Termux Hangover build declares no Wayland dependency | Not usable with this build |

## Verification and trust

**Termux packages (strong).** The app pins the Termux automatic-build key
`CC72 CF8B A7DB FA01 8287 7D04 5A89 7D96 E57C F20C` (RSA-4096). It checks the signature of
`InRelease`, then the SHA-256 of the package index listed there, then the SHA-256 of every
package. No maintainer scripts are run.

**Termux:X11 APK (weaker).** Releases are signed with a public test key committed to its
repository (`testkey_untrusted.jks`), so the signature does not prove who built it. The only
check is the SHA-256 digest GitHub reports for the release file. The user is told this and
Android asks before installing.

## Size and constraints

- About 350 MB to download and about 2.7 GB on disk, mostly Wine's DLLs. Headers, manuals
  and static libraries are skipped.
- All `hangover-*` packages must have the same version.
- ARM64 (`arm64-v8a`) only. Devices with 16 KB memory pages are untested.

## Known limitations

- Termux packages are built for Termux's install path. WinDroid relocates them with
  environment variables; certificate stores compiled to that path may not be found, so HTTPS
  inside Windows programs may fail.
- Termux's X libraries look for a socket in Termux's own folder, which an app cannot reach.
  The X server is built with TCP support (`TCPCONN`), so a TCP connection is the likely route,
  but that is unconfirmed, and starting the server from WinDroid is not implemented.
- Android 12 and later may kill apps with many child processes.

## Path mapping (proot)

| | |
| --- | --- |
| Package | `proot` 5.1.107.105 from `termux-main`, with `libtalloc` and `libandroid-shmem` |
| Size | about 116 KB, 34 KB and 7 KB to download |
| License | GPL-2.0-or-later (PRoot); see each package's `copyright` file |
| Trust | The same signed repository and pinned key as the other Termux packages |

Why it is needed: Termux builds Wine with Termux's folder names compiled in (the Wine server directory is
`/data/data/com.termux/files/usr/tmp/.wine-<uid>`) and `TMPDIR` is ignored, so an app cannot create it.

Alternatives considered:

- Rewriting the strings inside the verified binaries: rejected. It modifies files that were just verified, depends on the
  length of the app's package name, and is fragile.
- A custom `LD_PRELOAD` path-rewriting library: rejected for now. It would re-implement what proot does and misses direct
  system calls.
- A Wine build made for a Linux root file system: rejected. It is a different and much larger runtime.

Cost of proot: it intercepts system calls with `ptrace`, which slows Wine somewhat, and some phones need its seccomp
acceleration switched off (the start-up check detects and remembers that).
