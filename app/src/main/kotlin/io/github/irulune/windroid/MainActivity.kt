package io.github.irulune.windroid

import android.content.Intent
import android.os.Bundle
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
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
import io.github.irulune.windroid.ui.theme.AswTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

enum class RootTab(val label: String) {
    LIBRARY("Library"),
    WORKSPACE("Desktop"),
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
            val darkTheme by container.darkTheme.collectAsState()
            AswTheme(darkTheme = darkTheme) {
                AswRoot(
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
private fun AswRoot(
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
    val minimizedWindows by container.windowManager.minimizedWindows.collectAsState()

    var currentTab by remember { mutableStateOf(RootTab.LIBRARY) }
    var detailProfileId by remember { mutableStateOf<String?>(null) }
    var workspaceProfile by remember { mutableStateOf<AppProfile?>(null) }
    var launchNonce by remember { mutableIntStateOf(0) }
    var shortcutErrorMessage by remember { mutableStateOf<String?>(null) }

    val context = androidx.compose.ui.platform.LocalContext.current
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

    LaunchedEffect(currentTab, inputSettings, ballVisible, minimizedWindows.size) {
        val showSystemBall = currentTab != RootTab.WORKSPACE &&
            inputSettings.useSystemOverlay &&
            (ballVisible || minimizedWindows.isNotEmpty())
        overlayController.sync(showSystemBall, inputSettings, minimizedWindows.size)
    }

    LaunchedEffect(pendingShortcutId) {
        val targetId = pendingShortcutId ?: return@LaunchedEffect
        when (val resolution = ShortcutValidator.resolve(targetId, container.library, container.importer, container.runtimeLayout)) {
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

    fun openWorkspaceLaunch(profile: AppProfile) {
        detailProfileId = null
        workspaceProfile = profile
        launchNonce++
        currentTab = RootTab.WORKSPACE
    }

    fun showMessage(msg: String) {
        scope.launch { snackbarHostState.showSnackbar(msg) }
    }

    val configuration = LocalConfiguration.current
    val useRail = configuration.screenWidthDp >= 600
    val useTwoPaneLibrary = configuration.screenWidthDp >= 840

    fun tabIcon(tab: RootTab): ImageVector = when (tab) {
        RootTab.LIBRARY -> Icons.Default.Home
        RootTab.WORKSPACE -> Icons.Default.PlayArrow
        RootTab.MONITOR -> Icons.Default.Info
        RootTab.SETTINGS -> Icons.Default.Settings
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (!useRail && detailProfile == null) {
                NavigationBar {
                    RootTab.entries.forEach { tab ->
                        NavigationBarItem(
                            selected = currentTab == tab,
                            onClick = { currentTab = tab },
                            icon = { Icon(tabIcon(tab), contentDescription = null) },
                            label = { Text(tab.label) },
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (useRail && (useTwoPaneLibrary || detailProfile == null)) {
                NavigationRail(
                    header = {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "ASW",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Black,
                        )
                    },
                ) {
                    RootTab.entries.forEach { tab ->
                        NavigationRailItem(
                            selected = currentTab == tab,
                            onClick = {
                                if (tab != RootTab.LIBRARY && !useTwoPaneLibrary) {
                                    detailProfileId = null
                                }
                                currentTab = tab
                            },
                            icon = { Icon(tabIcon(tab), contentDescription = null) },
                            label = { Text(tab.label) },
                        )
                    }
                }
                VerticalDivider()
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            ) {
                if (detailProfile != null && !(useTwoPaneLibrary && currentTab == RootTab.LIBRARY)) {
                    AppDetailsScreen(
                        profile = detailProfile,
                        container = container,
                        onBack = { detailProfileId = null },
                        onLaunch = ::openWorkspaceLaunch,
                        onShowMessage = ::showMessage,
                    )
                } else {
                    when (currentTab) {
                        RootTab.LIBRARY -> {
                            if (useTwoPaneLibrary) {
                                Row(modifier = Modifier.fillMaxSize()) {
                                    Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                                        LibraryScreen(
                                            container = container,
                                            onOpenDetails = { detailProfileId = it.id },
                                            onLaunchApp = ::openWorkspaceLaunch,
                                            onOpenDesktop = { currentTab = RootTab.WORKSPACE },
                                            onShowMessage = ::showMessage,
                                        )
                                    }
                                    VerticalDivider()
                                    Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                                        if (detailProfile != null) {
                                            AppDetailsScreen(
                                                profile = detailProfile,
                                                container = container,
                                                onBack = { detailProfileId = null },
                                                onLaunch = ::openWorkspaceLaunch,
                                                onShowMessage = ::showMessage,
                                            )
                                        } else {
                                            Box(
                                                modifier = Modifier.fillMaxSize().padding(24.dp),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Text(
                                                    "Select a Windows app on the left to inspect compatibility, Wine prefix, install logs, or launch options.",
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                    }
                                }
                            } else {
                                LibraryScreen(
                                    container = container,
                                    onOpenDetails = { detailProfileId = it.id },
                                    onLaunchApp = ::openWorkspaceLaunch,
                                    onOpenDesktop = { currentTab = RootTab.WORKSPACE },
                                    onShowMessage = ::showMessage,
                                )
                            }
                        }

                        RootTab.WORKSPACE -> SessionWorkspaceScreen(
                            container = container,
                            selectedProfile = workspaceProfile,
                            launchTriggerNonce = launchNonce,
                            onExitWorkspace = { currentTab = RootTab.LIBRARY },
                            onOpenRuntimeSetup = { currentTab = RootTab.SETTINGS },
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
