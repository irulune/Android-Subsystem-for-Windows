package io.github.irulune.windroid.ui.input

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.irulune.windroid.core.input.DesktopKey
import io.github.irulune.windroid.core.input.InputDispatcher
import io.github.irulune.windroid.core.input.InputSource
import io.github.irulune.windroid.core.input.ModifierKind
import io.github.irulune.windroid.core.input.ModifierState
import io.github.irulune.windroid.ui.theme.WinDroidAmber
import io.github.irulune.windroid.ui.theme.WinDroidMint
import io.github.irulune.windroid.ui.theme.WinDroidTeal

@Composable
fun SpecialKeysPanel(
    dispatcher: InputDispatcher,
    modifier: Modifier = Modifier,
) {
    val modifiers by dispatcher.modifierState.collectAsState()

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Modifiers (tap: 1x, 2nd tap: lock)",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (modifiers.anyActive) {
                OutlinedButton(
                    onClick = { dispatcher.releaseAllModifiers(InputSource.SPECIAL_KEYS) },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    modifier = Modifier.height(28.dp),
                ) {
                    Text("Release All", fontSize = 11.sp)
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ModifierToggleKey("Ctrl", ModifierKind.CTRL, modifiers, Modifier.weight(1f)) {
                dispatcher.cycleVirtualModifier(ModifierKind.CTRL, InputSource.SPECIAL_KEYS)
            }
            ModifierToggleKey("Alt", ModifierKind.ALT, modifiers, Modifier.weight(1f)) {
                dispatcher.cycleVirtualModifier(ModifierKind.ALT, InputSource.SPECIAL_KEYS)
            }
            ModifierToggleKey("Shift", ModifierKind.SHIFT, modifiers, Modifier.weight(1f)) {
                dispatcher.cycleVirtualModifier(ModifierKind.SHIFT, InputSource.SPECIAL_KEYS)
            }
            ModifierToggleKey("Win", ModifierKind.WIN, modifiers, Modifier.weight(1f)) {
                dispatcher.cycleVirtualModifier(ModifierKind.WIN, InputSource.SPECIAL_KEYS)
            }
        }

        val navRow1 = listOf(
            DesktopKey.ESCAPE,
            DesktopKey.TAB,
            DesktopKey.INSERT,
            DesktopKey.DELETE,
            DesktopKey.HOME,
            DesktopKey.END,
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            navRow1.forEach { key ->
                CompactActionKey(key.label, Modifier.weight(1f)) {
                    dispatcher.sendKeyTap(key, InputSource.SPECIAL_KEYS)
                }
            }
        }

        val navRow2 = listOf(
            DesktopKey.PAGE_UP,
            DesktopKey.PAGE_DOWN,
            DesktopKey.ARROW_LEFT,
            DesktopKey.ARROW_UP,
            DesktopKey.ARROW_DOWN,
            DesktopKey.ARROW_RIGHT,
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            navRow2.forEach { key ->
                CompactActionKey(key.label, Modifier.weight(1f)) {
                    dispatcher.sendKeyTap(key, InputSource.SPECIAL_KEYS)
                }
            }
        }

        val fRow1 = listOf(
            DesktopKey.F1, DesktopKey.F2, DesktopKey.F3, DesktopKey.F4, DesktopKey.F5, DesktopKey.F6,
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            fRow1.forEach { key ->
                CompactActionKey(key.label, Modifier.weight(1f)) {
                    dispatcher.sendKeyTap(key, InputSource.SPECIAL_KEYS)
                }
            }
        }

        val fRow2 = listOf(
            DesktopKey.F7, DesktopKey.F8, DesktopKey.F9, DesktopKey.F10, DesktopKey.F11, DesktopKey.F12,
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            fRow2.forEach { key ->
                CompactActionKey(key.label, Modifier.weight(1f)) {
                    dispatcher.sendKeyTap(key, InputSource.SPECIAL_KEYS)
                }
            }
        }

        Spacer(modifier = Modifier.height(2.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            CompactActionKey("Alt+Tab", Modifier.weight(1f)) {
                dispatcher.sendShortcut(listOf(ModifierKind.ALT), DesktopKey.TAB, InputSource.SPECIAL_KEYS)
            }
            CompactActionKey("Alt+F4", Modifier.weight(1f)) {
                dispatcher.sendShortcut(listOf(ModifierKind.ALT), DesktopKey.F4, InputSource.SPECIAL_KEYS)
            }
            CompactActionKey("Ctrl+Alt+Del", Modifier.weight(1.3f)) {
                dispatcher.sendShortcut(
                    listOf(ModifierKind.CTRL, ModifierKind.ALT),
                    DesktopKey.DELETE,
                    InputSource.SPECIAL_KEYS,
                )
            }
        }
    }
}

@Composable
internal fun ModifierToggleKey(
    label: String,
    kind: ModifierKind,
    modifiers: ModifierState,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val isLocked = kind in modifiers.locked
    val isOneShot = kind in modifiers.oneShot
    val isHeld = kind in modifiers.held

    val container = when {
        isLocked -> WinDroidMint
        isOneShot || isHeld -> WinDroidTeal
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val content = when {
        isLocked -> Color(0xFF05241D)
        isOneShot || isHeld -> Color.White
        else -> MaterialTheme.colorScheme.onSurface
    }
    val border = when {
        isLocked -> BorderStroke(1.5.dp, Color.White)
        isOneShot -> BorderStroke(1.5.dp, WinDroidAmber)
        else -> BorderStroke(1.dp, Color.White.copy(alpha = 0.16f))
    }
    val suffix = when {
        isLocked -> " [LOCK]"
        isOneShot -> " *"
        isHeld -> " (HW)"
        else -> ""
    }

    Surface(
        onClick = onClick,
        modifier = modifier.height(34.dp),
        shape = RoundedCornerShape(8.dp),
        color = container,
        contentColor = content,
        border = border,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label + suffix,
                fontSize = 11.sp,
                fontWeight = if (isLocked || isOneShot) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}

@Composable
internal fun CompactActionKey(
    label: String,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = modifier.height(34.dp),
        shape = RoundedCornerShape(7.dp),
        contentPadding = PaddingValues(horizontal = 2.dp, vertical = 0.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (highlighted) WinDroidTeal else MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
    ) {
        Text(text = label, fontSize = 11.sp, maxLines = 1)
    }
}
