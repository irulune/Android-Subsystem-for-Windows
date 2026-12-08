package io.github.irulune.windroid.ui.input

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.net.toUri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.irulune.windroid.core.input.InputDispatcher
import io.github.irulune.windroid.core.input.InputSettings
import io.github.irulune.windroid.ui.theme.WinDroidMint
import io.github.irulune.windroid.ui.theme.WinDroidSlate
import io.github.irulune.windroid.ui.theme.WinDroidTeal
import kotlin.math.roundToInt

enum class FloatingInputTab(val label: String) {
    MENU("Controls"),
    KEYBOARD("Keyboard"),
    TRACKPAD("Trackpad"),
    SPECIAL("Special"),
    SETTINGS("Settings"),
}

/**
 * Translucent, draggable, resizable floating input ball and compact control panel.
 * Appears automatically when no physical keyboard+mouse are connected (configurable).
 */
@Composable
fun FloatingInputOverlay(
    dispatcher: InputDispatcher,
    onPersistSettings: (InputSettings) -> Unit,
    modifier: Modifier = Modifier,
) {
    val settings by dispatcher.settings.collectAsState()
    val visible by dispatcher.isFloatingBallVisible.collectAsState()
    val manuallyHidden by dispatcher.isManuallyHidden.collectAsState()
    val modifiers by dispatcher.modifierState.collectAsState()
    var panelOpen by remember { mutableStateOf(false) }
    var activeTab by remember { mutableStateOf(FloatingInputTab.MENU) }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val maxW = with(density) { maxWidth.toPx() }
        val maxH = with(density) { maxHeight.toPx() }
        val ballPx = with(density) { settings.ballSizeDp.dp.toPx() }
        val usableW = (maxW - ballPx).coerceAtLeast(1f)
        val usableH = (maxH - ballPx).coerceAtLeast(1f)

        var dragX by remember(settings.ballXFraction, maxW) {
            mutableFloatStateOf((settings.ballXFraction * usableW).coerceIn(0f, usableW))
        }
        var dragY by remember(settings.ballYFraction, maxH) {
            mutableFloatStateOf((settings.ballYFraction * usableH).coerceIn(0f, usableH))
        }

        if (panelOpen) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 10.dp, vertical = 12.dp),
                contentAlignment = Alignment.BottomCenter,
            ) {
                FloatingControlPanel(
                    dispatcher = dispatcher,
                    settings = settings,
                    activeTab = activeTab,
                    onTabSelected = { activeTab = it },
                    onHideBall = {
                        panelOpen = false
                        dispatcher.setBallManuallyHidden(true)
                    },
                    onClosePanel = { panelOpen = false },
                    onUpdateSettings = { update ->
                        dispatcher.updateSettings(update)
                        onPersistSettings(dispatcher.settings.value)
                    },
                )
            }
        } else if (visible) {
            Surface(
                onClick = {
                    activeTab = FloatingInputTab.MENU
                    panelOpen = true
                },
                modifier = Modifier
                    .offset { IntOffset(dragX.roundToInt(), dragY.roundToInt()) }
                    .size(settings.ballSizeDp.dp)
                    .alpha(settings.ballOpacity)
                    .pointerInput(usableW, usableH) {
                        detectDragGestures(
                            onDragEnd = {
                                val fx = (dragX / usableW).coerceIn(0f, 1f)
                                val fy = (dragY / usableH).coerceIn(0f, 1f)
                                dispatcher.updateSettings { it.copy(ballXFraction = fx, ballYFraction = fy) }
                                onPersistSettings(dispatcher.settings.value)
                            },
                        ) { change, dragAmount ->
                            change.consume()
                            dragX = (dragX + dragAmount.x).coerceIn(0f, usableW)
                            dragY = (dragY + dragAmount.y).coerceIn(0f, usableH)
                        }
                    },
                shape = CircleShape,
                color = WinDroidTeal,
                contentColor = WinDroidMint,
                border = BorderStroke(
                    width = if (modifiers.anyActive) 2.dp else 1.5.dp,
                    color = if (modifiers.anyActive) WinDroidMint else Color.White.copy(alpha = 0.45f),
                ),
                shadowElevation = 6.dp,
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                    Text(
                        text = if (modifiers.anyActive) "MOD" else "IN",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        } else if (manuallyHidden && settings.floatingBallEnabled) {
            // Subtle edge pill so the user can always reopen the floating ball without hunting in menus.
            Surface(
                onClick = { dispatcher.setBallManuallyHidden(false) },
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp),
                shape = RoundedCornerShape(16.dp),
                color = WinDroidSlate.copy(alpha = 0.72f),
                border = BorderStroke(1.dp, WinDroidMint.copy(alpha = 0.4f)),
            ) {
                Text(
                    text = "Show Input Ball",
                    color = WinDroidMint,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun FloatingControlPanel(
    dispatcher: InputDispatcher,
    settings: InputSettings,
    activeTab: FloatingInputTab,
    onTabSelected: (FloatingInputTab) -> Unit,
    onHideBall: () -> Unit,
    onClosePanel: () -> Unit,
    onUpdateSettings: ((InputSettings) -> InputSettings) -> Unit,
) {
    val context = LocalContext.current
    Surface(
        modifier = Modifier
            .widthIn(max = 560.dp)
            .fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = WinDroidSlate.copy(alpha = 0.94f),
        border = BorderStroke(1.dp, WinDroidMint.copy(alpha = 0.35f)),
        shadowElevation = 10.dp,
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "WinDroid Input • ${activeTab.label}",
                    style = MaterialTheme.typography.titleSmall,
                    color = WinDroidMint,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (activeTab != FloatingInputTab.MENU) {
                        OutlinedButton(
                            onClick = { onTabSelected(FloatingInputTab.MENU) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.height(28.dp),
                        ) {
                            Text("Menu", fontSize = 11.sp)
                        }
                    }
                    IconButton(onClick = onClosePanel, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Close panel", tint = Color.White)
                    }
                }
            }

            if (activeTab != FloatingInputTab.MENU) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf(
                        FloatingInputTab.KEYBOARD,
                        FloatingInputTab.TRACKPAD,
                        FloatingInputTab.SPECIAL,
                        FloatingInputTab.SETTINGS,
                    ).forEach { tab ->
                        FilterChip(
                            selected = activeTab == tab,
                            onClick = { onTabSelected(tab) },
                            label = { Text(tab.label, fontSize = 11.sp) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            HorizontalDivider(color = Color.White.copy(alpha = 0.1f))

            when (activeTab) {
                FloatingInputTab.MENU -> {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = { onTabSelected(FloatingInputTab.KEYBOARD) },
                                modifier = Modifier.weight(1f),
                            ) { Text("1. Virtual Keyboard") }
                            Button(
                                onClick = { onTabSelected(FloatingInputTab.TRACKPAD) },
                                modifier = Modifier.weight(1f),
                            ) { Text("2. Mouse / Trackpad") }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = { onTabSelected(FloatingInputTab.SPECIAL) },
                                modifier = Modifier.weight(1f),
                            ) { Text("3. Special Keys") }
                            OutlinedButton(
                                onClick = { onTabSelected(FloatingInputTab.SETTINGS) },
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.size(6.dp))
                                Text("4. Input Settings")
                            }
                        }
                        OutlinedButton(
                            onClick = onHideBall,
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("5. Hide Floating Ball") }
                    }
                }

                FloatingInputTab.KEYBOARD -> VirtualKeyboardPanel(dispatcher = dispatcher)

                FloatingInputTab.TRACKPAD -> VirtualTrackpadPanel(
                    dispatcher = dispatcher,
                    onSensitivityChanged = { sens ->
                        onUpdateSettings { it.copy(trackpadSensitivity = sens) }
                    },
                )

                FloatingInputTab.SPECIAL -> SpecialKeysPanel(dispatcher = dispatcher)

                FloatingInputTab.SETTINGS -> InputQuickSettingsPanel(
                    context = context,
                    settings = settings,
                    onUpdateSettings = onUpdateSettings,
                    onHideBall = onHideBall,
                )
            }
        }
    }
}

@Composable
fun InputQuickSettingsPanel(
    context: Context,
    settings: InputSettings,
    onUpdateSettings: ((InputSettings) -> InputSettings) -> Unit,
    onHideBall: (() -> Unit)? = null,
) {
    val canOverlay = Settings.canDrawOverlays(context)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            "Ball Opacity (${(settings.ballOpacity * 100).toInt()}%)",
            style = MaterialTheme.typography.labelMedium,
        )
        Slider(
            value = settings.ballOpacity,
            onValueChange = { value -> onUpdateSettings { it.copy(ballOpacity = value) } },
            valueRange = 0.25f..1.0f,
        )

        Text(
            "Ball Size (${settings.ballSizeDp.toInt()} dp)",
            style = MaterialTheme.typography.labelMedium,
        )
        Slider(
            value = settings.ballSizeDp,
            onValueChange = { value -> onUpdateSettings { it.copy(ballSizeDp = value) } },
            valueRange = 36f..80f,
        )

        Text(
            "Trackpad Sensitivity (%.1fx)".format(java.util.Locale.US, settings.trackpadSensitivity),
            style = MaterialTheme.typography.labelMedium,
        )
        Slider(
            value = settings.trackpadSensitivity,
            onValueChange = { value -> onUpdateSettings { it.copy(trackpadSensitivity = value) } },
            valueRange = 0.3f..4.0f,
        )

        SettingSwitchRow(
            title = "Auto-hide with physical keyboard + mouse",
            checked = settings.autoHideWhenHardwareConnected,
            onCheckedChange = { v -> onUpdateSettings { it.copy(autoHideWhenHardwareConnected = v) } },
        )
        SettingSwitchRow(
            title = "Trackpad tap-to-click",
            checked = settings.tapToClick,
            onCheckedChange = { v -> onUpdateSettings { it.copy(tapToClick = v) } },
        )
        SettingSwitchRow(
            title = "Allow modifier locking (2nd tap locks)",
            checked = settings.allowModifierLock,
            onCheckedChange = { v -> onUpdateSettings { it.copy(allowModifierLock = v) } },
        )
        SettingSwitchRow(
            title = "Physical mouse pointer capture (API 26+)",
            checked = settings.pointerCaptureEnabled,
            onCheckedChange = { v -> onUpdateSettings { it.copy(pointerCaptureEnabled = v) } },
        )
        SettingSwitchRow(
            title = "System overlay window (when permitted)",
            checked = settings.useSystemOverlay && canOverlay,
            onCheckedChange = { want ->
                if (want && !canOverlay) {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        "package:${context.packageName}".toUri(),
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(intent) }
                } else {
                    onUpdateSettings { it.copy(useSystemOverlay = want) }
                }
            },
        )
        if (!canOverlay) {
            Text(
                text = "In-app floating ball works without overlay permission. Grant 'Display over other apps' only if you enable system overlay mode.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (onHideBall != null) {
            OutlinedButton(onClick = onHideBall, modifier = Modifier.fillMaxWidth()) {
                Text("Hide Floating Ball")
            }
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp),
        )
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
