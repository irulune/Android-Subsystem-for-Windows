package io.github.irulune.windroid.core.input

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

/** Canonical desktop keys shared across physical keyboards, virtual QWERTY, and special-keys panel. */
enum class DesktopKey(
    val label: String,
    val x11KeySym: Int,
    val winVk: Int,
    val isModifier: Boolean = false,
) {
    CTRL_L("Ctrl", 0xFFE3, 0xA2, isModifier = true),
    CTRL_R("RCtrl", 0xFFE4, 0xA3, isModifier = true),
    ALT_L("Alt", 0xFFE9, 0xA4, isModifier = true),
    ALT_R("RAlt", 0xFFEA, 0xA5, isModifier = true),
    SHIFT_L("Shift", 0xFFE1, 0xA0, isModifier = true),
    SHIFT_R("RShift", 0xFFE2, 0xA1, isModifier = true),
    WIN_L("Win", 0xFFEB, 0x5B, isModifier = true),
    WIN_R("RWin", 0xFFEC, 0x5C, isModifier = true),

    ESCAPE("Esc", 0xFF1B, 0x1B),
    TAB("Tab", 0xFF09, 0x09),
    ENTER("Enter", 0xFF0D, 0x0D),
    BACKSPACE("Bksp", 0xFF08, 0x08),
    DELETE("Del", 0xFFFF, 0x2E),
    INSERT("Ins", 0xFF63, 0x2D),
    HOME("Home", 0xFF50, 0x24),
    END("End", 0xFF57, 0x23),
    PAGE_UP("PgUp", 0xFF55, 0x21),
    PAGE_DOWN("PgDn", 0xFF56, 0x22),
    CAPS_LOCK("Caps", 0xFFE5, 0x14),
    SPACE("Space", 0x0020, 0x20),

    ARROW_UP("Up", 0xFF52, 0x26),
    ARROW_DOWN("Down", 0xFF54, 0x28),
    ARROW_LEFT("Left", 0xFF51, 0x25),
    ARROW_RIGHT("Right", 0xFF53, 0x27),

    F1("F1", 0xFFBE, 0x70),
    F2("F2", 0xFFBF, 0x71),
    F3("F3", 0xFFC0, 0x72),
    F4("F4", 0xFFC1, 0x73),
    F5("F5", 0xFFC2, 0x74),
    F6("F6", 0xFFC3, 0x75),
    F7("F7", 0xFFC4, 0x76),
    F8("F8", 0xFFC5, 0x77),
    F9("F9", 0xFFC6, 0x78),
    F10("F10", 0xFFC7, 0x79),
    F11("F11", 0xFFC8, 0x7A),
    F12("F12", 0xFFC9, 0x7B),

    DIGIT_0("0", 0x0030, 0x30),
    DIGIT_1("1", 0x0031, 0x31),
    DIGIT_2("2", 0x0032, 0x32),
    DIGIT_3("3", 0x0033, 0x33),
    DIGIT_4("4", 0x0034, 0x34),
    DIGIT_5("5", 0x0035, 0x35),
    DIGIT_6("6", 0x0036, 0x36),
    DIGIT_7("7", 0x0037, 0x37),
    DIGIT_8("8", 0x0038, 0x38),
    DIGIT_9("9", 0x0039, 0x39),

    A("A", 0x0061, 0x41),
    B("B", 0x0062, 0x42),
    C("C", 0x0063, 0x43),
    D("D", 0x0064, 0x44),
    E("E", 0x0065, 0x45),
    F("F", 0x0066, 0x46),
    G("G", 0x0067, 0x47),
    H("H", 0x0068, 0x48),
    I("I", 0x0069, 0x49),
    J("J", 0x006A, 0x4A),
    K("K", 0x006B, 0x4B),
    L("L", 0x006C, 0x4C),
    M("M", 0x006D, 0x4D),
    N("N", 0x006E, 0x4E),
    O("O", 0x006F, 0x4F),
    P("P", 0x0070, 0x50),
    Q("Q", 0x0071, 0x51),
    R("R", 0x0072, 0x52),
    S("S", 0x0073, 0x53),
    T("T", 0x0074, 0x54),
    U("U", 0x0075, 0x55),
    V("V", 0x0076, 0x56),
    W("W", 0x0077, 0x57),
    X("X", 0x0078, 0x58),
    Y("Y", 0x0079, 0x59),
    Z("Z", 0x007A, 0x5A),

    MINUS("-", 0x002D, 0xBD),
    EQUALS("=", 0x003D, 0xBB),
    LEFT_BRACKET("[", 0x005B, 0xDB),
    RIGHT_BRACKET("]", 0x005D, 0xDD),
    BACKSLASH("\\", 0x005C, 0xDC),
    SEMICOLON(";", 0x003B, 0xBA),
    APOSTROPHE("'", 0x0027, 0xDE),
    GRAVE("`", 0x0060, 0xC0),
    COMMA(",", 0x002C, 0xBC),
    PERIOD(".", 0x002E, 0xBE),
    SLASH("/", 0x002F, 0xBF),
}

enum class ModifierKind { CTRL, ALT, SHIFT, WIN }

enum class MouseButton(val label: String, val x11Button: Int) {
    LEFT("Left", 1),
    MIDDLE("Middle", 2),
    RIGHT("Right", 3),
    BACK("Back", 8),
    FORWARD("Forward", 9),
}

enum class InputSource(val label: String) {
    PHYSICAL_KEYBOARD("Physical keyboard"),
    PHYSICAL_MOUSE("Physical mouse"),
    VIRTUAL_KEYBOARD("Virtual keyboard"),
    VIRTUAL_TRACKPAD("Virtual trackpad"),
    SPECIAL_KEYS("Special keys"),
}

data class ModifierState(
    val held: Set<ModifierKind> = emptySet(),
    val oneShot: Set<ModifierKind> = emptySet(),
    val locked: Set<ModifierKind> = emptySet(),
) {
    val active: Set<ModifierKind> get() = held + oneShot + locked
    val ctrl: Boolean get() = ModifierKind.CTRL in active
    val alt: Boolean get() = ModifierKind.ALT in active
    val shift: Boolean get() = ModifierKind.SHIFT in active
    val win: Boolean get() = ModifierKind.WIN in active
    val anyActive: Boolean get() = active.isNotEmpty()
}

sealed interface DesktopInputEvent {
    val source: InputSource
    val timestampMillis: Long

    data class KeyDown(
        val key: DesktopKey,
        val modifiers: ModifierState,
        val isRepeat: Boolean = false,
        override val source: InputSource,
        override val timestampMillis: Long,
    ) : DesktopInputEvent

    data class KeyUp(
        val key: DesktopKey,
        val modifiers: ModifierState,
        override val source: InputSource,
        override val timestampMillis: Long,
    ) : DesktopInputEvent

    data class TextInput(
        val text: String,
        override val source: InputSource,
        override val timestampMillis: Long,
    ) : DesktopInputEvent

    data class MouseMove(
        val deltaX: Float,
        val deltaY: Float,
        val absoluteX: Float? = null,
        val absoluteY: Float? = null,
        val isRelative: Boolean = true,
        override val source: InputSource,
        override val timestampMillis: Long,
    ) : DesktopInputEvent

    data class MouseButtonEvent(
        val button: MouseButton,
        val pressed: Boolean,
        val isDoubleClick: Boolean = false,
        override val source: InputSource,
        override val timestampMillis: Long,
    ) : DesktopInputEvent

    data class MouseScroll(
        val deltaHorizontal: Float,
        val deltaVertical: Float,
        override val source: InputSource,
        override val timestampMillis: Long,
    ) : DesktopInputEvent

    data class FocusChanged(
        val hasFocus: Boolean,
        override val source: InputSource = InputSource.PHYSICAL_KEYBOARD,
        override val timestampMillis: Long,
    ) : DesktopInputEvent
}

@Serializable
data class InputSettings(
    val floatingBallEnabled: Boolean = true,
    val autoHideWhenHardwareConnected: Boolean = true,
    val ballOpacity: Float = 0.78f,
    val ballSizeDp: Float = 52f,
    val ballXFraction: Float = 0.88f,
    val ballYFraction: Float = 0.70f,
    val trackpadSensitivity: Float = 1.4f,
    val tapToClick: Boolean = true,
    val pointerCaptureEnabled: Boolean = false,
    val allowModifierLock: Boolean = true,
    val useSystemOverlay: Boolean = false,
)

data class ConnectedInputDevices(
    val keyboardNames: List<String> = emptyList(),
    val mouseNames: List<String> = emptyList(),
) {
    val hasPhysicalKeyboard: Boolean get() = keyboardNames.isNotEmpty()
    val hasPhysicalMouse: Boolean get() = mouseNames.isNotEmpty()
    val hasAnyPhysicalInput: Boolean get() = hasPhysicalKeyboard || hasPhysicalMouse
}

fun interface InputEventSink {
    fun onDesktopInput(event: DesktopInputEvent)
}

/**
 * Unified input pipeline for physical USB/Bluetooth devices, virtual keyboard,
 * virtual trackpad, and special-keys panel. Prevents conflicts and stuck modifiers.
 */
class InputDispatcher(
    initialSettings: InputSettings = InputSettings(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val mutableSettings = MutableStateFlow(initialSettings)
    val settings: StateFlow<InputSettings> = mutableSettings.asStateFlow()

    private val mutableDevices = MutableStateFlow(ConnectedInputDevices())
    val connectedDevices: StateFlow<ConnectedInputDevices> = mutableDevices.asStateFlow()

    private val mutableModifiers = MutableStateFlow(ModifierState())
    val modifierState: StateFlow<ModifierState> = mutableModifiers.asStateFlow()

    private val mutableCursor = MutableStateFlow(0.5f to 0.5f)
    val normalizedCursor: StateFlow<Pair<Float, Float>> = mutableCursor.asStateFlow()

    private val mutableBallVisible = MutableStateFlow(computeBallVisible(initialSettings, ConnectedInputDevices(), manuallyHidden = false))
    val isFloatingBallVisible: StateFlow<Boolean> = mutableBallVisible.asStateFlow()

    private val mutableManuallyHidden = MutableStateFlow(false)
    val isManuallyHidden: StateFlow<Boolean> = mutableManuallyHidden.asStateFlow()

    private val mutablePressedMouseButtons = MutableStateFlow<Set<MouseButton>>(emptySet())
    val pressedMouseButtons: StateFlow<Set<MouseButton>> = mutablePressedMouseButtons.asStateFlow()

    private val mutableEvents = MutableSharedFlow<DesktopInputEvent>(extraBufferCapacity = 128)
    val events: SharedFlow<DesktopInputEvent> = mutableEvents.asSharedFlow()

    private val mutableRecentLog = MutableStateFlow<List<DesktopInputEvent>>(emptyList())
    val recentLog: StateFlow<List<DesktopInputEvent>> = mutableRecentLog.asStateFlow()

    private val heldModifiersBySource = HashMap<ModifierKind, MutableSet<InputSource>>()
    private val activeKeysBySource = HashMap<Pair<InputSource, DesktopKey>, Boolean>()
    private val sinks = LinkedHashMap<String, InputEventSink>()

    @Synchronized
    fun attachSink(id: String, sink: InputEventSink) {
        sinks[id] = sink
    }

    @Synchronized
    fun detachSink(id: String) {
        sinks.remove(id)
    }

    @Synchronized
    fun updateSettings(transform: (InputSettings) -> InputSettings) {
        val updated = transform(mutableSettings.value).let { s ->
            s.copy(
                ballOpacity = s.ballOpacity.coerceIn(0.25f, 1.0f),
                ballSizeDp = s.ballSizeDp.coerceIn(36f, 80f),
                ballXFraction = s.ballXFraction.coerceIn(0f, 1f),
                ballYFraction = s.ballYFraction.coerceIn(0f, 1f),
                trackpadSensitivity = s.trackpadSensitivity.coerceIn(0.3f, 4.0f),
            )
        }
        mutableSettings.value = updated
        refreshBallVisibility()
    }

    @Synchronized
    fun setBallManuallyHidden(hidden: Boolean) {
        mutableManuallyHidden.value = hidden
        refreshBallVisibility()
    }

    @Synchronized
    fun updateConnectedDevices(devices: ConnectedInputDevices) {
        mutableDevices.value = devices
        refreshBallVisibility()
    }

    @Synchronized
    fun sendKeyDown(key: DesktopKey, source: InputSource, isRepeat: Boolean = false) {
        val modKind = key.toModifierKind()
        if (modKind != null) {
            heldModifiersBySource.getOrPut(modKind) { mutableSetOf() }.add(source)
            recomputeModifierState()
        }
        activeKeysBySource[source to key] = true
        emit(DesktopInputEvent.KeyDown(key, mutableModifiers.value, isRepeat, source, clock()))
    }

    @Synchronized
    fun sendKeyUp(key: DesktopKey, source: InputSource) {
        val modKind = key.toModifierKind()
        if (modKind != null) {
            heldModifiersBySource[modKind]?.remove(source)
            recomputeModifierState()
        }
        activeKeysBySource.remove(source to key)
        emit(DesktopInputEvent.KeyUp(key, mutableModifiers.value, source, clock()))
    }

    @Synchronized
    fun sendKeyTap(key: DesktopKey, source: InputSource) {
        sendKeyDown(key, source, isRepeat = false)
        sendKeyUp(key, source)
        if (!key.isModifier && mutableModifiers.value.oneShot.isNotEmpty()) {
            val prevOneShot = mutableModifiers.value.oneShot
            mutableModifiers.value = mutableModifiers.value.copy(oneShot = emptySet())
            for (kind in prevOneShot) {
                if (kind !in mutableModifiers.value.active) {
                    emit(DesktopInputEvent.KeyUp(kind.primaryKey(), mutableModifiers.value, source, clock()))
                }
            }
        }
    }

    @Synchronized
    fun sendShortcut(modifiers: List<ModifierKind>, key: DesktopKey, source: InputSource) {
        val pressedNow = mutableListOf<ModifierKind>()
        for (mod in modifiers) {
            if (mod !in mutableModifiers.value.active) {
                pressedNow.add(mod)
                sendKeyDown(mod.primaryKey(), source)
            }
        }
        sendKeyTap(key, source)
        for (mod in pressedNow.asReversed()) {
            sendKeyUp(mod.primaryKey(), source)
        }
    }

    /**
     * Cycles a virtual modifier:
     * OFF -> ONE_SHOT -> LOCKED (if allowModifierLock) -> OFF.
     */
    @Synchronized
    fun cycleVirtualModifier(kind: ModifierKind, source: InputSource = InputSource.VIRTUAL_KEYBOARD) {
        val cur = mutableModifiers.value
        val allowLock = mutableSettings.value.allowModifierLock
        when {
            kind in cur.locked -> {
                mutableModifiers.value = cur.copy(locked = cur.locked - kind)
                emit(DesktopInputEvent.KeyUp(kind.primaryKey(), mutableModifiers.value, source, clock()))
            }
            kind in cur.oneShot && allowLock -> {
                mutableModifiers.value = cur.copy(oneShot = cur.oneShot - kind, locked = cur.locked + kind)
            }
            kind in cur.oneShot -> {
                mutableModifiers.value = cur.copy(oneShot = cur.oneShot - kind)
                emit(DesktopInputEvent.KeyUp(kind.primaryKey(), mutableModifiers.value, source, clock()))
            }
            else -> {
                mutableModifiers.value = cur.copy(oneShot = cur.oneShot + kind)
                emit(DesktopInputEvent.KeyDown(kind.primaryKey(), mutableModifiers.value, false, source, clock()))
            }
        }
    }

    @Synchronized
    fun setModifierLocked(kind: ModifierKind, locked: Boolean, source: InputSource = InputSource.SPECIAL_KEYS) {
        val cur = mutableModifiers.value
        val wasActive = kind in cur.active
        val next = if (locked) {
            cur.copy(oneShot = cur.oneShot - kind, locked = cur.locked + kind)
        } else {
            cur.copy(oneShot = cur.oneShot - kind, locked = cur.locked - kind)
        }
        mutableModifiers.value = next
        if (locked && !wasActive) {
            emit(DesktopInputEvent.KeyDown(kind.primaryKey(), next, false, source, clock()))
        } else if (!locked && wasActive && kind !in next.active) {
            emit(DesktopInputEvent.KeyUp(kind.primaryKey(), next, source, clock()))
        }
    }

    @Synchronized
    fun releaseAllModifiers(source: InputSource = InputSource.SPECIAL_KEYS) {
        val activeBefore = mutableModifiers.value.active
        heldModifiersBySource.clear()
        mutableModifiers.value = ModifierState()
        for (kind in activeBefore) {
            emit(DesktopInputEvent.KeyUp(kind.primaryKey(), mutableModifiers.value, source, clock()))
        }
    }

    @Synchronized
    fun sendText(text: String, source: InputSource = InputSource.VIRTUAL_KEYBOARD) {
        if (text.isEmpty()) return
        emit(DesktopInputEvent.TextInput(text, source, clock()))
    }

    @Synchronized
    fun sendMouseMove(
        deltaX: Float,
        deltaY: Float,
        source: InputSource,
        absoluteX: Float? = null,
        absoluteY: Float? = null,
        isRelative: Boolean = true,
    ) {
        val scaledDx = if (source == InputSource.VIRTUAL_TRACKPAD) {
            deltaX * mutableSettings.value.trackpadSensitivity
        } else {
            deltaX
        }
        val scaledDy = if (source == InputSource.VIRTUAL_TRACKPAD) {
            deltaY * mutableSettings.value.trackpadSensitivity
        } else {
            deltaY
        }
        if (absoluteX != null && absoluteY != null) {
            mutableCursor.value = absoluteX.coerceIn(0f, 1f) to absoluteY.coerceIn(0f, 1f)
        } else {
            val (cx, cy) = mutableCursor.value
            mutableCursor.value = (cx + scaledDx / 1280f).coerceIn(0f, 1f) to
                (cy + scaledDy / 720f).coerceIn(0f, 1f)
        }
        emit(
            DesktopInputEvent.MouseMove(
                deltaX = scaledDx,
                deltaY = scaledDy,
                absoluteX = absoluteX,
                absoluteY = absoluteY,
                isRelative = isRelative,
                source = source,
                timestampMillis = clock(),
            ),
        )
    }

    @Synchronized
    fun sendMouseButton(
        button: MouseButton,
        pressed: Boolean,
        source: InputSource,
        isDoubleClick: Boolean = false,
    ) {
        mutablePressedMouseButtons.value = if (pressed) {
            mutablePressedMouseButtons.value + button
        } else {
            mutablePressedMouseButtons.value - button
        }
        emit(DesktopInputEvent.MouseButtonEvent(button, pressed, isDoubleClick, source, clock()))
    }

    @Synchronized
    fun sendMouseClick(button: MouseButton, source: InputSource, doubleClick: Boolean = false) {
        sendMouseButton(button, pressed = true, source = source, isDoubleClick = doubleClick)
        sendMouseButton(button, pressed = false, source = source, isDoubleClick = doubleClick)
        if (doubleClick) {
            sendMouseButton(button, pressed = true, source = source, isDoubleClick = true)
            sendMouseButton(button, pressed = false, source = source, isDoubleClick = true)
        }
    }

    @Synchronized
    fun sendMouseScroll(deltaHorizontal: Float, deltaVertical: Float, source: InputSource) {
        if (deltaHorizontal == 0f && deltaVertical == 0f) return
        emit(DesktopInputEvent.MouseScroll(deltaHorizontal, deltaVertical, source, clock()))
    }

    @Synchronized
    fun onFocusChanged(hasFocus: Boolean) {
        emit(DesktopInputEvent.FocusChanged(hasFocus, InputSource.PHYSICAL_KEYBOARD, clock()))
        if (!hasFocus) {
            // Release all held keys and buttons cleanly so Alt/Ctrl never get stuck after focus switch.
            releaseAllModifiers(InputSource.PHYSICAL_KEYBOARD)
            for ((source, key) in activeKeysBySource.keys.toList()) {
                activeKeysBySource.remove(source to key)
                emit(DesktopInputEvent.KeyUp(key, mutableModifiers.value, source, clock()))
            }
            for (button in mutablePressedMouseButtons.value.toList()) {
                sendMouseButton(button, pressed = false, source = InputSource.PHYSICAL_MOUSE)
            }
        }
    }

    private fun recomputeModifierState() {
        val held = heldModifiersBySource.filterValues { it.isNotEmpty() }.keys.toSet()
        val cur = mutableModifiers.value
        mutableModifiers.value = cur.copy(held = held)
    }

    private fun refreshBallVisibility() {
        mutableBallVisible.value = computeBallVisible(
            mutableSettings.value,
            mutableDevices.value,
            mutableManuallyHidden.value,
        )
    }

    private fun emit(event: DesktopInputEvent) {
        mutableEvents.tryEmit(event)
        mutableRecentLog.value = (listOf(event) + mutableRecentLog.value).take(40)
        for (sink in sinks.values.toList()) {
            runCatching { sink.onDesktopInput(event) }
        }
    }

    private fun DesktopKey.toModifierKind(): ModifierKind? = when (this) {
        DesktopKey.CTRL_L, DesktopKey.CTRL_R -> ModifierKind.CTRL
        DesktopKey.ALT_L, DesktopKey.ALT_R -> ModifierKind.ALT
        DesktopKey.SHIFT_L, DesktopKey.SHIFT_R -> ModifierKind.SHIFT
        DesktopKey.WIN_L, DesktopKey.WIN_R -> ModifierKind.WIN
        else -> null
    }

    private fun ModifierKind.primaryKey(): DesktopKey = when (this) {
        ModifierKind.CTRL -> DesktopKey.CTRL_L
        ModifierKind.ALT -> DesktopKey.ALT_L
        ModifierKind.SHIFT -> DesktopKey.SHIFT_L
        ModifierKind.WIN -> DesktopKey.WIN_L
    }

    private fun computeBallVisible(
        settings: InputSettings,
        devices: ConnectedInputDevices,
        manuallyHidden: Boolean,
    ): Boolean {
        if (!settings.floatingBallEnabled || manuallyHidden) return false
        if (settings.autoHideWhenHardwareConnected && devices.hasPhysicalKeyboard && devices.hasPhysicalMouse) {
            return false
        }
        return true
    }
}
