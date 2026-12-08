package io.github.irulune.windroid.core

import io.github.irulune.windroid.core.input.ConnectedInputDevices
import io.github.irulune.windroid.core.input.DesktopInputEvent
import io.github.irulune.windroid.core.input.DesktopKey
import io.github.irulune.windroid.core.input.InputDispatcher
import io.github.irulune.windroid.core.input.InputSettings
import io.github.irulune.windroid.core.input.InputSource
import io.github.irulune.windroid.core.input.ModifierKind
import io.github.irulune.windroid.core.input.MouseButton
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InputDispatcherTest {
    @Test fun floatingBallAutoHidesOnlyWhenBothPhysicalKeyboardAndMouseConnected() {
        val dispatcher = InputDispatcher(InputSettings(autoHideWhenHardwareConnected = true))
        assertTrue(dispatcher.isFloatingBallVisible.value)

        dispatcher.updateConnectedDevices(ConnectedInputDevices(keyboardNames = listOf("USB Keyboard")))
        assertTrue(dispatcher.isFloatingBallVisible.value)

        dispatcher.updateConnectedDevices(
            ConnectedInputDevices(
                keyboardNames = listOf("USB Keyboard"),
                mouseNames = listOf("Bluetooth Mouse"),
            ),
        )
        assertFalse(dispatcher.isFloatingBallVisible.value)

        dispatcher.updateSettings { it.copy(autoHideWhenHardwareConnected = false) }
        assertTrue(dispatcher.isFloatingBallVisible.value)

        dispatcher.setBallManuallyHidden(true)
        assertFalse(dispatcher.isFloatingBallVisible.value)
    }

    @Test fun virtualModifierCyclesOneShotAndLockedAndReleasesCleanly() {
        val events = mutableListOf<DesktopInputEvent>()
        val dispatcher = InputDispatcher(clock = { 100L })
        dispatcher.attachSink("test") { events.add(it) }

        // OFF -> ONE_SHOT
        dispatcher.cycleVirtualModifier(ModifierKind.CTRL)
        assertTrue(dispatcher.modifierState.value.ctrl)
        assertTrue(ModifierKind.CTRL in dispatcher.modifierState.value.oneShot)

        // Tapping C consumes oneShot Ctrl after KeyUp(C)
        dispatcher.sendKeyTap(DesktopKey.C, InputSource.VIRTUAL_KEYBOARD)
        val cDown = events.filterIsInstance<DesktopInputEvent.KeyDown>().first { it.key == DesktopKey.C }
        assertTrue(cDown.modifiers.ctrl)
        assertFalse(dispatcher.modifierState.value.ctrl)

        // OFF -> ONE_SHOT -> LOCKED
        dispatcher.cycleVirtualModifier(ModifierKind.SHIFT)
        dispatcher.cycleVirtualModifier(ModifierKind.SHIFT)
        assertTrue(ModifierKind.SHIFT in dispatcher.modifierState.value.locked)

        // Locked modifier stays active across key taps until released
        dispatcher.sendKeyTap(DesktopKey.A, InputSource.VIRTUAL_KEYBOARD)
        assertTrue(dispatcher.modifierState.value.shift)

        dispatcher.releaseAllModifiers()
        assertFalse(dispatcher.modifierState.value.anyActive)
    }

    @Test fun focusLossReleasesHeldKeysModifiersAndMouseButtons() {
        val events = mutableListOf<DesktopInputEvent>()
        val dispatcher = InputDispatcher(clock = { 200L })
        dispatcher.attachSink("test") { events.add(it) }

        dispatcher.sendKeyDown(DesktopKey.ALT_L, InputSource.PHYSICAL_KEYBOARD)
        dispatcher.sendKeyDown(DesktopKey.TAB, InputSource.PHYSICAL_KEYBOARD)
        dispatcher.sendMouseButton(MouseButton.LEFT, pressed = true, source = InputSource.PHYSICAL_MOUSE)
        assertTrue(MouseButton.LEFT in dispatcher.pressedMouseButtons.value)

        dispatcher.onFocusChanged(false)

        assertFalse(dispatcher.modifierState.value.anyActive)
        assertTrue(dispatcher.pressedMouseButtons.value.isEmpty())
        assertTrue(events.any { it is DesktopInputEvent.MouseButtonEvent && !it.pressed && it.button == MouseButton.LEFT })
        assertTrue(events.any { it is DesktopInputEvent.KeyUp && it.key == DesktopKey.ALT_L })
    }

    @Test fun mouseMoveClickAndScrollReachUnifiedSink() {
        val events = mutableListOf<DesktopInputEvent>()
        val dispatcher = InputDispatcher(InputSettings(trackpadSensitivity = 2.0f), clock = { 300L })
        dispatcher.attachSink("sink") { events.add(it) }

        dispatcher.sendMouseMove(10f, -5f, InputSource.VIRTUAL_TRACKPAD)
        dispatcher.sendMouseClick(MouseButton.RIGHT, InputSource.VIRTUAL_TRACKPAD, doubleClick = false)
        dispatcher.sendMouseScroll(0f, -1.5f, InputSource.PHYSICAL_MOUSE)

        val move = events.filterIsInstance<DesktopInputEvent.MouseMove>().single()
        assertEquals(20f, move.deltaX, 0.01f)
        assertEquals(-10f, move.deltaY, 0.01f)
        assertEquals(2, events.filterIsInstance<DesktopInputEvent.MouseButtonEvent>().size)
        assertEquals(1, events.filterIsInstance<DesktopInputEvent.MouseScroll>().size)
    }
}
