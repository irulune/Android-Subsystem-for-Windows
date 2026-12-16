# WinDroid Runtime Integration Architecture

This document records technical research, licensing constraints, MediaTek ARM64 compatibility notes, and the integration plan for WinDroid's Windows compatibility runtime.

## Target Hardware Baseline

- **Architecture:** `arm64-v8a` (64-bit ARMv8)
- **Reference SoC:** MediaTek Helio / Dimensity class (e.g. MT8781V/CA, Arm Mali GPU)
- **Memory Target:** 6 GB RAM (~5.5 GiB usable Linux total RAM)
- **ABI Note:** Many modern Android 14–16 MediaTek devices ship `arm64-v8a`-only (`has32BitSupport = false`), meaning 32-bit native `Box86` execution is not available at the kernel/ABI level; 32-bit x86 Windows apps must rely on Wine **WoW64** + **Box64**.

## Architectural Reference: Winlator (Design Lessons Only)

WinDroid studies Winlator's separation of concerns without rebranding or bundling unverified opaque blobs:
- Private `filesDir` runtime extraction enabled by `targetSdk = 28` (see `docs/adr/0001-target-sdk-28.md`).
- Container/prefix isolation per application profile (`runtime/prefixes/<profileId>/`).
- Environment-variable parameterization for Box64 dynarec, Wine renderer (`WINEDLLOVERRIDES`, `WINE_D3D_CONFIG`), and display server socket.
- **Crucial difference for MediaTek:** Winlator setups often assume Qualcomm Adreno + Turnip (Freedreno) Vulkan extensions + BCn texture compression. On Arm Mali / PowerVR / MediaTek devices, `textureCompressionBC` or Vulkan 1.3 extensions are frequently absent, so WinDroid defaults conservatively to **WineD3D (OpenGL ES / ANGLE or Vulkan)** unless verified Vulkan BC compression and version support are reported by `VulkanProbe`.

## Runtime Components & Licensing

| Component | Role | Upstream License | ARM64 / MediaTek Notes | Current Repo Status |
| :--- | :--- | :--- | :--- | :--- |
| **Wine** | Win32/Win64 API layer | `LGPL-2.1+` | Requires ARM64 / WoW64 build for Android; prefix stored in `filesDir/runtime/prefixes/`. Must preserve LGPL-2.1+ notice and dynamic linking/source availability when redistributed. | Layout, env builder, lifecycle & process launcher implemented in `:core`; Wine binaries not bundled in repo yet. |
| **Box64** | x86-64 -> ARM64 userspace translator | `MIT` | Dynarec tuned conservatively (`STRONGMEM=1`, `BIGBLOCK=0` under RAM pressure) on 6 GB devices. | Env builder & binary inspection (`runtime/box64/bin/box64`) implemented in `:core`. |
| **Box86** | 32-bit x86 -> ARM32 translator | `MIT` | Unavailable on `arm64-v8a`-only MediaTek devices; Wine WoW64 + Box64 is preferred. | Checked only when `has32BitSupport == true`. |
| **DXVK** | Direct3D 9/10/11 over Vulkan | `zlib` | Requires Vulkan 1.3+ (DXVK 2.x) or 1.1+ (DXVK 1.10) **plus** hardware BC texture compression; falls back to WineD3D on Mali when absent. | `PerformanceAdvisor` checks `VulkanProbe` before allowing DXVK. |
| **Mesa / Zink / ANGLE** | OpenGL / Vulkan translation | `MIT` | Avoids Turnip assumptions; supports WineD3D over OpenGL ES 3.x on Mali. | Probed via Android EGL/GLES and Vulkan JNI probe. |
| **Display Server** | Window surface presentation | TBD (MIT/X11) | Needs Android `Surface` + X11/Wayland bridge forwarding unified `DesktopInputEvent`s. | Wire-level event protocol ready in `ManagedWindowsRuntime`; X11 surface server pending native packaging. |

## Redistribution Rules

- Do not commit large prebuilt ELF binary tarballs or copyrighted Windows DLLs directly into Git.
- Provide reproducible build/packaging scripts or user-importable runtime component archives (`.tar.xz` / `.wcp` / versioned `VERSION` marker under `filesDir/runtime/<component>/`) with full `LICENSE` / source-offer compliance for LGPL-2.1+ Wine artifacts.

## Automatic sets

Automatic Setup installs a Hangover runtime into `runtime/sets/<id>/` and records which one is active in
`runtime/active-set`. When one is active, `WineEnvironmentBuilder` runs `opt/hangover-wine/bin/wine` directly instead of
`box64 wine64`. The manual directories above are untouched. See [DEPENDENCY_MANAGER.md](DEPENDENCY_MANAGER.md).
