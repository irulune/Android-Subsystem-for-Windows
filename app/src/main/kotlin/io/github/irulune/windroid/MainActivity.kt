package io.github.irulune.windroid

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import io.github.irulune.windroid.core.model.AppProfile
import io.github.irulune.windroid.core.shortcut.ShortcutResolution
import io.github.irulune.windroid.core.shortcut.ShortcutValidator
import io.github.irulune.windroid.overlay.SystemOverlayBallController
import io.github.irulune.windroid.shortcut.ShortcutHelper
import io.github.irulune.windroid.ui.screens.AppDetailsScreen
import io.github.irulune.windroid.ui.screens.HardwareMonitorScreen
import io.github.irulune.windroid.ui.screens.LibraryScreen
import io.github.irulune.windroid.ui.screens.SessionWorkspaceScreen
import io.github.irulune.windroid.ui.screens.SettingsAndDiagnosticsScreen
import io.github.irulune.windroid.ui.theme.WinDroidTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

enum class RootTab(val label: String) {
    LIBRARY("Library"),
    WORKSPACE("Workspace"),
    MONITOR("Monitor"),
    SETTINGS("Settings"),
}

class MainActivity : ComponentActivity() {
    private val container: WinDroidContainer
        get() = (application as WinDroidApplication).container

    private val pendingShortcutProfileId = MutableStateFlow<String?>(null)
    private var systemOverlayBall: SystemOverlayBallController? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleShortcutIntent(intent)

        setContent {
            WinDroidTheme {
                WinDroidRoot(
                    container = container,
                    shortcutProfileFlow = pendingShortcutProfileId,
                    onConsumeShortcut = { pendingShortcutProfileId.value = null },
                    onRegisterOverlayController = { controller -> systemOverlayBall = controller },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShortcutIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        container.hardwareMonitor.setForeground(true)
        container.inputBridge.refreshConnectedDevices()
    }

    override fun onStop() {
        super.onStop()
        container.inputBridge.setSessionFocus(false)
        container.hardwareMonitor.setForeground(false)
        systemOverlayBall?.hide()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) {
            container.inputBridge.setSessionFocus(false)
        }
    }

    override fun onDestroy() {
        systemOverlayBall?.hide()
        systemOverlayBall = null
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (container.inputBridge.handleKeyEvent(event)) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        val decor = window?.decorView
        val w = decor?.width ?: 1280
        val h = decor?.height ?: 720
        if (container.inputBridge.handleMouseEvent(ev, w, h)) {
            return true
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    private fun handleShortcutIntent(intent: Intent?) {
        if (intent?.action == ShortcutHelper.ACTION_LAUNCH_SHORTCUT) {
            val id = intent.getStringExtra(ShortcutHelper.EXTRA_PROFILE_ID)
            if (!id.isNullOrBlank()) {
                pendingShortcutProfileId.value = id
            }
        }
    }
}

@Composable
private fun WinDroidRoot(
    container: WinDroidContainer,
    shortcutProfileFlow: MutableStateFlow<String?>,
    onConsumeShortcut: () -> Unit,
    onRegisterOverlayController: (SystemOverlayBallController) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val apps by container.library.apps.collectAsState()
    val pendingShortcutId by shortcutProfileFlow.collectAsState()
    val inputSettings by container.inputDispatcher.settings.collectAsState()
    val ballVisible by container.inputDispatcher.isFloatingBallVisible.collectAsState()

    var currentTab by remember { mutableStateOf(RootTab.LIBRARY) }
    var detailProfileId by remember { mutableStateOf<String?>(null) }
    var workspaceProfile by remember { mutableStateOf<AppProfile?>(null) }
    var launchNonce by remember { mutableIntStateOf(0) }
    var shortcutErrorMessage by remember { mutableStateOf<String?>(null) }

    val context = LocalContext.current
    val overlayController = remember(context) {
        SystemOverlayBallController(
            context = context,
            dispatcher = container.inputDispatcher,
            onTapBall = { currentTab = RootTab.WORKSPACE },
            onPersistSettings = { updated ->
                scope.launch { container.preferencesRepository.saveInputSettings(updated) }
            },
        ).also(onRegisterOverlayController)
    }

    LaunchedEffect(currentTab, inputSettings, ballVisible) {
        val showSystemBall = currentTab != RootTab.WORKSPACE &&
            inputSettings.useSystemOverlay &&
            ballVisible
        overlayController.sync(showSystemBall, inputSettings)
    }

    LaunchedEffect(pendingShortcutId) {
        val targetId = pendingShortcutId ?: return@LaunchedEffect
        when (val resolution = ShortcutValidator.resolve(targetId, container.library, container.importer)) {
            is ShortcutResolution.Valid -> {
                detailProfileId = null
                workspaceProfile = resolution.profile
                launchNonce++
                currentTab = RootTab.WORKSPACE
            }
            is ShortcutResolution.Invalid -> {
                container.errorLog.record(resolution.error)
                shortcutErrorMessage = resolution.error.message
            }
        }
        onConsumeShortcut()
    }

    val detailProfile = detailProfileId?.let { id -> apps?.firstOrNull { it.id == id } }

    fun showMessage(msg: String) {
        scope.launch { snackbarHostState.showSnackbar(msg) }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (detailProfile == null) {
                NavigationBar {
                    NavigationBarItem(
                        selected = currentTab == RootTab.LIBRARY,
                        onClick = { currentTab = RootTab.LIBRARY },
                        icon = { Icon(Icons.Default.Home, contentDescription = null) },
                        label = { Text(RootTab.LIBRARY.label) },
                    )
                    NavigationBarItem(
                        selected = currentTab == RootTab.WORKSPACE,
                        onClick = { currentTab = RootTab.WORKSPACE },
                        icon = { Icon(Icons.Default.PlayArrow, contentDescription = null) },
                        label = { Text(RootTab.WORKSPACE.label) },
                    )
                    NavigationBarItem(
                        selected = currentTab == RootTab.MONITOR,
                        onClick = { currentTab = RootTab.MONITOR },
                        icon = { Icon(Icons.Default.Info, contentDescription = null) },
                        label = { Text(RootTab.MONITOR.label) },
                    )
                    NavigationBarItem(
                        selected = currentTab == RootTab.SETTINGS,
                        onClick = { currentTab = RootTab.SETTINGS },
                        icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                        label = { Text(RootTab.SETTINGS.label) },
                    )
                }
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (detailProfile != null) {
                AppDetailsScreen(
                    profile = detailProfile,
                    container = container,
                    onBack = { detailProfileId = null },
                    onLaunch = { profile ->
                        detailProfileId = null
                        workspaceProfile = profile
                        launchNonce++
                        currentTab = RootTab.WORKSPACE
                    },
                    onShowMessage = ::showMessage,
                )
            } else {
                when (currentTab) {
                    RootTab.LIBRARY -> LibraryScreen(
                        container = container,
                        onOpenDetails = { detailProfileId = it.id },
                        onLaunchApp = { profile ->
                            workspaceProfile = profile
                            launchNonce++
                            currentTab = RootTab.WORKSPACE
                        },
                        onShowMessage = ::showMessage,
                    )

                    RootTab.WORKSPACE -> SessionWorkspaceScreen(
                        container = container,
                        selectedProfile = workspaceProfile,
                        launchTriggerNonce = launchNonce,
                        onExitWorkspace = { currentTab = RootTab.LIBRARY },
                    )

                    RootTab.MONITOR -> HardwareMonitorScreen(container = container)

                    RootTab.SETTINGS -> SettingsAndDiagnosticsScreen(
                        container = container,
                        onShowMessage = ::showMessage,
                    )
                }
            }
        }
    }

    shortcutErrorMessage?.let { message ->
        AlertDialog(
            onDismissRequest = { shortcutErrorMessage = null },
            title = { Text("Shortcut Unavailable") },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = { shortcutErrorMessage = null }) { Text("OK") }
            },
        )
    }
}
