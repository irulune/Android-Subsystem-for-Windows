package io.github.irulune.windroid.core.window

import io.github.irulune.windroid.core.hardware.ThermalState
import io.github.irulune.windroid.core.memory.MemoryPressureLevel
import io.github.irulune.windroid.core.model.AppProfile
import io.github.irulune.windroid.core.model.WindowSizingMode
import io.github.irulune.windroid.core.runtime.ActiveSessionInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.min

/** Unified lifecycle states bridging process execution and desktop window chrome. */
enum class AppProcessState(val label: String) {
    STARTING("Starting"),
    RUNNING("Running"),
    MINIMIZED("Minimized"),
    MAXIMIZED("Maximized"),
    CLOSING("Closing"),
    STOPPED("Stopped"),
    ERROR("Error"),
}

enum class ResizeEdge {
    LEFT,
    RIGHT,
    BOTTOM,
    BOTTOM_LEFT,
    BOTTOM_RIGHT,
}

data class WindowRect(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
)

data class ViewportSize(
    val width: Float = 1200f,
    val height: Float = 800f,
)

data class ManagedAppWindow(
    val windowId: String,
    val profileId: String,
    val title: String,
    val iconRelativePath: String? = null,
    val processState: AppProcessState = AppProcessState.STARTING,
    val sizingMode: WindowSizingMode = WindowSizingMode.RESIZABLE,
    val bounds: WindowRect,
    val restoredBounds: WindowRect,
    val aspectRatio: Float,
    val minWidth: Float = 320f,
    val minHeight: Float = 220f,
    val zOrder: Int = 1,
    val isFocused: Boolean = true,
    val wasMaximizedBeforeMinimize: Boolean = false,
    val runtimeSessionId: String? = null,
    val pid: Long? = null,
    val exitCode: Int? = null,
    val lastError: String? = null,
    val pauseRenderInBackground: Boolean = false,
    val openedAtMillis: Long = 0L,
    val lastActiveAtMillis: Long = 0L,
) {
    val isMinimized: Boolean get() = processState == AppProcessState.MINIMIZED
    val isMaximized: Boolean get() = processState == AppProcessState.MAXIMIZED
    val isAlive: Boolean
        get() = processState != AppProcessState.STOPPED &&
            processState != AppProcessState.CLOSING &&
            processState != AppProcessState.ERROR
}

/**
 * Coordinates macOS-inspired desktop application windows, focus/z-order, fixed-size aspect ratio
 * preservation, resizable bounds clamping, minimize-to-floating-ball lifecycle, and process cleanup.
 */
class DesktopWindowManager(
    initialViewport: ViewportSize = ViewportSize(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val onFocusSession: (String?) -> Unit = {},
    private val onTerminateSession: (String) -> Unit = {},
) {
    private val mutableViewport = MutableStateFlow(initialViewport)
    val viewport: StateFlow<ViewportSize> = mutableViewport.asStateFlow()

    private val mutableWindows = MutableStateFlow<List<ManagedAppWindow>>(emptyList())
    val windows: StateFlow<List<ManagedAppWindow>> = mutableWindows.asStateFlow()

    private val mutableMinimized = MutableStateFlow<List<ManagedAppWindow>>(emptyList())
    val minimizedWindows: StateFlow<List<ManagedAppWindow>> = mutableMinimized.asStateFlow()

    private val mutableFocused = MutableStateFlow<ManagedAppWindow?>(null)
    val focusedWindow: StateFlow<ManagedAppWindow?> = mutableFocused.asStateFlow()

    private var nextZOrder = 1

    @Synchronized
    fun updateViewport(width: Float, height: Float) {
        if (width <= 0f || height <= 0f) return
        val nextVp = ViewportSize(width, height)
        mutableViewport.value = nextVp
        val updated = mutableWindows.value.map { win ->
            when (win.processState) {
                AppProcessState.MAXIMIZED -> win.copy(bounds = computeMaximizedRect(win, nextVp))
                else -> clampWindowToViewport(win, nextVp)
            }
        }
        commitWindows(updated)
    }

    @Synchronized
    fun openOrFocusWindow(
        profile: AppProfile,
        sessionId: String? = null,
        runtimePid: Long? = null,
        processState: AppProcessState = if (sessionId != null) AppProcessState.RUNNING else AppProcessState.STARTING,
    ): ManagedAppWindow {
        val existing = mutableWindows.value.firstOrNull {
            it.profileId == profile.id && it.isAlive
        }
        if (existing != null) {
            val withRuntime = existing.copy(
                runtimeSessionId = sessionId ?: existing.runtimeSessionId,
                pid = runtimePid ?: existing.pid,
                processState = if (existing.isMinimized) {
                    if (existing.wasMaximizedBeforeMinimize) AppProcessState.MAXIMIZED else AppProcessState.RUNNING
                } else {
                    processState
                },
                iconRelativePath = profile.extractedIconRelativePath ?: existing.iconRelativePath,
            )
            val replaced = mutableWindows.value.map { if (it.windowId == existing.windowId) withRuntime else it }
            commitWindows(replaced)
            return focusWindow(existing.windowId) ?: withRuntime
        }

        val vp = mutableViewport.value
        val pref = profile.windowPreference
        val margin = WINDOW_PADDING
        val availW = (vp.width - margin * 2f).coerceAtLeast(240f)
        val availH = (vp.height - margin * 2f).coerceAtLeast(180f)
        val prefW = pref.preferredWidthPx.toFloat().coerceAtLeast(240f)
        val prefH = pref.preferredHeightPx.toFloat().coerceAtLeast(180f)
        val ratio = (prefW / prefH).coerceIn(0.35f, 3.0f)

        val initialRect = if (pref.sizingMode == WindowSizingMode.FIXED_SIZE) {
            // Preserve fixed aspect ratio and intended dimensions as closely as screen permits.
            val scale = min(1f, min(availW / prefW, availH / prefH))
            val w = (prefW * scale).coerceAtLeast(180f)
            val h = (prefH * scale).coerceAtLeast(140f)
            WindowRect(
                x = ((vp.width - w) / 2f).coerceAtLeast(margin),
                y = ((vp.height - h) / 2f).coerceAtLeast(margin),
                width = w,
                height = h,
            )
        } else {
            val cascadeOffset = (mutableWindows.value.count { !it.isMinimized } % 5) * 28f
            val w = min(prefW, availW).coerceAtLeast(min(pref.minWidthPx.toFloat(), availW))
            val h = min(prefH, availH).coerceAtLeast(min(pref.minHeightPx.toFloat(), availH))
            WindowRect(
                x = (((vp.width - w) / 2f) + cascadeOffset).coerceIn(margin, (vp.width - w - margin).coerceAtLeast(margin)),
                y = (((vp.height - h) / 2f) + cascadeOffset).coerceIn(margin, (vp.height - h - margin).coerceAtLeast(margin)),
                width = w,
                height = h,
            )
        }

        val windowId = "win-${profile.id}-${clock()}-${nextZOrder}"
        val now = clock()
        val created = ManagedAppWindow(
            windowId = windowId,
            profileId = profile.id,
            title = profile.name,
            iconRelativePath = profile.extractedIconRelativePath,
            processState = processState,
            sizingMode = pref.sizingMode,
            bounds = initialRect,
            restoredBounds = initialRect,
            aspectRatio = ratio,
            minWidth = min(pref.minWidthPx.toFloat(), availW),
            minHeight = min(pref.minHeightPx.toFloat(), availH),
            zOrder = nextZOrder++,
            isFocused = true,
            runtimeSessionId = sessionId,
            pid = runtimePid,
            openedAtMillis = now,
            lastActiveAtMillis = now,
        )

        val unfocusedOthers = mutableWindows.value.map { it.copy(isFocused = false) }
        commitWindows(unfocusedOthers + created)
        onFocusSession(created.runtimeSessionId)
        return created
    }

    @Synchronized
    fun focusWindow(windowId: String): ManagedAppWindow? {
        val target = mutableWindows.value.firstOrNull { it.windowId == windowId && it.isAlive } ?: return null
        val restoredState = if (target.isMinimized) {
            if (target.wasMaximizedBeforeMinimize) AppProcessState.MAXIMIZED else AppProcessState.RUNNING
        } else {
            target.processState
        }
        val vp = mutableViewport.value
        val restoredBounds = when {
            target.isMinimized && target.wasMaximizedBeforeMinimize -> computeMaximizedRect(target, vp)
            target.isMinimized -> target.restoredBounds
            else -> target.bounds
        }
        val focused = target.copy(
            processState = restoredState,
            bounds = restoredBounds,
            isFocused = true,
            wasMaximizedBeforeMinimize = false,
            pauseRenderInBackground = false,
            zOrder = nextZOrder++,
            lastActiveAtMillis = clock(),
        )
        val updated = mutableWindows.value.map { win ->
            if (win.windowId == windowId) focused else win.copy(isFocused = false)
        }
        commitWindows(updated)
        onFocusSession(focused.runtimeSessionId)
        return focused
    }

    @Synchronized
    fun moveWindow(windowId: String, deltaX: Float, deltaY: Float) {
        val vp = mutableViewport.value
        val updated = mutableWindows.value.map { win ->
            if (win.windowId != windowId || win.isMinimized || win.isMaximized) {
                win
            } else {
                val maxX = (vp.width - win.bounds.width).coerceAtLeast(0f)
                val maxY = (vp.height - win.bounds.height).coerceAtLeast(0f)
                val moved = win.bounds.copy(
                    x = (win.bounds.x + deltaX).coerceIn(0f, maxX),
                    y = (win.bounds.y + deltaY).coerceIn(0f, maxY),
                )
                win.copy(bounds = moved, restoredBounds = moved, lastActiveAtMillis = clock())
            }
        }
        commitWindows(updated)
    }

    @Synchronized
    fun resizeWindow(windowId: String, edge: ResizeEdge, deltaX: Float, deltaY: Float) {
        val vp = mutableViewport.value
        val updated = mutableWindows.value.map { win ->
            if (win.windowId != windowId || win.isMinimized || win.isMaximized) return@map win
            val b = win.bounds

            if (win.sizingMode == WindowSizingMode.FIXED_SIZE) {
                // Scale proportionally from horizontal or dominant delta so aspect ratio is never distorted.
                val rawDeltaW = when (edge) {
                    ResizeEdge.LEFT, ResizeEdge.BOTTOM_LEFT -> -deltaX
                    ResizeEdge.RIGHT, ResizeEdge.BOTTOM_RIGHT -> deltaX
                    ResizeEdge.BOTTOM -> deltaY * win.aspectRatio
                }
                val maxW = (vp.width - b.x).coerceAtLeast(win.minWidth)
                val maxH = (vp.height - b.y).coerceAtLeast(win.minHeight)
                val maxWForAspect = min(maxW, maxH * win.aspectRatio)
                val minWForAspect = maxOf(win.minWidth, win.minHeight * win.aspectRatio)
                val clampedMin = min(minWForAspect, maxWForAspect)
                val nextW = (b.width + rawDeltaW).coerceIn(clampedMin, maxWForAspect)
                val nextH = nextW / win.aspectRatio
                val nextX = if (edge == ResizeEdge.LEFT || edge == ResizeEdge.BOTTOM_LEFT) {
                    (b.x + (b.width - nextW)).coerceIn(0f, (vp.width - nextW).coerceAtLeast(0f))
                } else {
                    b.x
                }
                val nextBounds = WindowRect(nextX, b.y, nextW, nextH)
                return@map win.copy(bounds = nextBounds, restoredBounds = nextBounds)
            }

            var left = b.x
            var right = b.x + b.width
            var bottom = b.y + b.height
            when (edge) {
                ResizeEdge.LEFT -> left = (left + deltaX).coerceIn(0f, right - win.minWidth)
                ResizeEdge.RIGHT -> right = (right + deltaX).coerceIn(left + win.minWidth, vp.width)
                ResizeEdge.BOTTOM -> bottom = (bottom + deltaY).coerceIn(b.y + win.minHeight, vp.height)
                ResizeEdge.BOTTOM_LEFT -> {
                    left = (left + deltaX).coerceIn(0f, right - win.minWidth)
                    bottom = (bottom + deltaY).coerceIn(b.y + win.minHeight, vp.height)
                }
                ResizeEdge.BOTTOM_RIGHT -> {
                    right = (right + deltaX).coerceIn(left + win.minWidth, vp.width)
                    bottom = (bottom + deltaY).coerceIn(b.y + win.minHeight, vp.height)
                }
            }
            val nextBounds = WindowRect(left, b.y, right - left, bottom - b.y)
            win.copy(bounds = nextBounds, restoredBounds = nextBounds, lastActiveAtMillis = clock())
        }
        commitWindows(updated)
    }

    @Synchronized
    fun minimizeWindow(windowId: String): ManagedAppWindow? {
        val target = mutableWindows.value.firstOrNull { it.windowId == windowId && it.isAlive } ?: return null
        val wasMax = target.isMaximized
        val minimized = target.copy(
            processState = AppProcessState.MINIMIZED,
            restoredBounds = if (wasMax) target.restoredBounds else target.bounds,
            wasMaximizedBeforeMinimize = wasMax,
            isFocused = false,
            pauseRenderInBackground = true,
            lastActiveAtMillis = clock(),
        )
        val candidates = mutableWindows.value.map { if (it.windowId == windowId) minimized else it }
        val nextFocusTarget = candidates
            .filter { !it.isMinimized && it.isAlive }
            .maxByOrNull { it.zOrder }
        val finalList = candidates.map { win ->
            if (nextFocusTarget != null && win.windowId == nextFocusTarget.windowId) {
                win.copy(isFocused = true)
            } else {
                win
            }
        }
        commitWindows(finalList)
        onFocusSession(nextFocusTarget?.runtimeSessionId)
        return minimized
    }

    @Synchronized
    fun restoreWindow(windowId: String): ManagedAppWindow? = focusWindow(windowId)

    @Synchronized
    fun toggleMaximize(windowId: String): ManagedAppWindow? {
        val target = mutableWindows.value.firstOrNull { it.windowId == windowId && it.isAlive } ?: return null
        val vp = mutableViewport.value
        val toggled = if (target.isMaximized) {
            target.copy(
                processState = AppProcessState.RUNNING,
                bounds = target.restoredBounds,
                wasMaximizedBeforeMinimize = false,
                isFocused = true,
                zOrder = nextZOrder++,
                lastActiveAtMillis = clock(),
            )
        } else {
            val saved = if (target.isMinimized) target.restoredBounds else target.bounds
            target.copy(
                processState = AppProcessState.MAXIMIZED,
                restoredBounds = saved,
                bounds = computeMaximizedRect(target, vp),
                wasMaximizedBeforeMinimize = false,
                isFocused = true,
                pauseRenderInBackground = false,
                zOrder = nextZOrder++,
                lastActiveAtMillis = clock(),
            )
        }
        val updated = mutableWindows.value.map { win ->
            if (win.windowId == windowId) toggled else win.copy(isFocused = false)
        }
        commitWindows(updated)
        onFocusSession(toggled.runtimeSessionId)
        return toggled
    }

    @Synchronized
    fun closeWindow(windowId: String, terminateRuntime: Boolean = true) {
        val target = mutableWindows.value.firstOrNull { it.windowId == windowId } ?: return
        val sessionId = target.runtimeSessionId
        val remaining = mutableWindows.value.filterNot { it.windowId == windowId }
        val nextFocus = remaining
            .filter { !it.isMinimized && it.isAlive }
            .maxByOrNull { it.zOrder }
        val finalList = remaining.map { win ->
            if (nextFocus != null && win.windowId == nextFocus.windowId) {
                win.copy(isFocused = true)
            } else {
                win
            }
        }
        commitWindows(finalList)
        onFocusSession(nextFocus?.runtimeSessionId)
        if (terminateRuntime && sessionId != null) {
            onTerminateSession(sessionId)
        }
    }

    @Synchronized
    fun markRuntimeStarted(profileId: String, sessionId: String, pid: Long? = null) {
        val updated = mutableWindows.value.map { win ->
            if (win.profileId == profileId && (win.runtimeSessionId == null || win.runtimeSessionId == sessionId)) {
                win.copy(
                    runtimeSessionId = sessionId,
                    pid = pid ?: win.pid,
                    processState = when (win.processState) {
                        AppProcessState.MINIMIZED -> AppProcessState.MINIMIZED
                        AppProcessState.MAXIMIZED -> AppProcessState.MAXIMIZED
                        else -> AppProcessState.RUNNING
                    },
                )
            } else {
                win
            }
        }
        commitWindows(updated)
    }

    @Synchronized
    fun markWindowError(profileId: String, message: String) {
        val updated = mutableWindows.value.map { win ->
            if (win.profileId == profileId) {
                win.copy(processState = AppProcessState.ERROR, lastError = message, isFocused = false)
            } else {
                win
            }
        }
        commitWindows(updated)
    }

    /**
     * Reconciles UI window records with actual runtime processes.
     * Removes terminated/exited minimized entries so the floating ball never lies that an app is running.
     */
    @Synchronized
    fun syncRuntimeSessions(sessions: Map<String, ActiveSessionInfo>) {
        var changed = false
        val reconciled = mutableWindows.value.mapNotNull { win ->
            val sid = win.runtimeSessionId ?: return@mapNotNull win
            val info = sessions[sid]
            when {
                info == null && win.isMinimized -> {
                    changed = true
                    null
                }
                info != null && info.exitCode != null -> {
                    changed = true
                    if (win.isMinimized || info.exitCode == 0) {
                        null
                    } else {
                        win.copy(
                            processState = AppProcessState.ERROR,
                            exitCode = info.exitCode,
                            lastError = "Process exited with code ${info.exitCode}",
                            isFocused = false,
                        )
                    }
                }
                info != null && info.exitCode == null && win.processState == AppProcessState.STARTING -> {
                    changed = true
                    win.copy(processState = AppProcessState.RUNNING)
                }
                else -> win
            }
        }
        if (changed) {
            val hasFocused = reconciled.any { it.isFocused && !it.isMinimized && it.isAlive }
            val fixedFocus = if (hasFocused) {
                reconciled
            } else {
                val promote = reconciled.filter { !it.isMinimized && it.isAlive }.maxByOrNull { it.zOrder }
                reconciled.map { if (promote != null && it.windowId == promote.windowId) it.copy(isFocused = true) else it }
            }
            commitWindows(fixedFocus)
        }
    }

    /** Recommends concurrent open/background window ceiling from RAM pressure & thermal state. */
    fun recommendedMaxActiveWindows(
        pressure: MemoryPressureLevel,
        thermal: ThermalState,
    ): Int = when {
        pressure == MemoryPressureLevel.CRITICAL || thermal == ThermalState.CRITICAL -> 1
        pressure == MemoryPressureLevel.HIGH || thermal == ThermalState.SEVERE -> 2
        pressure == MemoryPressureLevel.ELEVATED || thermal == ThermalState.MODERATE -> 3
        else -> 4
    }

    private fun computeMaximizedRect(win: ManagedAppWindow, vp: ViewportSize): WindowRect {
        val margin = 4f
        val availW = (vp.width - margin * 2f).coerceAtLeast(240f)
        val availH = (vp.height - margin * 2f).coerceAtLeast(180f)
        return if (win.sizingMode == WindowSizingMode.FIXED_SIZE) {
            val fitW = min(availW, availH * win.aspectRatio)
            val fitH = fitW / win.aspectRatio
            WindowRect(
                x = ((vp.width - fitW) / 2f).coerceAtLeast(margin),
                y = ((vp.height - fitH) / 2f).coerceAtLeast(margin),
                width = fitW,
                height = fitH,
            )
        } else {
            WindowRect(x = margin, y = margin, width = availW, height = availH)
        }
    }

    private fun clampWindowToViewport(win: ManagedAppWindow, vp: ViewportSize): ManagedAppWindow {
        val b = win.bounds
        val w = min(b.width, vp.width).coerceAtLeast(min(win.minWidth, vp.width))
        val h = if (win.sizingMode == WindowSizingMode.FIXED_SIZE) {
            val aspectH = w / win.aspectRatio
            if (aspectH <= vp.height) aspectH else vp.height
        } else {
            min(b.height, vp.height).coerceAtLeast(min(win.minHeight, vp.height))
        }
        val finalW = if (win.sizingMode == WindowSizingMode.FIXED_SIZE && h < w / win.aspectRatio) {
            h * win.aspectRatio
        } else {
            w
        }
        val clamped = WindowRect(
            x = b.x.coerceIn(0f, (vp.width - finalW).coerceAtLeast(0f)),
            y = b.y.coerceIn(0f, (vp.height - h).coerceAtLeast(0f)),
            width = finalW,
            height = h,
        )
        return win.copy(bounds = clamped)
    }

    private fun commitWindows(list: List<ManagedAppWindow>) {
        mutableWindows.value = list
        mutableMinimized.value = list.filter { it.isMinimized }.sortedByDescending { it.lastActiveAtMillis }
        mutableFocused.value = list.firstOrNull { it.isFocused && !it.isMinimized && it.isAlive }
    }

    companion object {
        private const val WINDOW_PADDING = 16f
    }
}
