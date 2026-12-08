package io.github.irulune.windroid.input

import android.content.Context
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import io.github.irulune.windroid.core.input.ConnectedInputDevices
import io.github.irulune.windroid.core.input.DesktopKey
import io.github.irulune.windroid.core.input.InputDispatcher
import io.github.irulune.windroid.core.input.InputSource
import io.github.irulune.windroid.core.input.MouseButton

/**
 * Bridges native Android InputManager, physical USB/Bluetooth KeyEvents, physical mouse
 * MotionEvents (hover, click, double-click, drag, wheel), and Pointer Capture into InputDispatcher.
 */
class AndroidInputBridge(
    context: Context,
    private val dispatcher: InputDispatcher,
) : InputManager.InputDeviceListener {

    private val inputManager = context.getSystemService(Context.INPUT_SERVICE) as? InputManager
    private var listenerRegistered = false

    @Volatile var sessionHasFocus: Boolean = false
        private set

    private var lastPointerX: Float? = null
    private var lastPointerY: Float? = null
    private var lastPrimaryPressMillis: Long = 0L

    fun startListening() {
        refreshConnectedDevices()
        if (!listenerRegistered && inputManager != null) {
            inputManager.registerInputDeviceListener(this, Handler(Looper.getMainLooper()))
            listenerRegistered = true
        }
    }

    fun stopListening() {
        if (listenerRegistered && inputManager != null) {
            inputManager.unregisterInputDeviceListener(this)
            listenerRegistered = false
        }
    }

    fun setSessionFocus(focused: Boolean) {
        if (sessionHasFocus == focused) return
        sessionHasFocus = focused
        if (!focused) {
            lastPointerX = null
            lastPointerY = null
        }
        dispatcher.onFocusChanged(focused)
    }

    fun refreshConnectedDevices() {
        val im = inputManager ?: return
        val keyboards = mutableListOf<String>()
        val mice = mutableListOf<String>()

        for (id in im.inputDeviceIds) {
            val device = im.getInputDevice(id) ?: continue
            if (device.isVirtual || id < 0) continue
            val sources = device.sources

            val isAlphabeticKeyboard = (sources and InputDevice.SOURCE_KEYBOARD) == InputDevice.SOURCE_KEYBOARD &&
                device.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC
            if (isAlphabeticKeyboard) {
                keyboards.add(device.name.ifBlank { "External Keyboard #$id" })
            }

            val isMouseLike = (sources and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE ||
                (sources and InputDevice.SOURCE_MOUSE_RELATIVE) == InputDevice.SOURCE_MOUSE_RELATIVE ||
                (sources and InputDevice.SOURCE_TRACKBALL) == InputDevice.SOURCE_TRACKBALL ||
                ((sources and InputDevice.SOURCE_TOUCHPAD) == InputDevice.SOURCE_TOUCHPAD &&
                    (sources and InputDevice.SOURCE_TOUCHSCREEN) != InputDevice.SOURCE_TOUCHSCREEN)
            if (isMouseLike) {
                mice.add(device.name.ifBlank { "External Mouse #$id" })
            }
        }

        dispatcher.updateConnectedDevices(
            ConnectedInputDevices(
                keyboardNames = keyboards.distinct(),
                mouseNames = mice.distinct(),
            ),
        )
    }

    override fun onInputDeviceAdded(deviceId: Int) = refreshConnectedDevices()
    override fun onInputDeviceRemoved(deviceId: Int) = refreshConnectedDevices()
    override fun onInputDeviceChanged(deviceId: Int) = refreshConnectedDevices()

    /**
     * Forwards physical keyboard events when the active Windows session owns focus.
     * Lets hardware volume/power keys pass through to Android.
     */
    fun handleKeyEvent(event: KeyEvent): Boolean {
        if (!sessionHasFocus) return false

        when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP,
            KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_VOLUME_MUTE,
            KeyEvent.KEYCODE_POWER,
            -> return false
        }

        val desktopKey = KEYCODE_MAP[event.keyCode] ?: return false
        return when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                dispatcher.sendKeyDown(
                    key = desktopKey,
                    source = InputSource.PHYSICAL_KEYBOARD,
                    isRepeat = event.repeatCount > 0,
                )
                true
            }
            KeyEvent.ACTION_UP -> {
                dispatcher.sendKeyUp(
                    key = desktopKey,
                    source = InputSource.PHYSICAL_KEYBOARD,
                )
                true
            }
            else -> false
        }
    }

    /** Handles physical mouse hover, drag, wheel scrolling, and left/right/middle/extra buttons. */
    fun handleMouseEvent(event: MotionEvent, viewportWidth: Int, viewportHeight: Int): Boolean {
        if (!sessionHasFocus) return false
        if (!isPointerSource(event)) return false

        val w = viewportWidth.coerceAtLeast(1).toFloat()
        val h = viewportHeight.coerceAtLeast(1).toFloat()

        when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_MOVE,
            MotionEvent.ACTION_MOVE,
            -> {
                val x = event.x
                val y = event.y
                val dx = lastPointerX?.let { x - it } ?: 0f
                val dy = lastPointerY?.let { y - it } ?: 0f
                lastPointerX = x
                lastPointerY = y
                dispatcher.sendMouseMove(
                    deltaX = dx,
                    deltaY = dy,
                    source = InputSource.PHYSICAL_MOUSE,
                    absoluteX = (x / w).coerceIn(0f, 1f),
                    absoluteY = (y / h).coerceIn(0f, 1f),
                    isRelative = false,
                )
                return true
            }

            MotionEvent.ACTION_BUTTON_PRESS,
            MotionEvent.ACTION_DOWN,
            -> {
                val button = mapActionButton(event.actionButton) ?: mapButtonState(event.buttonState)
                val now = event.eventTime
                val isDouble = button == MouseButton.LEFT && (now - lastPrimaryPressMillis) in 1L..DOUBLE_CLICK_MS
                if (button == MouseButton.LEFT) lastPrimaryPressMillis = now
                lastPointerX = event.x
                lastPointerY = event.y
                dispatcher.sendMouseButton(button, pressed = true, source = InputSource.PHYSICAL_MOUSE, isDoubleClick = isDouble)
                return true
            }

            MotionEvent.ACTION_BUTTON_RELEASE,
            MotionEvent.ACTION_UP,
            -> {
                val button = mapActionButton(event.actionButton) ?: MouseButton.LEFT
                dispatcher.sendMouseButton(button, pressed = false, source = InputSource.PHYSICAL_MOUSE)
                return true
            }

            MotionEvent.ACTION_SCROLL -> {
                val vScroll = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
                val hScroll = event.getAxisValue(MotionEvent.AXIS_HSCROLL)
                dispatcher.sendMouseScroll(hScroll, vScroll, InputSource.PHYSICAL_MOUSE)
                return true
            }
        }
        return false
    }

    /** Handles Android O+ captured pointer relative deltas when Pointer Capture is active. */
    fun handleCapturedPointerEvent(event: MotionEvent): Boolean {
        if (!sessionHasFocus) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_HOVER_MOVE -> {
                dispatcher.sendMouseMove(
                    deltaX = event.x,
                    deltaY = event.y,
                    source = InputSource.PHYSICAL_MOUSE,
                    isRelative = true,
                )
                return true
            }
            MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_DOWN -> {
                val button = mapActionButton(event.actionButton) ?: mapButtonState(event.buttonState)
                val now = event.eventTime
                val isDouble = button == MouseButton.LEFT && (now - lastPrimaryPressMillis) in 1L..DOUBLE_CLICK_MS
                if (button == MouseButton.LEFT) lastPrimaryPressMillis = now
                dispatcher.sendMouseButton(button, pressed = true, source = InputSource.PHYSICAL_MOUSE, isDoubleClick = isDouble)
                return true
            }
            MotionEvent.ACTION_BUTTON_RELEASE, MotionEvent.ACTION_UP -> {
                val button = mapActionButton(event.actionButton) ?: MouseButton.LEFT
                dispatcher.sendMouseButton(button, pressed = false, source = InputSource.PHYSICAL_MOUSE)
                return true
            }
            MotionEvent.ACTION_SCROLL -> {
                dispatcher.sendMouseScroll(
                    deltaHorizontal = event.getAxisValue(MotionEvent.AXIS_HSCROLL),
                    deltaVertical = event.getAxisValue(MotionEvent.AXIS_VSCROLL),
                    source = InputSource.PHYSICAL_MOUSE,
                )
                return true
            }
        }
        return false
    }

    private fun isPointerSource(event: MotionEvent): Boolean =
        event.isFromSource(InputDevice.SOURCE_MOUSE) ||
            event.isFromSource(InputDevice.SOURCE_MOUSE_RELATIVE) ||
            event.isFromSource(InputDevice.SOURCE_TOUCHPAD) ||
            event.isFromSource(InputDevice.SOURCE_TRACKBALL)

    private fun mapActionButton(actionButton: Int): MouseButton? = when (actionButton) {
        MotionEvent.BUTTON_PRIMARY -> MouseButton.LEFT
        MotionEvent.BUTTON_SECONDARY -> MouseButton.RIGHT
        MotionEvent.BUTTON_TERTIARY -> MouseButton.MIDDLE
        MotionEvent.BUTTON_BACK -> MouseButton.BACK
        MotionEvent.BUTTON_FORWARD -> MouseButton.FORWARD
        else -> null
    }

    private fun mapButtonState(buttonState: Int): MouseButton = when {
        (buttonState and MotionEvent.BUTTON_SECONDARY) != 0 -> MouseButton.RIGHT
        (buttonState and MotionEvent.BUTTON_TERTIARY) != 0 -> MouseButton.MIDDLE
        (buttonState and MotionEvent.BUTTON_BACK) != 0 -> MouseButton.BACK
        (buttonState and MotionEvent.BUTTON_FORWARD) != 0 -> MouseButton.FORWARD
        else -> MouseButton.LEFT
    }

    companion object {
        private const val DOUBLE_CLICK_MS = 350L

        private val KEYCODE_MAP: Map<Int, DesktopKey> = mapOf(
            KeyEvent.KEYCODE_CTRL_LEFT to DesktopKey.CTRL_L,
            KeyEvent.KEYCODE_CTRL_RIGHT to DesktopKey.CTRL_R,
            KeyEvent.KEYCODE_ALT_LEFT to DesktopKey.ALT_L,
            KeyEvent.KEYCODE_ALT_RIGHT to DesktopKey.ALT_R,
            KeyEvent.KEYCODE_SHIFT_LEFT to DesktopKey.SHIFT_L,
            KeyEvent.KEYCODE_SHIFT_RIGHT to DesktopKey.SHIFT_R,
            KeyEvent.KEYCODE_META_LEFT to DesktopKey.WIN_L,
            KeyEvent.KEYCODE_META_RIGHT to DesktopKey.WIN_R,

            KeyEvent.KEYCODE_ESCAPE to DesktopKey.ESCAPE,
            KeyEvent.KEYCODE_TAB to DesktopKey.TAB,
            KeyEvent.KEYCODE_ENTER to DesktopKey.ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER to DesktopKey.ENTER,
            KeyEvent.KEYCODE_DEL to DesktopKey.BACKSPACE,
            KeyEvent.KEYCODE_FORWARD_DEL to DesktopKey.DELETE,
            KeyEvent.KEYCODE_INSERT to DesktopKey.INSERT,
            KeyEvent.KEYCODE_MOVE_HOME to DesktopKey.HOME,
            KeyEvent.KEYCODE_MOVE_END to DesktopKey.END,
            KeyEvent.KEYCODE_PAGE_UP to DesktopKey.PAGE_UP,
            KeyEvent.KEYCODE_PAGE_DOWN to DesktopKey.PAGE_DOWN,
            KeyEvent.KEYCODE_CAPS_LOCK to DesktopKey.CAPS_LOCK,
            KeyEvent.KEYCODE_SPACE to DesktopKey.SPACE,

            KeyEvent.KEYCODE_DPAD_UP to DesktopKey.ARROW_UP,
            KeyEvent.KEYCODE_DPAD_DOWN to DesktopKey.ARROW_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT to DesktopKey.ARROW_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT to DesktopKey.ARROW_RIGHT,

            KeyEvent.KEYCODE_F1 to DesktopKey.F1,
            KeyEvent.KEYCODE_F2 to DesktopKey.F2,
            KeyEvent.KEYCODE_F3 to DesktopKey.F3,
            KeyEvent.KEYCODE_F4 to DesktopKey.F4,
            KeyEvent.KEYCODE_F5 to DesktopKey.F5,
            KeyEvent.KEYCODE_F6 to DesktopKey.F6,
            KeyEvent.KEYCODE_F7 to DesktopKey.F7,
            KeyEvent.KEYCODE_F8 to DesktopKey.F8,
            KeyEvent.KEYCODE_F9 to DesktopKey.F9,
            KeyEvent.KEYCODE_F10 to DesktopKey.F10,
            KeyEvent.KEYCODE_F11 to DesktopKey.F11,
            KeyEvent.KEYCODE_F12 to DesktopKey.F12,

            KeyEvent.KEYCODE_0 to DesktopKey.DIGIT_0,
            KeyEvent.KEYCODE_1 to DesktopKey.DIGIT_1,
            KeyEvent.KEYCODE_2 to DesktopKey.DIGIT_2,
            KeyEvent.KEYCODE_3 to DesktopKey.DIGIT_3,
            KeyEvent.KEYCODE_4 to DesktopKey.DIGIT_4,
            KeyEvent.KEYCODE_5 to DesktopKey.DIGIT_5,
            KeyEvent.KEYCODE_6 to DesktopKey.DIGIT_6,
            KeyEvent.KEYCODE_7 to DesktopKey.DIGIT_7,
            KeyEvent.KEYCODE_8 to DesktopKey.DIGIT_8,
            KeyEvent.KEYCODE_9 to DesktopKey.DIGIT_9,

            KeyEvent.KEYCODE_A to DesktopKey.A,
            KeyEvent.KEYCODE_B to DesktopKey.B,
            KeyEvent.KEYCODE_C to DesktopKey.C,
            KeyEvent.KEYCODE_D to DesktopKey.D,
            KeyEvent.KEYCODE_E to DesktopKey.E,
            KeyEvent.KEYCODE_F to DesktopKey.F,
            KeyEvent.KEYCODE_G to DesktopKey.G,
            KeyEvent.KEYCODE_H to DesktopKey.H,
            KeyEvent.KEYCODE_I to DesktopKey.I,
            KeyEvent.KEYCODE_J to DesktopKey.J,
            KeyEvent.KEYCODE_K to DesktopKey.K,
            KeyEvent.KEYCODE_L to DesktopKey.L,
            KeyEvent.KEYCODE_M to DesktopKey.M,
            KeyEvent.KEYCODE_N to DesktopKey.N,
            KeyEvent.KEYCODE_O to DesktopKey.O,
            KeyEvent.KEYCODE_P to DesktopKey.P,
            KeyEvent.KEYCODE_Q to DesktopKey.Q,
            KeyEvent.KEYCODE_R to DesktopKey.R,
            KeyEvent.KEYCODE_S to DesktopKey.S,
            KeyEvent.KEYCODE_T to DesktopKey.T,
            KeyEvent.KEYCODE_U to DesktopKey.U,
            KeyEvent.KEYCODE_V to DesktopKey.V,
            KeyEvent.KEYCODE_W to DesktopKey.W,
            KeyEvent.KEYCODE_X to DesktopKey.X,
            KeyEvent.KEYCODE_Y to DesktopKey.Y,
            KeyEvent.KEYCODE_Z to DesktopKey.Z,

            KeyEvent.KEYCODE_MINUS to DesktopKey.MINUS,
            KeyEvent.KEYCODE_EQUALS to DesktopKey.EQUALS,
            KeyEvent.KEYCODE_LEFT_BRACKET to DesktopKey.LEFT_BRACKET,
            KeyEvent.KEYCODE_RIGHT_BRACKET to DesktopKey.RIGHT_BRACKET,
            KeyEvent.KEYCODE_BACKSLASH to DesktopKey.BACKSLASH,
            KeyEvent.KEYCODE_SEMICOLON to DesktopKey.SEMICOLON,
            KeyEvent.KEYCODE_APOSTROPHE to DesktopKey.APOSTROPHE,
            KeyEvent.KEYCODE_GRAVE to DesktopKey.GRAVE,
            KeyEvent.KEYCODE_COMMA to DesktopKey.COMMA,
            KeyEvent.KEYCODE_PERIOD to DesktopKey.PERIOD,
            KeyEvent.KEYCODE_SLASH to DesktopKey.SLASH,
        )
    }
}
