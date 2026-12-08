package io.github.irulune.windroid.ui.screens

import android.content.Context
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.irulune.windroid.WinDroidContainer
import io.github.irulune.windroid.core.error.WinDroidError
import io.github.irulune.windroid.core.model.AppCategory
import io.github.irulune.windroid.core.model.AppProfile
import io.github.irulune.windroid.core.model.GraphicsBackend
import io.github.irulune.windroid.core.model.PerformancePreset
import io.github.irulune.windroid.core.performance.PerformanceAdvisor
import io.github.irulune.windroid.core.runtime.LaunchRequest
import io.github.irulune.windroid.core.runtime.LaunchResult
import io.github.irulune.windroid.ui.input.FloatingInputOverlay
import io.github.irulune.windroid.ui.theme.AswChromeDark
import io.github.irulune.windroid.ui.theme.AswChromeLight
import io.github.irulune.windroid.ui.theme.AswObsidian
import io.github.irulune.windroid.ui.window.DesktopWindowCard
import kotlinx.coroutines.launch

/**
 * ASW multi-window workspace hosting independent macOS-inspired floating app windows,
 * physical keyboard/mouse capture, live telemetry HUD, and minimized-app floating ball.
 */
@Composable
fun SessionWorkspaceScreen(
    container: WinDroidContainer,
    selectedProfile: AppProfile?,
    launchTriggerNonce: Int,
    onExitWorkspace: () -> Unit,
    onOpenRuntimeSetup: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val focusRequester = remember { FocusRequester() }
    val darkTheme by container.darkTheme.collectAsState()
    val apps by container.library.apps.collectAsState()
    val windows by container.windowManager.windows.collectAsState()
    val minimizedWindows by container.windowManager.minimizedWindows.collectAsState()
    val sessions by container.runtime.sessions.collectAsState()
    val hardwareSnap by container.hardwareMonitor.snapshot.collectAsState()
    val ramState by container.ramManager.state.collectAsState()
    val perfConfig by container.performanceConfig.collectAsState()
    val inputSettings by container.inputDispatcher.settings.collectAsState()
    val modifiers by container.inputDispatcher.modifierState.collectAsState()
    val cursor by container.inputDispatcher.normalizedCursor.collectAsState()
    val recentInput by container.inputDispatcher.recentLog.collectAsState()
    val devices by container.inputDispatcher.connectedDevices.collectAsState()

    val windowErrors = remember { mutableStateMapOf<String, WinDroidError>() }
    var pointerViewRef by remember { mutableStateOf<View?>(null) }

    fun launchProfileIntoWindow(profile: AppProfile) {
        scope.launch {
            windowErrors.remove(profile.id)
            val createdWindow = container.windowManager.openOrFocusWindow(profile)
            val exeFile = container.installerCoordinator.resolveLaunchExecutable(profile)
            when (val res = container.runtime.launch(LaunchRequest(profile, exeFile))) {
                is LaunchResult.Started -> {
                    container.windowManager.markRuntimeStarted(
                        profileId = profile.id,
                        sessionId = res.session.id,
                        pid = container.runtime.activePid(res.session.id),
                    )
                    container.library.save(profile.copy(lastLaunchedAtMillis = System.currentTimeMillis()))
                    scope.launch {
                        res.session.awaitExit()
                        container.windowManager.syncRuntimeSessions(container.runtime.sessions.value)
                    }
                }
                is LaunchResult.Failed -> {
                    windowErrors[profile.id] = res.error
                    container.windowManager.markWindowError(profile.id, res.error.message)
                    container.errorLog.record(res.error)
                }
            }
            container.windowManager.focusWindow(createdWindow.windowId)
        }
    }

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    DisposableEffect(Unit) {
        container.inputBridge.setSessionFocus(true)
        onDispose {
            container.inputBridge.setSessionFocus(false)
        }
    }

    LaunchedEffect(selectedProfile?.id, launchTriggerNonce) {
        val profile = selectedProfile ?: return@LaunchedEffect
        if (launchTriggerNonce > 0) {
            launchProfileIntoWindow(profile)
        }
    }

    val desktopBg = if (darkTheme) AswObsidian else Color(0xFFE7ECF1)
    val hudBg = if (darkTheme) AswChromeDark.copy(alpha = 0.92f) else AswChromeLight.copy(alpha = 0.95f)
    val hudText = if (darkTheme) Color.White else Color(0xFF141920)
    val visibleWindows = remember(windows) {
        windows.filter { !it.isMinimized }.sortedBy { it.zOrder }
    }
    val focusedProfile = remember(windows, apps, selectedProfile) {
        val focusedPid = windows.firstOrNull { it.isFocused && !it.isMinimized }?.profileId
        apps?.firstOrNull { it.id == focusedPid } ?: selectedProfile
    }

    val plan = remember(focusedProfile, hardwareSnap.profile, perfConfig, ramState.decision.pressure) {
        PerformanceAdvisor.buildPlan(
            category = focusedProfile?.category ?: AppCategory.UTILITIES,
            hardware = hardwareSnap.profile,
            requestedBackend = focusedProfile?.launch?.graphicsBackend ?: GraphicsBackend.AUTO,
            preset = focusedProfile?.launch?.performancePreset ?: PerformancePreset.BALANCED,
            config = perfConfig.let {
                if (focusedProfile != null) {
                    it.copy(
                        targetFpsMode = focusedProfile.launch.targetFpsMode,
                        dynamicResolutionScaling = focusedProfile.launch.dynamicResolution,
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
            .background(desktopBg)
            .focusRequester(focusRequester)
            .focusable()
            .onPreviewKeyEvent { container.inputBridge.handleKeyEvent(it.nativeKeyEvent) },
    ) {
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
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = hudBg,
                border = BorderStroke(1.dp, hudText.copy(alpha = 0.14f)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = focusedProfile?.name ?: "ASW Desktop Workspace",
                            color = hudText,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                        )
                        val ramTxt = ramState.thermometer?.let {
                            "${it.pressure.label} • ${(it.temperatureFraction * 100).toInt()}% RAM"
                        } ?: "Sampling RAM"
                        val thermalTxt = hardwareSnap.profile?.thermal?.label ?: "Thermal ?"
                        Text(
                            text = "${visibleWindows.size} open • ${minimizedWindows.size} minimized • $ramTxt • $thermalTxt",
                            color = hudText.copy(alpha = 0.72f),
                            fontSize = 10.sp,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(
                            onClick = { container.setDarkTheme(!darkTheme) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.height(30.dp),
                        ) {
                            Text(if (darkTheme) "Light" else "Dark", fontSize = 10.sp)
                        }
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
                            label = { Text("Capture", fontSize = 10.sp) },
                        )
                        OutlinedButton(
                            onClick = onExitWorkspace,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.height(30.dp),
                        ) {
                            Text("Library", fontSize = 10.sp)
                        }
                    }
                }
            }

            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                val density = LocalDensity.current
                val vpW = with(density) { maxWidth.toPx() }
                val vpH = with(density) { maxHeight.toPx() }
                LaunchedEffect(vpW, vpH) {
                    container.windowManager.updateViewport(vpW, vpH)
                }

                if (visibleWindows.isEmpty()) {
                    Surface(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(20.dp),
                        shape = RoundedCornerShape(16.dp),
                        color = hudBg,
                        border = BorderStroke(1.dp, hudText.copy(alpha = 0.14f)),
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = "Android Subsystem for Windows (ASW)",
                                color = hudText,
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                            )
                            Text(
                                text = if (minimizedWindows.isNotEmpty()) {
                                    "${minimizedWindows.size} minimized window(s) live in the floating input ball. Tap the yellow badge to restore."
                                } else {
                                    "Launch an installed or portable Windows app from Library to open it in an independent window. Keyboards=${devices.keyboardNames.size}, Mice=${devices.mouseNames.size}, Mods=${modifiers.active.joinToString().ifEmpty { "None" }}."
                                },
                                color = hudText.copy(alpha = 0.78f),
                                fontSize = 12.sp,
                            )
                            if (minimizedWindows.isNotEmpty()) {
                                Button(onClick = {
                                    container.windowManager.restoreWindow(minimizedWindows.first().windowId)
                                }) {
                                    Text("Restore ${minimizedWindows.first().title}", color = if (darkTheme) Color.Black else Color.White)
                                }
                            } else {
                                OutlinedButton(onClick = onExitWorkspace) {
                                    Text("Browse Library")
                                }
                            }
                        }
                    }
                } else {
                    val measuredFps = container.fpsTracker.currentFps()
                    visibleWindows.forEach { win ->
                        val profileForWin = apps?.firstOrNull { it.id == win.profileId }
                        val winPlan = profileForWin?.let { prof ->
                            PerformanceAdvisor.buildPlan(
                                category = prof.category,
                                hardware = hardwareSnap.profile,
                                requestedBackend = prof.launch.graphicsBackend,
                                preset = prof.launch.performancePreset,
                                config = perfConfig.copy(
                                    targetFpsMode = prof.launch.targetFpsMode,
                                    dynamicResolutionScaling = prof.launch.dynamicResolution,
                                ),
                                memoryPressure = ramState.decision.pressure,
                            )
                        } ?: plan

                        DesktopWindowCard(
                            window = win,
                            sessionInfo = win.runtimeSessionId?.let { sessions[it] },
                            errorForWindow = windowErrors[win.profileId],
                            iconFile = container.resolveIconFile(win.iconRelativePath),
                            recentInput = recentInput,
                            normalizedCursor = cursor,
                            fpsGoal = winPlan.targetFps,
                            measuredFps = measuredFps,
                            backendLabel = winPlan.graphicsBackend.label,
                            darkTheme = darkTheme,
                            onFocus = { container.windowManager.focusWindow(win.windowId) },
                            onMove = { dx, dy -> container.windowManager.moveWindow(win.windowId, dx, dy) },
                            onResize = { edge, dx, dy -> container.windowManager.resizeWindow(win.windowId, edge, dx, dy) },
                            onClose = {
                                windowErrors.remove(win.profileId)
                                container.windowManager.closeWindow(win.windowId, terminateRuntime = true)
                            },
                            onMinimize = { container.windowManager.minimizeWindow(win.windowId) },
                            onToggleMaximize = { container.windowManager.toggleMaximize(win.windowId) },
                            onRetryLaunch = {
                                val prof = apps?.firstOrNull { it.id == win.profileId } ?: selectedProfile
                                if (prof != null) launchProfileIntoWindow(prof)
                            },
                            onOpenRuntimeSetup = onOpenRuntimeSetup,
                        )
                    }
                }
            }
        }

        FloatingInputOverlay(
            dispatcher = container.inputDispatcher,
            windows = windows,
            onRestoreOrFocusWindow = { windowId ->
                container.windowManager.restoreWindow(windowId)
            },
            onMinimizeWindow = { windowId ->
                container.windowManager.minimizeWindow(windowId)
            },
            onCloseWindow = { windowId ->
                val target = windows.firstOrNull { it.windowId == windowId }
                if (target != null) windowErrors.remove(target.profileId)
                container.windowManager.closeWindow(windowId, terminateRuntime = true)
            },
            resolveIconFile = { rel -> container.resolveIconFile(rel) },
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
