package io.github.irulune.windroid.core.runtime

import io.github.irulune.windroid.core.error.WinDroidError
import io.github.irulune.windroid.core.model.AppProfile
import java.io.File

enum class ComponentId(val displayName: String, val role: String, val license: String) {
    WINE("Wine", "Windows API compatibility layer", "LGPL-2.1+"),
    BOX64("Box64", "Runs x86-64 code on ARM64", "MIT"),
    BOX86("Box86", "Runs 32-bit x86 code on 32-bit ARM", "MIT"),
    DXVK("DXVK", "Direct3D over Vulkan", "zlib"),
    GRAPHICS_DRIVER("Mesa or driver wrapper", "OpenGL and Vulkan for Wine", "MIT (Mesa)"),
    DISPLAY_SERVER("Display server", "Shows app windows on Android", "Not chosen yet"),
}

sealed interface ComponentState {
    data object NotIntegrated : ComponentState
    data class Ready(val version: String) : ComponentState
    data class Broken(val reason: String) : ComponentState
}

data class ComponentStatus(val component: ComponentId, val state: ComponentState)

data class LaunchRequest(val profile: AppProfile, val executableFile: File)

/** A running Windows program. */
interface RuntimeSession {
    val id: String

    /** Suspends until the program exits and returns its exit code. */
    suspend fun awaitExit(): Int

    fun stop()
}

sealed interface LaunchResult {
    data class Started(val session: RuntimeSession) : LaunchResult
    data class Failed(val error: WinDroidError) : LaunchResult
}

/** The seam between WinDroid's UI and whatever actually executes Windows code. */
interface WindowsRuntime {
    suspend fun componentStatus(): List<ComponentStatus>
    suspend fun launch(request: LaunchRequest): LaunchResult
}

/** Stands in until runtime integration exists. It never pretends to launch anything. */
class UnavailableRuntime : WindowsRuntime {
    override suspend fun componentStatus(): List<ComponentStatus> =
        ComponentId.entries.map { ComponentStatus(it, ComponentState.NotIntegrated) }

    override suspend fun launch(request: LaunchRequest): LaunchResult =
        LaunchResult.Failed(WinDroidError.RuntimeUnavailable(request.profile.name))
}
