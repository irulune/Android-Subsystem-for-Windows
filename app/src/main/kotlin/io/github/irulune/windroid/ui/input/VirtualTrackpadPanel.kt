package io.github.irulune.windroid.ui.input

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.irulune.windroid.core.input.InputDispatcher
import io.github.irulune.windroid.core.input.InputSource
import io.github.irulune.windroid.core.input.MouseButton
import io.github.irulune.windroid.ui.theme.WinDroidMint
import io.github.irulune.windroid.ui.theme.WinDroidTeal

@Composable
fun VirtualTrackpadPanel(
    dispatcher: InputDispatcher,
    onSensitivityChanged: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val settings by dispatcher.settings.collectAsState()
    val pressedButtons by dispatcher.pressedMouseButtons.collectAsState()
    val cursor by dispatcher.normalizedCursor.collectAsState()
    var dragLockActive by remember { mutableStateOf(MouseButton.LEFT in pressedButtons) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(148.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // Relative touch trackpad surface
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF0A1418))
                    .border(
                        width = 1.dp,
                        color = if (dragLockActive) WinDroidMint else Color.White.copy(alpha = 0.22f),
                        shape = RoundedCornerShape(12.dp),
                    )
                    .pointerInput(settings.tapToClick) {
                        detectTapGestures(
                            onTap = {
                                if (settings.tapToClick) {
                                    dispatcher.sendMouseClick(
                                        MouseButton.LEFT,
                                        InputSource.VIRTUAL_TRACKPAD,
                                    )
                                }
                            },
                            onDoubleTap = {
                                if (settings.tapToClick) {
                                    dispatcher.sendMouseClick(
                                        MouseButton.LEFT,
                                        InputSource.VIRTUAL_TRACKPAD,
                                        doubleClick = true,
                                    )
                                }
                            },
                        )
                    }
                    .pointerInput(Unit) {
                        detectDragGestures { change, dragAmount ->
                            change.consume()
                            dispatcher.sendMouseMove(
                                deltaX = dragAmount.x,
                                deltaY = dragAmount.y,
                                source = InputSource.VIRTUAL_TRACKPAD,
                                isRelative = true,
                            )
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = if (dragLockActive) "DRAGGING (Left Button Held)" else "Touch Trackpad",
                        color = if (dragLockActive) WinDroidMint else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = "Cursor: ${(cursor.first * 100).toInt()}%, ${(cursor.second * 100).toInt()}% • " +
                            if (settings.tapToClick) "Tap=Click" else "Tap-click off",
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                        fontSize = 10.sp,
                    )
                }
            }

            // Dedicated vertical scroll wheel strip
            Box(
                modifier = Modifier
                    .width(40.dp)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF102027))
                    .border(1.dp, Color.White.copy(alpha = 0.2f), RoundedCornerShape(12.dp))
                    .pointerInput(Unit) {
                        detectDragGestures { change, dragAmount ->
                            change.consume()
                            dispatcher.sendMouseScroll(
                                deltaHorizontal = 0f,
                                deltaVertical = -dragAmount.y / 28f,
                                source = InputSource.VIRTUAL_TRACKPAD,
                            )
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "SCR",
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.Bold,
                )
            }
        }

        // Tactile mouse buttons with visual pressed states
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            MouseButtonChip(
                label = "Left",
                active = MouseButton.LEFT in pressedButtons && !dragLockActive,
                modifier = Modifier.weight(1f),
            ) {
                if (dragLockActive) {
                    dragLockActive = false
                    dispatcher.sendMouseButton(MouseButton.LEFT, pressed = false, source = InputSource.VIRTUAL_TRACKPAD)
                }
                dispatcher.sendMouseClick(MouseButton.LEFT, InputSource.VIRTUAL_TRACKPAD)
            }

            MouseButtonChip(
                label = if (dragLockActive) "Drop" else "Drag",
                active = dragLockActive,
                modifier = Modifier.weight(0.9f),
            ) {
                dragLockActive = !dragLockActive
                dispatcher.sendMouseButton(
                    MouseButton.LEFT,
                    pressed = dragLockActive,
                    source = InputSource.VIRTUAL_TRACKPAD,
                )
            }

            MouseButtonChip(
                label = "2x",
                active = false,
                modifier = Modifier.weight(0.65f),
            ) {
                dispatcher.sendMouseClick(MouseButton.LEFT, InputSource.VIRTUAL_TRACKPAD, doubleClick = true)
            }

            MouseButtonChip(
                label = "Mid",
                active = MouseButton.MIDDLE in pressedButtons,
                modifier = Modifier.weight(0.65f),
            ) {
                dispatcher.sendMouseClick(MouseButton.MIDDLE, InputSource.VIRTUAL_TRACKPAD)
            }

            MouseButtonChip(
                label = "Right",
                active = MouseButton.RIGHT in pressedButtons,
                modifier = Modifier.weight(1f),
            ) {
                dispatcher.sendMouseClick(MouseButton.RIGHT, InputSource.VIRTUAL_TRACKPAD)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Sensitivity %.1fx".format(java.util.Locale.US, settings.trackpadSensitivity),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Slider(
                value = settings.trackpadSensitivity,
                onValueChange = onSensitivityChanged,
                valueRange = 0.3f..4.0f,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun MouseButtonChip(
    label: String,
    active: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier.height(36.dp),
        shape = RoundedCornerShape(8.dp),
        color = if (active) WinDroidMint else WinDroidTeal.copy(alpha = 0.55f),
        contentColor = if (active) Color(0xFF05241D) else Color.White,
        border = BorderStroke(1.dp, if (active) Color.White else Color.White.copy(alpha = 0.18f)),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
            Text(
                text = label,
                fontSize = 12.sp,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}
