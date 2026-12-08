package io.github.irulune.windroid.ui.input

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.irulune.windroid.core.input.DesktopKey
import io.github.irulune.windroid.core.input.InputDispatcher
import io.github.irulune.windroid.core.input.InputSource
import io.github.irulune.windroid.core.input.ModifierKind
import io.github.irulune.windroid.ui.theme.WinDroidTeal

/** Desktop-focused virtual QWERTY keyboard sending unified DesktopKey events to the active session. */
@Composable
fun VirtualKeyboardPanel(
    dispatcher: InputDispatcher,
    modifier: Modifier = Modifier,
) {
    val modifiers by dispatcher.modifierState.collectAsState()
    var showFunctionRow by remember { mutableStateOf(false) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        // Common desktop shortcuts + Fn row toggle + Release modifiers
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(
                selected = showFunctionRow,
                onClick = { showFunctionRow = !showFunctionRow },
                label = { Text("F1-F12", fontSize = 11.sp) },
            )
            if (modifiers.anyActive) {
                OutlinedButton(
                    onClick = { dispatcher.releaseAllModifiers(InputSource.VIRTUAL_KEYBOARD) },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier.height(30.dp),
                ) {
                    Text("Release Modifiers", fontSize = 11.sp)
                }
            }
            ShortcutQuickChip("Ctrl+C") {
                dispatcher.sendShortcut(listOf(ModifierKind.CTRL), DesktopKey.C, InputSource.VIRTUAL_KEYBOARD)
            }
            ShortcutQuickChip("Ctrl+V") {
                dispatcher.sendShortcut(listOf(ModifierKind.CTRL), DesktopKey.V, InputSource.VIRTUAL_KEYBOARD)
            }
            ShortcutQuickChip("Ctrl+X") {
                dispatcher.sendShortcut(listOf(ModifierKind.CTRL), DesktopKey.X, InputSource.VIRTUAL_KEYBOARD)
            }
            ShortcutQuickChip("Ctrl+Z") {
                dispatcher.sendShortcut(listOf(ModifierKind.CTRL), DesktopKey.Z, InputSource.VIRTUAL_KEYBOARD)
            }
            ShortcutQuickChip("Ctrl+S") {
                dispatcher.sendShortcut(listOf(ModifierKind.CTRL), DesktopKey.S, InputSource.VIRTUAL_KEYBOARD)
            }
            ShortcutQuickChip("Ctrl+A") {
                dispatcher.sendShortcut(listOf(ModifierKind.CTRL), DesktopKey.A, InputSource.VIRTUAL_KEYBOARD)
            }
            ShortcutQuickChip("Alt+Tab") {
                dispatcher.sendShortcut(listOf(ModifierKind.ALT), DesktopKey.TAB, InputSource.VIRTUAL_KEYBOARD)
            }
            ShortcutQuickChip("Alt+F4") {
                dispatcher.sendShortcut(listOf(ModifierKind.ALT), DesktopKey.F4, InputSource.VIRTUAL_KEYBOARD)
            }
        }

        if (showFunctionRow) {
            val fKeys = listOf(
                DesktopKey.F1, DesktopKey.F2, DesktopKey.F3, DesktopKey.F4, DesktopKey.F5, DesktopKey.F6,
                DesktopKey.F7, DesktopKey.F8, DesktopKey.F9, DesktopKey.F10, DesktopKey.F11, DesktopKey.F12,
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                fKeys.forEach { key ->
                    KeyboardKeyCap(key.label, Modifier.weight(1f)) {
                        dispatcher.sendKeyTap(key, InputSource.VIRTUAL_KEYBOARD)
                    }
                }
            }
        }

        // Number row
        val numberRow = listOf(
            DesktopKey.ESCAPE to 1f,
            DesktopKey.DIGIT_1 to 1f,
            DesktopKey.DIGIT_2 to 1f,
            DesktopKey.DIGIT_3 to 1f,
            DesktopKey.DIGIT_4 to 1f,
            DesktopKey.DIGIT_5 to 1f,
            DesktopKey.DIGIT_6 to 1f,
            DesktopKey.DIGIT_7 to 1f,
            DesktopKey.DIGIT_8 to 1f,
            DesktopKey.DIGIT_9 to 1f,
            DesktopKey.DIGIT_0 to 1f,
            DesktopKey.MINUS to 0.9f,
            DesktopKey.EQUALS to 0.9f,
            DesktopKey.BACKSPACE to 1.4f,
        )
        KeyRow(numberRow) { dispatcher.sendKeyTap(it, InputSource.VIRTUAL_KEYBOARD) }

        // QWERTY row
        val rowQ = listOf(
            DesktopKey.TAB to 1.25f,
            DesktopKey.Q to 1f,
            DesktopKey.W to 1f,
            DesktopKey.E to 1f,
            DesktopKey.R to 1f,
            DesktopKey.T to 1f,
            DesktopKey.Y to 1f,
            DesktopKey.U to 1f,
            DesktopKey.I to 1f,
            DesktopKey.O to 1f,
            DesktopKey.P to 1f,
            DesktopKey.LEFT_BRACKET to 0.9f,
            DesktopKey.RIGHT_BRACKET to 0.9f,
            DesktopKey.DELETE to 1.25f,
        )
        KeyRow(rowQ) { dispatcher.sendKeyTap(it, InputSource.VIRTUAL_KEYBOARD) }

        // ASDF row
        val rowA = listOf(
            DesktopKey.CAPS_LOCK to 1.3f,
            DesktopKey.A to 1f,
            DesktopKey.S to 1f,
            DesktopKey.D to 1f,
            DesktopKey.F to 1f,
            DesktopKey.G to 1f,
            DesktopKey.H to 1f,
            DesktopKey.J to 1f,
            DesktopKey.K to 1f,
            DesktopKey.L to 1f,
            DesktopKey.SEMICOLON to 0.9f,
            DesktopKey.APOSTROPHE to 0.9f,
            DesktopKey.ENTER to 1.6f,
        )
        KeyRow(rowA) { dispatcher.sendKeyTap(it, InputSource.VIRTUAL_KEYBOARD) }

        // ZXCV row + Up arrow
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            ModifierToggleKey("Shift", ModifierKind.SHIFT, modifiers, Modifier.weight(1.6f)) {
                dispatcher.cycleVirtualModifier(ModifierKind.SHIFT, InputSource.VIRTUAL_KEYBOARD)
            }
            val lettersZ = listOf(
                DesktopKey.Z, DesktopKey.X, DesktopKey.C, DesktopKey.V,
                DesktopKey.B, DesktopKey.N, DesktopKey.M,
                DesktopKey.COMMA, DesktopKey.PERIOD, DesktopKey.SLASH,
            )
            lettersZ.forEach { key ->
                KeyboardKeyCap(key.label, Modifier.weight(1f)) {
                    dispatcher.sendKeyTap(key, InputSource.VIRTUAL_KEYBOARD)
                }
            }
            KeyboardKeyCap("Up", Modifier.weight(1.1f), accent = true) {
                dispatcher.sendKeyTap(DesktopKey.ARROW_UP, InputSource.VIRTUAL_KEYBOARD)
            }
        }

        // Bottom control & arrows row
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            ModifierToggleKey("Ctrl", ModifierKind.CTRL, modifiers, Modifier.weight(1.3f)) {
                dispatcher.cycleVirtualModifier(ModifierKind.CTRL, InputSource.VIRTUAL_KEYBOARD)
            }
            ModifierToggleKey("Win", ModifierKind.WIN, modifiers, Modifier.weight(1.1f)) {
                dispatcher.cycleVirtualModifier(ModifierKind.WIN, InputSource.VIRTUAL_KEYBOARD)
            }
            ModifierToggleKey("Alt", ModifierKind.ALT, modifiers, Modifier.weight(1.2f)) {
                dispatcher.cycleVirtualModifier(ModifierKind.ALT, InputSource.VIRTUAL_KEYBOARD)
            }
            KeyboardKeyCap("Space", Modifier.weight(3.2f)) {
                dispatcher.sendKeyTap(DesktopKey.SPACE, InputSource.VIRTUAL_KEYBOARD)
            }
            KeyboardKeyCap("<", Modifier.weight(0.9f), accent = true) {
                dispatcher.sendKeyTap(DesktopKey.ARROW_LEFT, InputSource.VIRTUAL_KEYBOARD)
            }
            KeyboardKeyCap("v", Modifier.weight(0.9f), accent = true) {
                dispatcher.sendKeyTap(DesktopKey.ARROW_DOWN, InputSource.VIRTUAL_KEYBOARD)
            }
            KeyboardKeyCap(">", Modifier.weight(0.9f), accent = true) {
                dispatcher.sendKeyTap(DesktopKey.ARROW_RIGHT, InputSource.VIRTUAL_KEYBOARD)
            }
        }
    }
}

private val ACCENT_KEYS = setOf(
    DesktopKey.ESCAPE,
    DesktopKey.TAB,
    DesktopKey.BACKSPACE,
    DesktopKey.DELETE,
    DesktopKey.ENTER,
)

@Composable
private fun KeyRow(
    keys: List<Pair<DesktopKey, Float>>,
    onKeyTap: (DesktopKey) -> Unit,
) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        keys.forEach { (key, weight) ->
            KeyboardKeyCap(
                label = key.label,
                modifier = Modifier.weight(weight),
                accent = key in ACCENT_KEYS,
            ) { onKeyTap(key) }
        }
    }
}

@Composable
private fun KeyboardKeyCap(
    label: String,
    modifier: Modifier = Modifier,
    accent: Boolean = false,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = modifier.height(35.dp),
        shape = RoundedCornerShape(6.dp),
        contentPadding = PaddingValues(horizontal = 1.dp, vertical = 0.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (accent) WinDroidTeal else MaterialTheme.colorScheme.surfaceVariant,
            contentColor = Color.White,
        ),
    ) {
        Text(text = label, fontSize = 11.sp, maxLines = 1)
    }
}

@Composable
private fun ShortcutQuickChip(
    label: String,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
        modifier = Modifier.height(30.dp),
        shape = RoundedCornerShape(8.dp),
    ) {
        Text(label, fontSize = 11.sp)
    }
}
