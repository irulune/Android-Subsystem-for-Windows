package io.github.irulune.windroid.ui.screens

import android.content.Context
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.irulune.windroid.WinDroidContainer
import io.github.irulune.windroid.core.error.WinDroidError
import io.github.irulune.windroid.core.input.DesktopInputEvent
import io.github.irulune.windroid.core.model.AppCategory
import io.github.irulune.windroid.core.model.AppProfile
import io.github.irulune.windroid.core.model.GraphicsBackend
import io.github.irulune.windroid.core.model.PerformancePreset
import io.github.irulune.windroid.core.performance.PerformanceAdvisor
import io.github.irulune.windroid.core.runtime.LaunchRequest
import io.github.irulune.windroid.core.runtime.LaunchResult
import io.github.irulune.windroid.core.runtime.RuntimeSession
import io.github.irulune.windroid.ui.input.FloatingInputOverlay
import io.github.irulune.windroid.ui.theme.WinDroidAmber
import io.github.irulune.windroid.ui.theme.WinDroidMint
import io.github.irulune.windroid.ui.theme.WinDroidSlate
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * Active application workspace hosting physical keyboard/mouse capture, runtime launch &
 * output diagnostics, live hardware/RAM telemetry HUD, and the floating input ball overlay.
 */
@Composable
fun SessionWorkspaceScreen(
    container: WinDroidContainer,
    selectedProfile: AppProfile?,
    launchTriggerNonce: Int,
    onExitWorkspace: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val focusRequester = remember { FocusRequester() }
    val activeSession by container.runtime.activeSession.collectAsState()
    val hardwareSnap by container.hardwareMonitor.snapshot.collectAsState()
    val ramState by container.ramManager.state.collectAsState()
    val perfConfig by container.performanceConfig.collectAsState()
    val inputSettings by container.inputDispatcher.settings.collectAsState()
    val modifiers by container.inputDispatcher.modifierState.collectAsState()
    val cursor by container.inputDispatcher.normalizedCursor.collectAsState()
    val recentInput by container.inputDispatcher.recentLog.collectAsState()
    val devices by container.inputDispatcher.connectedDevices.collectAsState()

    var currentSessionHandle by remember { mutableStateOf<RuntimeSession?>(null) }
    var launchError by remember { mutableStateOf<WinDroidError?>(null) }
    var pointerViewRef by remember { mutableStateOf<View?>(null) }

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    // Manage active input focus while inside the workspace.
    DisposableEffect(Unit) {
        container.inputBridge.setSessionFocus(true)
        onDispose {
            container.inputBridge.setSessionFocus(false)
            currentSessionHandle?.stop()
            currentSessionHandle = null
            container.runtime.clearEndedSession()
        }
    }

    // Trigger launch whenever a profile is launched from Library, Details, or Shortcut.
    LaunchedEffect(selectedProfile?.id, launchTriggerNonce) {
        val profile = selectedProfile ?: return@LaunchedEffect
        launchError = null
        currentSessionHandle?.stop()
        currentSessionHandle = null

        val exeFile = container.importer.fileFor(profile)
        when (val res = container.runtime.launch(LaunchRequest(profile, exeFile))) {
            is LaunchResult.Started -> {
                currentSessionHandle = res.session
                container.library.save(profile.copy(lastLaunchedAtMillis = System.currentTimeMillis()))
                scope.launch {
                    res.session.awaitExit()
                    if (currentSessionHandle?.id == res.session.id) {
                        currentSessionHandle = null
                    }
                }
            }
            is LaunchResult.Failed -> {
                launchError = res.error
                container.errorLog.record(res.error)
            }
        }
    }

    val plan = remember(selectedProfile, hardwareSnap.profile, perfConfig, ramState.decision.pressure) {
        PerformanceAdvisor.buildPlan(
            category = selectedProfile?.category ?: AppCategory.UTILITIES,
            hardware = hardwareSnap.profile,
            requestedBackend = selectedProfile?.launch?.graphicsBackend ?: GraphicsBackend.AUTO,
            preset = selectedProfile?.launch?.performancePreset ?: PerformancePreset.BALANCED,
            config = perfConfig.let {
                if (selectedProfile != null) {
                    it.copy(
                        targetFpsMode = selectedProfile.launch.targetFpsMode,
                        dynamicResolutionScaling = selectedProfile.launch.dynamicResolution,
                    )
                } else {
                    it
                }
            },
            memoryPressure = ramState.decision.pressure,
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF071014))
            .focusRequester(focusRequester)
            .focusable()
            .onPreviewKeyEvent { container.inputBridge.handleKeyEvent(it.nativeKeyEvent) },
    ) {
        // Underlying native input surface capturing physical mouse hover, drag, wheel & pointer capture.
        AndroidView(
            factory = { ctx ->
                WorkspaceInputSurfaceView(ctx, container).also { pointerViewRef = it }
            },
            update = { view ->
                pointerViewRef = view
                if (inputSettings.pointerCaptureEnabled && view.hasWindowFocus() && !view.hasPointerCapture()) {
                    runCatching { view.requestPointerCapture() }
                } else if (!inputSettings.pointerCaptureEnabled && view.hasPointerCapture()) {
                    runCatching { view.releasePointerCapture() }
                }
            },
            modifier = Modifier.fillMaxSize(),
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Compact HUD Bar
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = WinDroidSlate.copy(alpha = 0.88f),
                border = BorderStroke(1.dp, WinDroidMint.copy(alpha = 0.25f)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = selectedProfile?.name ?: "Input & Runtime Sandbox",
                            color = WinDroidMint,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                        )
                        val thermText = ramState.thermometer?.let {
                            "${it.pressure.label} • ${(it.temperatureFraction * 100).toInt()}% RAM"
                        } ?: "Sampling RAM"
                        val thermalTxt = hardwareSnap.profile?.thermal?.label ?: "Thermal ?"
                        Text(
                            text = "${plan.graphicsBackend.label} • ${(plan.resolutionScale * 100).toInt()}% • $thermText • $thermalTxt",
                            color = Color.White.copy(alpha = 0.78f),
                            fontSize = 11.sp,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        FilterChip(
                            selected = inputSettings.pointerCaptureEnabled,
                            onClick = {
                                val next = !inputSettings.pointerCaptureEnabled
                                container.inputDispatcher.updateSettings { it.copy(pointerCaptureEnabled = next) }
                                scope.launch { container.preferencesRepository.saveInputSettings(container.inputDispatcher.settings.value) }
                                pointerViewRef?.let { view ->
                                    if (next && view.hasWindowFocus()) {
                                        runCatching { view.requestPointerCapture() }
                                    } else {
                                        runCatching { view.releasePointerCapture() }
                                    }
                                }
                            },
                            label = { Text("Capture", fontSize = 11.sp) },
                        )
                        OutlinedButton(onClick = onExitWorkspace) {
                            Text("Exit", fontSize = 11.sp)
                        }
                    }
                }
            }

            // Runtime status / honest unavailable card
            launchError?.let { err ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF281B12)),
                    border = BorderStroke(1.dp, WinDroidAmber.copy(alpha = 0.6f)),
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Runtime Notice (${err.code})", color = WinDroidAmber, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Text(err.message, color = Color.White, fontSize = 12.sp)
                        err.detail?.let { Text(it, color = Color.White.copy(alpha = 0.75f), fontSize = 11.sp) }
                        Text(
                            "Input sandbox remains active below: test physical USB/Bluetooth keyboard & mouse or the floating input ball.",
                            color = WinDroidMint,
                            fontSize = 11.sp,
                        )
                    }
                }
            }

            // Interactive viewport + cursor + event monitor
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(12.dp))
                    .background(Color(0xFF0A161B), RoundedCornerShape(12.dp)),
            ) {
                val density = LocalDensity.current
                val maxW = with(density) { maxWidth.toPx() }
                val maxH = with(density) { maxHeight.toPx() }

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val session = activeSession
                    if (session != null) {
                        Text(
                            "Active Process: ${session.profile.name} • Events forwarded: ${session.forwardedEventsCount}" +
                                (session.exitCode?.let { " • Exited ($it)" } ?: " • Running"),
                            color = WinDroidMint,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        session.outputLines.takeLast(12).forEach { line ->
                            Text(line, color = Color.White.copy(alpha = 0.85f), fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                        }
                        if (session.exitCode == null) {
                            Button(onClick = { currentSessionHandle?.stop() }) {
                                Text("Stop Process")
                            }
                        }
                    } else {
                        Text(
                            "Desktop Input & Display Surface",
                            color = Color.White.copy(alpha = 0.9f),
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                        )
                        Text(
                            "Hardware detected — Keyboards: ${devices.keyboardNames.size}, Mice: ${devices.mouseNames.size}. " +
                                "Active modifiers: ${modifiers.active.joinToString().ifEmpty { "None" }}.",
                            color = Color.White.copy(alpha = 0.7f),
                            fontSize = 11.sp,
                        )
                        Text(
                            "FPS Goal: ${plan.targetFps ?: "Uncapped"} FPS • Measured runtime FPS: Not measured (no active surface frames).",
                            color = Color.White.copy(alpha = 0.65f),
                            fontSize = 11.sp,
                        )
                    }

                    Spacer(modifier = Modifier.height(4.dp))
                    Text("Live Input Stream (${recentInput.size} recent)", color = WinDroidMint, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    recentInput.take(10).forEach { ev ->
                        Text(
                            text = formatEventLine(ev),
                            color = Color.White.copy(alpha = 0.75f),
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }

                // Live desktop pointer reticle driven by both physical mouse and virtual trackpad
                Box(
                    modifier = Modifier
                        .offset {
                            IntOffset(
                                x = (cursor.first * (maxW - 16f).coerceAtLeast(0f)).roundToInt(),
                                y = (cursor.second * (maxH - 16f).coerceAtLeast(0f)).roundToInt(),
                            )
                        }
                        .size(14.dp)
                        .background(WinDroidMint.copy(alpha = 0.85f), CircleShape)
                        .border(1.5.dp, Color.Black, CircleShape),
                )
            }
        }

        // Translucent draggable floating input ball & panel layered over the workspace
        FloatingInputOverlay(
            dispatcher = container.inputDispatcher,
            onPersistSettings = { updated ->
                scope.launch { container.preferencesRepository.saveInputSettings(updated) }
            },
        )
    }
}

@android.annotation.SuppressLint("ClickableViewAccessibility", "ViewConstructor")
private class WorkspaceInputSurfaceView(
    context: Context,
    private val container: WinDroidContainer,
) : View(context) {
    init {
        isFocusable = true
        isFocusableInTouchMode = true
        // MainActivity.dispatchGenericMotionEvent handles hover/scroll/buttons;
        // captured pointer mode routes directly through OnCapturedPointerListener.
        setOnCapturedPointerListener { _, event ->
            container.inputBridge.handleCapturedPointerEvent(event)
        }
    }

    override fun performClick(): Boolean = super.performClick()

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (container.inputBridge.handleKeyEvent(event)) return true
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (container.inputBridge.handleKeyEvent(event)) return true
        return super.onKeyUp(keyCode, event)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (container.inputBridge.handleMouseEvent(event, width, height)) return true
        return super.onTouchEvent(event)
    }
}

private fun formatEventLine(ev: DesktopInputEvent): String = when (ev) {
    is DesktopInputEvent.KeyDown -> "[${ev.source.label}] DOWN ${ev.key.label} (ctrl=${ev.modifiers.ctrl} alt=${ev.modifiers.alt} shift=${ev.modifiers.shift})"
    is DesktopInputEvent.KeyUp -> "[${ev.source.label}] UP ${ev.key.label}"
    is DesktopInputEvent.TextInput -> "[${ev.source.label}] TEXT \"${ev.text}\""
    is DesktopInputEvent.MouseMove -> "[${ev.source.label}] MOVE dx=${ev.deltaX.toInt()} dy=${ev.deltaY.toInt()}"
    is DesktopInputEvent.MouseButtonEvent -> "[${ev.source.label}] ${ev.button.label} ${if (ev.pressed) "DOWN" else "UP"}${if (ev.isDoubleClick) " (2x)" else ""}"
    is DesktopInputEvent.MouseScroll -> "[${ev.source.label}] SCROLL v=${"%.1f".format(java.util.Locale.US, ev.deltaVertical)} h=${"%.1f".format(java.util.Locale.US, ev.deltaHorizontal)}"
    is DesktopInputEvent.FocusChanged -> "[Focus] active=${ev.hasFocus}"
}
