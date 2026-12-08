package io.github.irulune.windroid.core

import io.github.irulune.windroid.core.executable.CpuArch
import io.github.irulune.windroid.core.executable.ExecutableInfo
import io.github.irulune.windroid.core.executable.FileFormat
import io.github.irulune.windroid.core.hardware.ThermalState
import io.github.irulune.windroid.core.input.DesktopKey
import io.github.irulune.windroid.core.input.InputDispatcher
import io.github.irulune.windroid.core.input.InputSettings
import io.github.irulune.windroid.core.input.InputSource
import io.github.irulune.windroid.core.input.ModifierKind
import io.github.irulune.windroid.core.memory.MemoryPressureLevel
import io.github.irulune.windroid.core.model.AppCategory
import io.github.irulune.windroid.core.model.AppProfile
import io.github.irulune.windroid.core.model.ImportKind
import io.github.irulune.windroid.core.model.StoredExecutable
import io.github.irulune.windroid.core.model.WindowPreference
import io.github.irulune.windroid.core.model.WindowSizingMode
import io.github.irulune.windroid.core.runtime.ActiveSessionInfo
import io.github.irulune.windroid.core.runtime.RuntimeLaunchSpec
import io.github.irulune.windroid.core.window.AppProcessState
import io.github.irulune.windroid.core.window.DesktopWindowManager
import io.github.irulune.windroid.core.window.ResizeEdge
import io.github.irulune.windroid.core.window.ViewportSize
import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowManagerAndBallTest {

    private fun testProfile(
        id: String,
        name: String,
        sizingMode: WindowSizingMode = WindowSizingMode.RESIZABLE,
        prefW: Int = 800,
        prefH: Int = 600,
    ) = AppProfile(
        id = id,
        name = name,
        category = AppCategory.UTILITIES,
        kind = ImportKind.PROGRAM,
        executable = StoredExecutable(
            fileName = "$id.exe",
            relativePath = "apps/$id/$id.exe",
            sizeBytes = 1024L,
            sha256 = "abc$id",
            info = ExecutableInfo(FileFormat.PE, CpuArch.X86_64),
        ),
        createdAtMillis = 1_000L,
        windowPreference = WindowPreference(
            sizingMode = sizingMode,
            preferredWidthPx = prefW,
            preferredHeightPx = prefH,
            minWidthPx = 300,
            minHeightPx = 200,
        ),
    )

    @Test fun preservesAspectRatioForFixedSizeWindowsOnOpenResizeAndMaximizeRestore() {
        val manager = DesktopWindowManager(ViewportSize(1080f, 700f))
        val fixedApp = testProfile(
            id = "calc",
            name = "Fixed Tool",
            sizingMode = WindowSizingMode.FIXED_SIZE,
            prefW = 800,
            prefH = 400,
        )

        val win = manager.openOrFocusWindow(fixedApp, sessionId = "sess-1", runtimePid = 42L)
        assertEquals(2.0f, win.bounds.width / win.bounds.height, 0.02f)

        val beforeMax = win.bounds

        manager.resizeWindow(win.windowId, ResizeEdge.BOTTOM, deltaX = 0f, deltaY = 50f)
        val afterProportionalResize = manager.windows.value.single()
        assertEquals(2.0f, afterProportionalResize.bounds.width / afterProportionalResize.bounds.height, 0.02f)

        val maxWin = manager.toggleMaximize(win.windowId)!!
        assertEquals(AppProcessState.MAXIMIZED, maxWin.processState)
        assertEquals(2.0f, maxWin.bounds.width / maxWin.bounds.height, 0.02f)
        assertTrue(maxWin.bounds.width > beforeMax.width)

        val restored = manager.toggleMaximize(win.windowId)!!
        assertEquals(AppProcessState.RUNNING, restored.processState)
        assertTrue(abs(restored.bounds.width - afterProportionalResize.bounds.width) < 1f)
        assertTrue(abs(restored.bounds.height - afterProportionalResize.bounds.height) < 1f)
    }

    @Test fun resizableWindowMovesClampsAndResizesWithinBounds() {
        val manager = DesktopWindowManager(ViewportSize(1000f, 600f))
        val editor = testProfile("editor", "CodePad", WindowSizingMode.RESIZABLE, prefW = 600, prefH = 400)
        val win = manager.openOrFocusWindow(editor, sessionId = "s-ed")

        manager.moveWindow(win.windowId, deltaX = 5000f, deltaY = 5000f)
        val moved = manager.windows.value.single()
        assertEquals(400f, moved.bounds.x, 0.5f)
        assertEquals(200f, moved.bounds.y, 0.5f)

        manager.resizeWindow(win.windowId, ResizeEdge.BOTTOM_RIGHT, deltaX = -1000f, deltaY = -1000f)
        val shrunk = manager.windows.value.single()
        assertTrue(shrunk.bounds.width >= shrunk.minWidth)
        assertTrue(shrunk.bounds.height >= shrunk.minHeight)
    }

    @Test fun minimizesMultipleWindowsToFloatingBallAndRestoresStateAndFocus() {
        var focusedSession: String? = null
        val terminatedSessions = mutableListOf<String>()
        var now = 100L
        val manager = DesktopWindowManager(
            initialViewport = ViewportSize(1200f, 800f),
            clock = { ++now },
            onFocusSession = { focusedSession = it },
            onTerminateSession = { terminatedSessions += it },
        )

        val appA = testProfile("a", "Notepad++", WindowSizingMode.RESIZABLE, prefW = 700, prefH = 500)
        val appB = testProfile("b", "7-Zip", WindowSizingMode.FIXED_SIZE, prefW = 640, prefH = 480)

        val winA = manager.openOrFocusWindow(appA, sessionId = "sess-a", runtimePid = 10L)
        val winB = manager.openOrFocusWindow(appB, sessionId = "sess-b", runtimePid = 20L)

        assertEquals("sess-b", focusedSession)
        assertTrue(manager.windows.value.first { it.windowId == winB.windowId }.isFocused)
        assertFalse(manager.windows.value.first { it.windowId == winA.windowId }.isFocused)

        manager.moveWindow(winB.windowId, deltaX = 35f, deltaY = 20f)
        val movedBoundsB = manager.windows.value.first { it.windowId == winB.windowId }.bounds

        manager.minimizeWindow(winB.windowId)
        assertEquals(1, manager.minimizedWindows.value.size)
        assertEquals("sess-a", focusedSession)

        manager.minimizeWindow(winA.windowId)
        assertEquals(2, manager.minimizedWindows.value.size)
        assertNull(focusedSession)
        assertEquals(0, terminatedSessions.size)

        val restoredB = manager.restoreWindow(winB.windowId)!!
        assertEquals(AppProcessState.RUNNING, restoredB.processState)
        assertEquals(movedBoundsB.x, restoredB.bounds.x, 0.5f)
        assertEquals(movedBoundsB.width, restoredB.bounds.width, 0.5f)
        assertTrue(restoredB.isFocused)
        assertEquals("sess-b", focusedSession)
        assertEquals(1, manager.minimizedWindows.value.size)

        manager.closeWindow(winB.windowId, terminateRuntime = true)
        assertEquals(listOf("sess-b"), terminatedSessions)
        assertFalse(manager.windows.value.any { it.windowId == winB.windowId })
    }

    @Test fun removesMinimizedEntryWhenRuntimeProcessExits() {
        val manager = DesktopWindowManager(ViewportSize(1000f, 700f))
        val app = testProfile("term", "ShortLivedApp")
        val win = manager.openOrFocusWindow(app, sessionId = "sess-term")
        manager.minimizeWindow(win.windowId)
        assertEquals(1, manager.minimizedWindows.value.size)

        manager.syncRuntimeSessions(
            mapOf(
                "sess-term" to ActiveSessionInfo(
                    sessionId = "sess-term",
                    profile = app,
                    launchSpec = RuntimeLaunchSpec(listOf("wine"), File("."), emptyMap()),
                    startedAtMillis = 100L,
                    exitCode = 0,
                ),
            ),
        )

        assertEquals(0, manager.minimizedWindows.value.size)
        assertEquals(0, manager.windows.value.size)
    }

    @Test fun floatingInputControlsStayIntactAcrossMinimizedWindowSwitching() {
        val dispatcher = InputDispatcher(InputSettings(floatingBallEnabled = true))
        val receivedKeys = mutableListOf<String>()
        dispatcher.attachSink("window-sink") { ev ->
            if (ev is io.github.irulune.windroid.core.input.DesktopInputEvent.KeyDown) {
                receivedKeys += ev.key.label
            }
        }
        val manager = DesktopWindowManager(ViewportSize(1000f, 700f))
        val app = testProfile("editor", "Obsidian")
        val win = manager.openOrFocusWindow(app, sessionId = "sess-obs")
        manager.minimizeWindow(win.windowId)

        dispatcher.cycleVirtualModifier(ModifierKind.CTRL, InputSource.VIRTUAL_KEYBOARD)
        dispatcher.sendKeyTap(DesktopKey.S, InputSource.VIRTUAL_KEYBOARD)
        assertTrue(dispatcher.isFloatingBallVisible.value)
        assertEquals(listOf("Ctrl", "S"), receivedKeys)

        assertNotNull(manager.restoreWindow(win.windowId))
        dispatcher.sendKeyTap(DesktopKey.F5, InputSource.SPECIAL_KEYS)
        assertTrue(receivedKeys.contains("F5"))
    }

    @Test fun adaptsMaxWindowRecommendationToRamAndThermalPressure() {
        val manager = DesktopWindowManager()
        assertEquals(4, manager.recommendedMaxActiveWindows(MemoryPressureLevel.NORMAL, ThermalState.LIGHT))
        assertEquals(2, manager.recommendedMaxActiveWindows(MemoryPressureLevel.HIGH, ThermalState.NORMAL))
        assertEquals(1, manager.recommendedMaxActiveWindows(MemoryPressureLevel.CRITICAL, ThermalState.SEVERE))
    }
}
