package io.github.irulune.windroid.ui.window

import android.graphics.BitmapFactory
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.irulune.windroid.core.error.WinDroidError
import io.github.irulune.windroid.core.input.DesktopInputEvent
import io.github.irulune.windroid.core.model.WindowSizingMode
import io.github.irulune.windroid.core.runtime.ActiveSessionInfo
import io.github.irulune.windroid.core.window.AppProcessState
import io.github.irulune.windroid.core.window.ManagedAppWindow
import io.github.irulune.windroid.core.window.ResizeEdge
import io.github.irulune.windroid.ui.theme.AswChromeDark
import io.github.irulune.windroid.ui.theme.AswChromeLight
import io.github.irulune.windroid.ui.theme.AswWindowBgDark
import io.github.irulune.windroid.ui.theme.AswWindowBgLight
import io.github.irulune.windroid.ui.theme.TrafficCloseRed
import io.github.irulune.windroid.ui.theme.TrafficMaxGreen
import io.github.irulune.windroid.ui.theme.TrafficMinYellow
import io.github.irulune.windroid.ui.theme.WinDroidAmber
import java.io.File
import kotlin.math.roundToInt

/**
 * macOS-inspired floating desktop window chrome rendered cleanly for Android touch and mouse input.
 * Supports rounded corners, dark/light themes, red/yellow/green window controls, titlebar drag,
 * fixed-size aspect preservation, and edge/corner resizing.
 */
@Composable
fun DesktopWindowCard(
    window: ManagedAppWindow,
    sessionInfo: ActiveSessionInfo?,
    errorForWindow: WinDroidError?,
    iconFile: File?,
    recentInput: List<DesktopInputEvent>,
    normalizedCursor: Pair<Float, Float>,
    fpsGoal: Int?,
    measuredFps: Float?,
    backendLabel: String,
    darkTheme: Boolean,
    onFocus: () -> Unit,
    onMove: (dx: Float, dy: Float) -> Unit,
    onResize: (ResizeEdge, dx: Float, dy: Float) -> Unit,
    onClose: () -> Unit,
    onMinimize: () -> Unit,
    onToggleMaximize: () -> Unit,
    onRetryLaunch: () -> Unit,
    onOpenRuntimeSetup: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val wDp = with(density) { window.bounds.width.toDp() }
    val hDp = with(density) { window.bounds.height.toDp() }
    val elevation by animateDpAsState(if (window.isFocused) 14.dp else 4.dp, label = "winElev")

    val chromeBg = if (darkTheme) AswChromeDark else AswChromeLight
    val bodyBg = if (darkTheme) AswWindowBgDark else AswWindowBgLight
    val titleColor = if (darkTheme) Color(0xFFF1F5F8) else Color(0xFF141920)
    val subTextColor = if (darkTheme) Color(0xFFA2AFB9) else Color(0xFF4F5C66)
    val borderColor = when {
        window.isFocused && darkTheme -> Color.White.copy(alpha = 0.28f)
        window.isFocused -> Color.Black.copy(alpha = 0.22f)
        darkTheme -> Color.White.copy(alpha = 0.12f)
        else -> Color.Black.copy(alpha = 0.10f)
    }

    val iconBitmap = remember(iconFile?.absolutePath) {
        iconFile?.takeIf { it.isFile }?.let { file ->
            runCatching { BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap() }.getOrNull()
        }
    }

    Surface(
        modifier = modifier
            .offset { IntOffset(window.bounds.x.roundToInt(), window.bounds.y.roundToInt()) }
            .width(wDp)
            .height(hDp)
            .pointerInput(window.windowId) {
                detectTapGestures(onPress = { onFocus() })
            },
        shape = RoundedCornerShape(14.dp),
        color = bodyBg,
        shadowElevation = elevation,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(chromeBg)
                        .pointerInput(window.windowId, window.isMaximized) {
                            detectTapGestures(
                                onDoubleTap = { onToggleMaximize() },
                                onTap = { onFocus() },
                            )
                        }
                        .pointerInput(window.windowId, window.isMaximized) {
                            if (!window.isMaximized) {
                                detectDragGestures(
                                    onDragStart = { onFocus() },
                                ) { change, dragAmount ->
                                    change.consume()
                                    onMove(dragAmount.x, dragAmount.y)
                                }
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        TrafficControlDot(
                            color = TrafficCloseRed,
                            label = "Close window",
                            onClick = onClose,
                        )
                        TrafficControlDot(
                            color = TrafficMinYellow,
                            label = "Minimize to ball",
                            onClick = onMinimize,
                        )
                        TrafficControlDot(
                            color = TrafficMaxGreen,
                            label = if (window.isMaximized) "Restore size" else "Maximize",
                            onClick = onToggleMaximize,
                        )
                    }

                    Spacer(modifier = Modifier.width(2.dp))

                    if (iconBitmap != null) {
                        Image(
                            bitmap = iconBitmap,
                            contentDescription = null,
                            modifier = Modifier
                                .size(18.dp)
                                .clip(RoundedCornerShape(4.dp)),
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(18.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(if (darkTheme) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.10f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = window.title.take(1).uppercase(),
                                color = titleColor,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }

                    Text(
                        text = window.title,
                        color = titleColor,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )

                    Text(
                        text = buildString {
                            append(if (window.sizingMode == WindowSizingMode.FIXED_SIZE) "Fixed" else "Resizable")
                            append(" • ")
                            append(window.processState.label)
                        },
                        color = subTextColor,
                        fontSize = 10.sp,
                        maxLines = 1,
                    )
                }

                HorizontalDivider(color = borderColor)

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val metricsText = buildString {
                            append("${window.bounds.width.roundToInt()}×${window.bounds.height.roundToInt()} px")
                            append(" • $backendLabel")
                            append(" • Goal: ${fpsGoal ?: "Uncapped"} FPS")
                            append(" • Measured: ")
                            append(measuredFps?.let { "${"%.1f".format(java.util.Locale.US, it)} FPS" } ?: "Not measured")
                        }
                        Text(metricsText, color = subTextColor, fontSize = 10.sp)

                        if (errorForWindow != null || window.processState == AppProcessState.ERROR) {
                            val title = errorForWindow?.code ?: "PROCESS_ERROR"
                            val message = errorForWindow?.message ?: window.lastError ?: "Runtime error"
                            val detail = errorForWindow?.detail
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = Color(0xFF281D14),
                                border = BorderStroke(1.dp, WinDroidAmber.copy(alpha = 0.55f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        "ASW Runtime Notice ($title)",
                                        color = WinDroidAmber,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp,
                                    )
                                    Text(message, color = Color.White, fontSize = 11.sp)
                                    if (!detail.isNullOrBlank()) {
                                        Text(detail, color = Color.White.copy(alpha = 0.75f), fontSize = 10.sp)
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedButton(onClick = onRetryLaunch) {
                                            Text("Retry", fontSize = 11.sp)
                                        }
                                        Button(onClick = onOpenRuntimeSetup) {
                                            Text("Runtime Setup", fontSize = 11.sp)
                                        }
                                    }
                                }
                            }
                        }

                        if (sessionInfo != null) {
                            Text(
                                text = "Process active • Forwarded input events: ${sessionInfo.forwardedEventsCount}" +
                                    (sessionInfo.exitCode?.let { " • Exited ($it)" } ?: " • PID=${window.pid ?: "host"}"),
                                color = titleColor,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            sessionInfo.outputLines.takeLast(12).forEach { line ->
                                Text(
                                    text = line,
                                    color = subTextColor,
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                        } else {
                            Text(
                                text = "Window ready & focused for input verification. Connect physical USB/Bluetooth keyboard & mouse or use the floating input ball.",
                                color = subTextColor,
                                fontSize = 11.sp,
                            )
                        }

                        if (window.isFocused && recentInput.isNotEmpty()) {
                            HorizontalDivider(color = borderColor)
                            Text("Input stream (${recentInput.size} recent)", color = titleColor, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                            recentInput.take(5).forEach { ev ->
                                Text(
                                    text = describeWindowInput(ev),
                                    color = subTextColor,
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                        }
                    }

                    if (window.isFocused) {
                        val wPx = (window.bounds.width - 14f).coerceAtLeast(0f)
                        val hPx = (window.bounds.height - 54f).coerceAtLeast(0f)
                        Box(
                            modifier = Modifier
                                .offset {
                                    IntOffset(
                                        x = (normalizedCursor.first * wPx).roundToInt(),
                                        y = (normalizedCursor.second * hPx).roundToInt(),
                                    )
                                }
                                .size(11.dp)
                                .background(if (darkTheme) Color.White else Color.Black, CircleShape)
                                .border(1.5.dp, Color.Gray, CircleShape),
                        )
                    }
                }
            }

            if (!window.isMaximized) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(22.dp)
                        .pointerInput(window.windowId) {
                            detectDragGestures(onDragStart = { onFocus() }) { change, drag ->
                                change.consume()
                                onResize(ResizeEdge.BOTTOM_RIGHT, drag.x, drag.y)
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .background(subTextColor.copy(alpha = 0.45f), CircleShape),
                    )
                }

                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .size(18.dp)
                        .pointerInput(window.windowId) {
                            detectDragGestures(onDragStart = { onFocus() }) { change, drag ->
                                change.consume()
                                onResize(ResizeEdge.BOTTOM_LEFT, drag.x, drag.y)
                            }
                        },
                )

                if (window.sizingMode == WindowSizingMode.RESIZABLE) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .width(8.dp)
                            .height((hDp - 44.dp).coerceAtLeast(24.dp))
                            .pointerInput(window.windowId) {
                                detectDragGestures(onDragStart = { onFocus() }) { change, drag ->
                                    change.consume()
                                    onResize(ResizeEdge.RIGHT, drag.x, drag.y)
                                }
                            },
                    )
                }
            }
        }
    }
}

@Composable
private fun TrafficControlDot(
    color: Color,
    label: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(20.dp)
            .clip(CircleShape)
            .clickable(onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(12.dp)
                .background(color, CircleShape)
                .border(0.75.dp, Color.Black.copy(alpha = 0.25f), CircleShape),
        )
    }
}

private fun describeWindowInput(ev: DesktopInputEvent): String = when (ev) {
    is DesktopInputEvent.KeyDown -> "[${ev.source.label}] DOWN ${ev.key.label}"
    is DesktopInputEvent.KeyUp -> "[${ev.source.label}] UP ${ev.key.label}"
    is DesktopInputEvent.TextInput -> "[${ev.source.label}] TEXT \"${ev.text}\""
    is DesktopInputEvent.MouseMove -> "[${ev.source.label}] MOVE (${ev.deltaX.toInt()},${ev.deltaY.toInt()})"
    is DesktopInputEvent.MouseButtonEvent -> "[${ev.source.label}] ${ev.button.label} ${if (ev.pressed) "DN" else "UP"}"
    is DesktopInputEvent.MouseScroll -> "[${ev.source.label}] SCROLL v=${"%.1f".format(java.util.Locale.US, ev.deltaVertical)}"
    is DesktopInputEvent.FocusChanged -> "[Focus] active=${ev.hasFocus}"
}
