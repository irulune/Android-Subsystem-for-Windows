package io.github.irulune.windroid.ui.screens

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.irulune.windroid.WinDroidContainer
import io.github.irulune.windroid.core.compat.CompatibilityAssessor
import io.github.irulune.windroid.core.compat.KnownApps
import io.github.irulune.windroid.core.compat.Severity
import io.github.irulune.windroid.core.importing.ConfirmImportResult
import io.github.irulune.windroid.core.importing.DuplicateKind
import io.github.irulune.windroid.core.importing.StageAssessmentResult
import io.github.irulune.windroid.core.importing.StagedAssessment
import io.github.irulune.windroid.core.installer.InstallPhase
import io.github.irulune.windroid.core.installer.InstallRequest
import io.github.irulune.windroid.core.installer.InstallSessionState
import io.github.irulune.windroid.core.library.matching
import io.github.irulune.windroid.core.model.AppCategory
import io.github.irulune.windroid.core.model.AppProfile
import io.github.irulune.windroid.core.model.DiscoveredExecutable
import io.github.irulune.windroid.core.model.GraphicsBackend
import io.github.irulune.windroid.core.model.ImportKind
import io.github.irulune.windroid.core.model.InstallationState
import io.github.irulune.windroid.core.model.LaunchSettings
import io.github.irulune.windroid.core.model.PerformancePreset
import io.github.irulune.windroid.core.model.PrefixConfig
import io.github.irulune.windroid.core.model.PrefixSharingMode
import io.github.irulune.windroid.core.model.TargetFpsMode
import io.github.irulune.windroid.core.model.WindowSizingMode
import io.github.irulune.windroid.core.performance.PerformanceAdvisor
import io.github.irulune.windroid.core.runtime.ComponentState
import io.github.irulune.windroid.core.runtime.ComponentStatus
import io.github.irulune.windroid.shortcut.PinShortcutResult
import io.github.irulune.windroid.shortcut.ShortcutHelper
import java.io.File
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    container: WinDroidContainer,
    onOpenDetails: (AppProfile) -> Unit,
    onLaunchApp: (AppProfile) -> Unit,
    onOpenDesktop: () -> Unit,
    onShowMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val apps by container.library.apps.collectAsState()
    val hardwareSnap by container.hardwareMonitor.snapshot.collectAsState()
    val windows by container.windowManager.windows.collectAsState()
    val installStates by container.installerCoordinator.installStates.collectAsState()

    var componentStatuses by remember { mutableStateOf<List<ComponentStatus>>(emptyList()) }
    LaunchedEffect(Unit) {
        componentStatuses = container.runtime.componentStatus()
    }

    var query by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf<AppCategory?>(null) }
    var importing by remember { mutableStateOf(false) }
    var stagedAssessment by remember { mutableStateOf<StagedAssessment?>(null) }

    var pendingInstallProfile by remember { mutableStateOf<AppProfile?>(null) }
    var activeInstallDialogId by remember { mutableStateOf<String?>(null) }
    var exePickerProfile by remember { mutableStateOf<AppProfile?>(null) }
    var logViewerProfile by remember { mutableStateOf<AppProfile?>(null) }
    var uninstallConfirmProfile by remember { mutableStateOf<AppProfile?>(null) }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            importing = true
            val (name, size) = queryDisplayMeta(context, uri)
            val result = container.importCoordinator.stageAndAssess(
                displayName = name,
                sizeBytes = size,
                hardware = hardwareSnap.profile,
                open = { context.contentResolver.openInputStream(uri) },
            )
            importing = false
            when (result) {
                is StageAssessmentResult.Ready -> stagedAssessment = result.assessment
                is StageAssessmentResult.Failed -> {
                    container.errorLog.record(result.error)
                    onShowMessage(result.error.message)
                }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Android Subsystem for Windows (ASW)") },
                actions = {
                    TextButton(
                        onClick = { if (!importing) filePicker.launch(arrayOf("*/*")) },
                    ) {
                        Text("Install Windows App")
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { if (!importing) filePicker.launch(arrayOf("*/*")) },
            ) {
                Icon(Icons.Default.Add, contentDescription = "Install Windows App (.exe / .msi)")
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (importing) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("Search Windows apps & installers") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(
                    selected = selectedCategory == null,
                    onClick = { selectedCategory = null },
                    label = { Text("All") },
                )
                AppCategory.entries.forEach { category ->
                    FilterChip(
                        selected = selectedCategory == category,
                        onClick = { selectedCategory = if (selectedCategory == category) null else category },
                        label = { Text(category.label) },
                    )
                }
            }

            val list = apps?.matching(query, selectedCategory)
            when {
                list == null -> {
                    Text("Loading ASW library...", style = MaterialTheme.typography.bodyMedium)
                }
                list.isEmpty() -> {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text("No Windows apps in ASW library yet", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Tap 'Install Windows App' to pick a .exe installer, .msi package, or portable .exe. " +
                                    "ASW inspects PE/MSI metadata, prepares an isolated Wine prefix, discovers the main binary, and launches it inside an independent floating window.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Button(onClick = { filePicker.launch(arrayOf("*/*")) }) {
                                Text("Install Windows App (.exe / .msi)")
                            }
                        }
                    }
                }
                else -> {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(bottom = 84.dp),
                    ) {
                        items(list, key = { it.id }) { profile ->
                            val liveWindow = windows.firstOrNull { it.profileId == profile.id && it.isAlive }
                            val installState = installStates[profile.id]
                            val missingRuntime = container.runtime.requiredComponentsFor(profile).any { req ->
                                componentStatuses.firstOrNull { it.component == req }?.state !is ComponentState.Ready
                            }
                            val effectiveBadge = when {
                                liveWindow?.isMinimized == true -> "Minimized"
                                liveWindow != null -> "Running"
                                installState?.phase == InstallPhase.RUNNING -> "Installing"
                                missingRuntime && profile.isReadyToLaunch() -> "Runtime unavailable"
                                profile.installState == InstallationState.FAILED -> "Installation failed"
                                profile.kind == ImportKind.PROGRAM -> "Portable"
                                profile.installState == InstallationState.INSTALLED -> "Installed"
                                else -> "Not installed"
                            }

                            AppProfileCard(
                                profile = profile,
                                badgeLabel = effectiveBadge,
                                compatibilityLabel = KnownApps.statusFor(profile.executable.fileName).label,
                                isMinimized = liveWindow?.isMinimized == true,
                                isRunning = liveWindow != null && !liveWindow.isMinimized,
                                isInstalling = installState?.phase == InstallPhase.RUNNING || profile.installState == InstallationState.INSTALLING,
                                iconFile = container.resolveIconFile(profile.extractedIconRelativePath),
                                onOpenDetails = { onOpenDetails(profile) },
                                onInstall = {
                                    if (installState?.phase == InstallPhase.RUNNING) {
                                        activeInstallDialogId = profile.id
                                    } else {
                                        pendingInstallProfile = profile
                                    }
                                },
                                onLaunchOrResume = {
                                    if (liveWindow != null) {
                                        container.windowManager.restoreWindow(liveWindow.windowId)
                                        onOpenDesktop()
                                    } else {
                                        onLaunchApp(profile)
                                    }
                                },
                                onSelectExecutable = { exePickerProfile = profile },
                                onOpenLogs = { logViewerProfile = profile },
                                onUninstall = { uninstallConfirmProfile = profile },
                                onPinShortcut = {
                                    when (val res = ShortcutHelper.requestPinShortcut(context, profile)) {
                                        PinShortcutResult.Requested ->
                                            onShowMessage("Shortcut requested for ${profile.name}.")
                                        PinShortcutResult.UnsupportedByLauncher ->
                                            onShowMessage("Current launcher does not support pinned shortcuts.")
                                        is PinShortcutResult.Failed ->
                                            onShowMessage("Shortcut failed: ${res.reason}")
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    stagedAssessment?.let { assessment ->
        ConfirmImportDialog(
            assessment = assessment,
            existingApps = apps.orEmpty(),
            onDismiss = {
                val staged = assessment.staged
                stagedAssessment = null
                scope.launch { container.importCoordinator.discard(staged) }
            },
            onConfirm = { name, category, kind, allowDuplicate, prefixConfig, sizingMode ->
                val staged = assessment.staged
                stagedAssessment = null
                scope.launch {
                    val saved = container.importCoordinator.confirmImport(
                        staged = staged,
                        name = name,
                        category = category,
                        kind = kind,
                        allowDuplicate = allowDuplicate,
                        prefix = prefixConfig,
                    )
                    when (saved) {
                        is ConfirmImportResult.Saved -> {
                            val withSizing = saved.profile.copy(
                                windowPreference = saved.profile.windowPreference.copy(sizingMode = sizingMode),
                            )
                            container.library.save(withSizing)
                            if (kind == ImportKind.INSTALLER) {
                                pendingInstallProfile = withSizing
                            } else {
                                onShowMessage("Imported portable app ${withSizing.name}")
                            }
                        }
                        is ConfirmImportResult.Failed -> {
                            container.errorLog.record(saved.error)
                            onShowMessage(saved.error.message)
                        }
                    }
                }
            },
        )
    }

    pendingInstallProfile?.let { profile ->
        InstallConfirmationDialog(
            profile = profile,
            existingApps = apps.orEmpty(),
            onDismiss = { pendingInstallProfile = null },
            onConfirmInstall = { request ->
                pendingInstallProfile = null
                activeInstallDialogId = profile.id
                scope.launch {
                    container.installerCoordinator.startInstall(request)
                }
            },
        )
    }

    activeInstallDialogId?.let { id ->
        val sessionState = installStates[id]
        val matchingProfile = apps?.firstOrNull { it.id == id }
        if (sessionState != null) {
            InstallerProgressDialog(
                state = sessionState,
                onCancel = { container.installerCoordinator.cancelInstall(id) },
                onSelectCandidate = { cand ->
                    scope.launch {
                        container.installerCoordinator.selectLaunchExecutable(id, cand)
                        onShowMessage("Selected ${cand.fileName}")
                    }
                },
                onLaunchInstalled = {
                    activeInstallDialogId = null
                    matchingProfile?.let(onLaunchApp)
                },
                onDismiss = { activeInstallDialogId = null },
            )
        }
    }

    exePickerProfile?.let { profile ->
        ExecutablePickerDialog(
            profile = profile,
            onRescan = {
                scope.launch {
                    val res = container.installerCoordinator.rescanPrefixExecutables(profile.id)
                    exePickerProfile = apps?.firstOrNull { it.id == profile.id } ?: profile
                    onShowMessage("Found ${res?.candidates?.size ?: 0} executable(s) in prefix")
                }
            },
            onSelect = { cand ->
                scope.launch {
                    container.installerCoordinator.selectLaunchExecutable(profile.id, cand)
                    exePickerProfile = null
                    onShowMessage("Updated launch executable to ${cand.fileName}")
                }
            },
            onDismiss = { exePickerProfile = null },
        )
    }

    logViewerProfile?.let { profile ->
        val liveLogs = installStates[profile.id]?.logs
        val savedLogs = remember(profile.id, profile.installLogRelativePath) {
            container.installerCoordinator.readSavedInstallLog(profile)
        }
        InstallLogDialog(
            appName = profile.name,
            lines = (liveLogs?.takeIf { it.isNotEmpty() } ?: savedLogs),
            onDismiss = { logViewerProfile = null },
        )
    }

    uninstallConfirmProfile?.let { profile ->
        val sharedCount = apps.orEmpty().count {
            it.id != profile.id && it.effectivePrefixId() == profile.effectivePrefixId()
        }
        AlertDialog(
            onDismissRequest = { uninstallConfirmProfile = null },
            title = { Text("Uninstall ${profile.name}?") },
            text = {
                Text(
                    if (sharedCount > 0) {
                        "Removes ${profile.name}'s library profile, imported file, and logs. " +
                            "Its Wine prefix is shared with $sharedCount other app(s) and will stay untouched."
                    } else {
                        "Removes ${profile.name}'s library profile, imported file, install logs, and its isolated Wine prefix (${profile.effectivePrefixId()}). No other apps are affected."
                    },
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        uninstallConfirmProfile = null
                        scope.launch {
                            container.windowManager.windows.value
                                .filter { it.profileId == profile.id }
                                .forEach { container.windowManager.closeWindow(it.windowId, terminateRuntime = true) }
                            val res = container.prefixManager.uninstallApp(profile, container.library, container.importer)
                            onShowMessage(
                                if (res.prefixDeleted) {
                                    "Uninstalled ${profile.name} and removed isolated prefix"
                                } else {
                                    "Uninstalled ${profile.name} (preserved shared prefix)"
                                },
                            )
                        }
                    },
                ) { Text("Uninstall") }
            },
            dismissButton = {
                TextButton(onClick = { uninstallConfirmProfile = null }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun AppProfileCard(
    profile: AppProfile,
    badgeLabel: String,
    compatibilityLabel: String,
    isMinimized: Boolean,
    isRunning: Boolean,
    isInstalling: Boolean,
    iconFile: File?,
    onOpenDetails: () -> Unit,
    onInstall: () -> Unit,
    onLaunchOrResume: () -> Unit,
    onSelectExecutable: () -> Unit,
    onOpenLogs: () -> Unit,
    onUninstall: () -> Unit,
    onPinShortcut: () -> Unit,
) {
    val iconBitmap = remember(iconFile?.absolutePath) {
        iconFile?.takeIf { it.isFile }?.let { f ->
            runCatching { BitmapFactory.decodeFile(f.absolutePath)?.asImageBitmap() }.getOrNull()
        }
    }

    Card(
        onClick = onOpenDetails,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (iconBitmap != null) {
                    Image(
                        bitmap = iconBitmap,
                        contentDescription = null,
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(8.dp)),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.White.copy(alpha = 0.12f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = profile.name.take(2).uppercase(),
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                        )
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(profile.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    val exeText = profile.launchExecutableRelativePath?.substringAfterLast('/')
                        ?: profile.executable.fileName
                    Text(
                        "$exeText • ${profile.executable.info.arch.label} • ${profile.kind.label} • $compatibilityLabel",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                AssistChip(onClick = onOpenDetails, label = { Text(badgeLabel) })
            }

            if (isInstalling) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (profile.kind == ImportKind.INSTALLER && !profile.isReadyToLaunch()) {
                    Button(onClick = onInstall) {
                        Text(
                            when {
                                isInstalling -> "View Progress"
                                profile.installState == InstallationState.FAILED -> "Retry Install"
                                else -> "Install"
                            },
                        )
                    }
                } else {
                    Button(onClick = onLaunchOrResume) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.size(4.dp))
                        Text(
                            when {
                                isMinimized -> "Restore"
                                isRunning -> "Resume"
                                else -> "Launch"
                            },
                        )
                    }
                }

                OutlinedButton(onClick = onOpenDetails) {
                    Text("Details")
                }

                if (profile.kind == ImportKind.INSTALLER) {
                    OutlinedButton(onClick = onSelectExecutable) {
                        Text("Select EXE")
                    }
                    if (!profile.installLogRelativePath.isNullOrBlank() || isInstalling || profile.installState == InstallationState.FAILED) {
                        OutlinedButton(onClick = onOpenLogs) {
                            Text("Logs")
                        }
                    }
                }

                if (profile.isReadyToLaunch()) {
                    IconButton(onClick = onPinShortcut) {
                        Icon(Icons.Default.Share, contentDescription = "Pin Home Shortcut")
                    }
                }

                IconButton(onClick = onUninstall) {
                    Icon(Icons.Default.Delete, contentDescription = "Uninstall")
                }
            }
        }
    }
}

@Composable
private fun ConfirmImportDialog(
    assessment: StagedAssessment,
    existingApps: List<AppProfile>,
    onDismiss: () -> Unit,
    onConfirm: (
        name: String,
        category: AppCategory,
        kind: ImportKind,
        allowDuplicate: Boolean,
        prefix: PrefixConfig,
        sizingMode: WindowSizingMode,
    ) -> Unit,
) {
    val staged = assessment.staged
    var name by remember { mutableStateOf(staged.suggestedName) }
    var category by remember { mutableStateOf(staged.suggestedCategory) }
    var kind by remember { mutableStateOf(staged.suggestedKind) }
    var allowDuplicate by remember { mutableStateOf(assessment.duplicate?.kind != DuplicateKind.EXACT_SHA256) }
    var customSubdir by remember { mutableStateOf("") }
    var sharingMode by remember { mutableStateOf(PrefixSharingMode.ISOLATED) }
    var selectedSharedPrefixId by remember { mutableStateOf(existingApps.firstOrNull()?.effectivePrefixId() ?: staged.id) }
    var sizingMode by remember {
        mutableStateOf(
            if (staged.suggestedCategory == AppCategory.UTILITIES) WindowSizingMode.FIXED_SIZE else WindowSizingMode.RESIZABLE,
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Import ${staged.fileName}") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "${staged.info.format.label} • ${staged.info.arch.label} • ${staged.info.subsystem.label}",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    "Forecast: ${assessment.compatibility.level.label} (${assessment.compatibility.status.label})",
                    style = MaterialTheme.typography.labelMedium,
                )
                assessment.duplicate?.let { dup ->
                    Text(
                        "Duplicate detected: ${dup.kind.label} matches \"${dup.existingProfile.name}\".",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Application Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("Type", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ImportKind.entries.forEach { k ->
                        FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(k.label) })
                    }
                }
                Text("Category", style = MaterialTheme.typography.labelMedium)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AppCategory.entries.forEach { c ->
                        FilterChip(selected = category == c, onClick = { category = c }, label = { Text(c.label) })
                    }
                }
                Text("Window Behavior", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    WindowSizingMode.entries.forEach { mode ->
                        FilterChip(
                            selected = sizingMode == mode,
                            onClick = { sizingMode = mode },
                            label = { Text(mode.label) },
                        )
                    }
                }
                if (kind == ImportKind.INSTALLER) {
                    OutlinedTextField(
                        value = customSubdir,
                        onValueChange = { customSubdir = it },
                        label = { Text("Custom drive_c folder (optional)") },
                        placeholder = { Text("Program Files/MyApp") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text("Wine Prefix Isolation", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = sharingMode == PrefixSharingMode.ISOLATED,
                            onClick = { sharingMode = PrefixSharingMode.ISOLATED },
                            label = { Text("Isolated (Recommended)") },
                        )
                        if (existingApps.isNotEmpty()) {
                            FilterChip(
                                selected = sharingMode == PrefixSharingMode.SHARED_EXPLICIT,
                                onClick = { sharingMode = PrefixSharingMode.SHARED_EXPLICIT },
                                label = { Text("Share Prefix") },
                            )
                        }
                    }
                    if (sharingMode == PrefixSharingMode.SHARED_EXPLICIT && existingApps.isNotEmpty()) {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            existingApps.forEach { existing ->
                                FilterChip(
                                    selected = selectedSharedPrefixId == existing.effectivePrefixId(),
                                    onClick = { selectedSharedPrefixId = existing.effectivePrefixId() },
                                    label = { Text(existing.name) },
                                )
                            }
                        }
                    }
                }
                if (assessment.duplicate?.kind == DuplicateKind.EXACT_SHA256) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Import duplicate anyway", style = MaterialTheme.typography.bodySmall)
                        Switch(checked = allowDuplicate, onCheckedChange = { allowDuplicate = it })
                    }
                }
                HorizontalDivider()
                assessment.compatibility.findings.take(4).forEach { finding ->
                    Text("• [${finding.severity}] ${finding.message}", style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val prefixCfg = PrefixConfig(
                        prefixId = if (sharingMode == PrefixSharingMode.SHARED_EXPLICIT) selectedSharedPrefixId else staged.id,
                        sharingMode = sharingMode,
                        customInstallSubdir = customSubdir.trim(),
                    )
                    onConfirm(name, category, kind, allowDuplicate, prefixCfg, sizingMode)
                },
            ) {
                Text(if (kind == ImportKind.INSTALLER) "Review & Install" else "Add Portable App")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun InstallConfirmationDialog(
    profile: AppProfile,
    existingApps: List<AppProfile>,
    onDismiss: () -> Unit,
    onConfirmInstall: (InstallRequest) -> Unit,
) {
    var appName by remember { mutableStateOf(profile.name) }
    var installArgs by remember { mutableStateOf(profile.launch.arguments) }
    var subdir by remember { mutableStateOf(profile.prefix?.customInstallSubdir.orEmpty()) }
    var sharingMode by remember { mutableStateOf(profile.prefix?.sharingMode ?: PrefixSharingMode.ISOLATED) }
    var sharedPrefixId by remember { mutableStateOf(profile.effectivePrefixId()) }
    val otherApps = remember(existingApps, profile.id) { existingApps.filter { it.id != profile.id } }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Confirm Wine Installation") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "ASW will execute ${profile.executable.fileName} (${profile.executable.info.format.label}) inside an isolated Wine prefix.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = appName,
                    onValueChange = { appName = it },
                    label = { Text("Installed App Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = subdir,
                    onValueChange = { subdir = it },
                    label = { Text("Target Install Subfolder inside drive_c (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = installArgs,
                    onValueChange = { installArgs = it },
                    label = { Text("Installer Arguments (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (otherApps.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = sharingMode == PrefixSharingMode.ISOLATED,
                            onClick = { sharingMode = PrefixSharingMode.ISOLATED },
                            label = { Text("Isolated Prefix") },
                        )
                        FilterChip(
                            selected = sharingMode == PrefixSharingMode.SHARED_EXPLICIT,
                            onClick = {
                                sharingMode = PrefixSharingMode.SHARED_EXPLICIT
                                if (sharedPrefixId == profile.id) {
                                    sharedPrefixId = otherApps.first().effectivePrefixId()
                                }
                            },
                            label = { Text("Share Prefix") },
                        )
                    }
                    if (sharingMode == PrefixSharingMode.SHARED_EXPLICIT) {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            otherApps.forEach { candidate ->
                                FilterChip(
                                    selected = sharedPrefixId == candidate.effectivePrefixId(),
                                    onClick = { sharedPrefixId = candidate.effectivePrefixId() },
                                    label = { Text(candidate.name) },
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onConfirmInstall(
                        InstallRequest(
                            profileId = profile.id,
                            confirmedByUser = true,
                            appName = appName,
                            customInstallSubdir = subdir,
                            installerArguments = installArgs,
                            prefixSharingMode = sharingMode,
                            sharedPrefixId = if (sharingMode == PrefixSharingMode.SHARED_EXPLICIT) sharedPrefixId else null,
                        ),
                    )
                },
            ) { Text("Start Installation") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Not Now") }
        },
    )
}

@Composable
private fun InstallerProgressDialog(
    state: InstallSessionState,
    onCancel: () -> Unit,
    onSelectCandidate: (DiscoveredExecutable) -> Unit,
    onLaunchInstalled: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (state.phase != InstallPhase.RUNNING) onDismiss() },
        title = {
            Text(
                "${state.appName} • ${
                    when (state.phase) {
                        InstallPhase.RUNNING -> "Installing"
                        InstallPhase.SUCCEEDED -> "Installed"
                        InstallPhase.CANCELLED -> "Cancelled"
                        InstallPhase.FAILED -> "Failed"
                        InstallPhase.IDLE -> "Ready"
                    }
                }",
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(state.progressMessage, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                if (state.phase == InstallPhase.RUNNING) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                state.error?.detail?.let { detail ->
                    Text(detail, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                if (state.discoveredExecutables.isNotEmpty()) {
                    HorizontalDivider()
                    Text(
                        if (state.isAmbiguous) "Multiple executables found — confirm main binary:" else "Discovered executable:",
                        style = MaterialTheme.typography.labelMedium,
                    )
                    state.discoveredExecutables.take(6).forEach { cand ->
                        val isSelected = state.selectedExecutable?.relativePathInPrefix == cand.relativePathInPrefix
                        OutlinedButton(
                            onClick = { onSelectCandidate(cand) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                "${if (isSelected) "* " else ""}${cand.fileName} (${cand.arch.label})",
                                fontSize = 11.sp,
                            )
                        }
                    }
                }
                HorizontalDivider()
                Text("Installer Output Log", style = MaterialTheme.typography.labelMedium)
                state.logs.takeLast(30).forEach { line ->
                    Text(line, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                }
            }
        },
        confirmButton = {
            if (state.phase == InstallPhase.RUNNING) {
                Button(onClick = onCancel) { Text("Cancel Install") }
            } else if (state.phase == InstallPhase.SUCCEEDED) {
                Button(onClick = onLaunchInstalled) { Text("Launch App") }
            } else {
                Button(onClick = onDismiss) { Text("Close") }
            }
        },
        dismissButton = {
            if (state.phase == InstallPhase.SUCCEEDED) {
                TextButton(onClick = onDismiss) { Text("Done") }
            }
        },
    )
}

@Composable
private fun ExecutablePickerDialog(
    profile: AppProfile,
    onRescan: () -> Unit,
    onSelect: (DiscoveredExecutable) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Select Launch Executable") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OutlinedButton(onClick = onRescan, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.size(6.dp))
                    Text("Scan Wine Prefix drive_c")
                }
                if (profile.discoveredExecutables.isEmpty()) {
                    Text(
                        "No executables scanned in prefix yet. Install the app or run Scan Wine Prefix drive_c.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else {
                    profile.discoveredExecutables.forEach { cand ->
                        val active = profile.launchExecutableRelativePath == cand.relativePathInPrefix
                        OutlinedButton(
                            onClick = { onSelect(cand) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                "${if (active) "[Active] " else ""}${cand.relativePathInPrefix} • ${cand.arch.label}",
                                fontSize = 11.sp,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}

@Composable
private fun InstallLogDialog(
    appName: String,
    lines: List<String>,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Install Log • $appName") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 340.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                if (lines.isEmpty()) {
                    Text("No installation log entries recorded yet.", style = MaterialTheme.typography.bodySmall)
                } else {
                    lines.forEach { line ->
                        Text(line, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) { Text("Close") }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppDetailsScreen(
    profile: AppProfile,
    container: WinDroidContainer,
    onBack: () -> Unit,
    onLaunch: (AppProfile) -> Unit,
    onShowMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val hardwareSnap by container.hardwareMonitor.snapshot.collectAsState()
    val perfConfig by container.performanceConfig.collectAsState()
    val ramState by container.ramManager.state.collectAsState()

    var args by remember(profile.id) { mutableStateOf(profile.launch.arguments) }
    var workingDir by remember(profile.id) { mutableStateOf(profile.launch.workingDirectory) }
    var envText by remember(profile.id) {
        mutableStateOf(profile.launch.environment.entries.joinToString("\n") { "${it.key}=${it.value}" })
    }
    var backend by remember(profile.id) { mutableStateOf(profile.launch.graphicsBackend) }
    var preset by remember(profile.id) { mutableStateOf(profile.launch.performancePreset) }
    var targetFps by remember(profile.id) { mutableStateOf(profile.launch.targetFpsMode) }
    var dynamicRes by remember(profile.id) { mutableStateOf(profile.launch.dynamicResolution) }
    var sizingMode by remember(profile.id) { mutableStateOf(profile.windowPreference.sizingMode) }
    var prefWText by remember(profile.id) { mutableStateOf(profile.windowPreference.preferredWidthPx.toString()) }
    var prefHText by remember(profile.id) { mutableStateOf(profile.windowPreference.preferredHeightPx.toString()) }
    var showExePicker by remember { mutableStateOf(false) }
    var showLogs by remember { mutableStateOf(false) }

    val report = remember(profile.id, hardwareSnap.profile) {
        CompatibilityAssessor.assess(profile.executable.fileName, profile.executable.info, hardwareSnap.profile)
    }
    val plan = remember(profile.category, hardwareSnap.profile, backend, preset, targetFps, dynamicRes, perfConfig, ramState.decision.pressure) {
        PerformanceAdvisor.buildPlan(
            category = profile.category,
            hardware = hardwareSnap.profile,
            requestedBackend = backend,
            preset = preset,
            config = perfConfig.copy(targetFpsMode = targetFps, dynamicResolutionScaling = dynamicRes),
            memoryPressure = ramState.decision.pressure,
        )
    }

    fun buildUpdatedProfile(): AppProfile {
        val envMap = envText.lines()
            .mapNotNull { line ->
                val idx = line.indexOf('=')
                if (idx <= 0) null else line.substring(0, idx).trim() to line.substring(idx + 1).trim()
            }
            .toMap()
        val w = prefWText.toIntOrNull()?.coerceIn(280, 2400) ?: profile.windowPreference.preferredWidthPx
        val h = prefHText.toIntOrNull()?.coerceIn(200, 1600) ?: profile.windowPreference.preferredHeightPx
        return profile.copy(
            launch = LaunchSettings(
                arguments = args,
                workingDirectory = workingDir.trim(),
                environment = envMap,
                graphicsBackend = backend,
                performancePreset = preset,
                targetFpsMode = targetFps,
                dynamicResolution = dynamicRes,
            ),
            windowPreference = profile.windowPreference.copy(
                sizingMode = sizingMode,
                preferredWidthPx = w,
                preferredHeightPx = h,
            ),
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(profile.name) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            scope.launch {
                                container.prefixManager.uninstallApp(profile, container.library, container.importer)
                                onShowMessage("Uninstalled ${profile.name}")
                                onBack()
                            }
                        },
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = "Uninstall app")
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        val updated = buildUpdatedProfile()
                        scope.launch {
                            container.library.save(updated)
                            onLaunch(updated)
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                    Spacer(modifier = Modifier.size(6.dp))
                    Text("Launch Window")
                }
                OutlinedButton(
                    onClick = {
                        when (val res = ShortcutHelper.requestPinShortcut(context, profile)) {
                            PinShortcutResult.Requested ->
                                onShowMessage("Add to Home Screen requested for ${profile.name}.")
                            PinShortcutResult.UnsupportedByLauncher ->
                                onShowMessage("Launcher does not support pinned shortcuts.")
                            is PinShortcutResult.Failed ->
                                onShowMessage("Shortcut failed: ${res.reason}")
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Default.Share, contentDescription = null)
                    Spacer(modifier = Modifier.size(6.dp))
                    Text("Add to Home")
                }
            }

            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Prefix, Executable & Compatibility", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text("State: ${profile.installState.label} • Prefix ID: ${profile.effectivePrefixId()}")
                    Text("Selected binary: ${profile.launchExecutableRelativePath ?: profile.executable.fileName}")
                    Text("SHA-256: ${profile.executable.sha256.take(16)}...")
                    Text("Forecast: ${report.level.label} • Status: ${report.status.label}")
                    Text("Resolved backend: ${plan.graphicsBackend.label} • Goal: ${plan.targetFps ?: "Uncapped"} FPS (${(plan.resolutionScale * 100).toInt()}%)")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                        OutlinedButton(onClick = { showExePicker = true }) { Text("Select EXE") }
                        OutlinedButton(onClick = { showLogs = true }) { Text("Install Logs") }
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    report.findings.forEach { finding ->
                        val color = when (finding.severity) {
                            Severity.BLOCKER -> MaterialTheme.colorScheme.error
                            Severity.WARNING -> MaterialTheme.colorScheme.secondary
                            Severity.INFO -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        Text("• ${finding.message}", color = color, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            Text("Window Chrome Mode", style = MaterialTheme.typography.labelMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WindowSizingMode.entries.forEach { mode ->
                    FilterChip(
                        selected = sizingMode == mode,
                        onClick = { sizingMode = mode },
                        label = { Text(mode.label) },
                    )
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = prefWText,
                    onValueChange = { prefWText = it.filter(Char::isDigit) },
                    label = { Text("Preferred Width (px)") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = prefHText,
                    onValueChange = { prefHText = it.filter(Char::isDigit) },
                    label = { Text("Preferred Height (px)") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
            }

            OutlinedTextField(
                value = args,
                onValueChange = { args = it },
                label = { Text("Launch Arguments") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = workingDir,
                onValueChange = { workingDir = it },
                label = { Text("Working Directory (drive_c relative, optional)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = envText,
                onValueChange = { envText = it },
                label = { Text("Environment Overrides (KEY=VALUE per line)") },
                minLines = 2,
                maxLines = 5,
                modifier = Modifier.fillMaxWidth(),
            )

            Text("Graphics Backend", style = MaterialTheme.typography.labelMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GraphicsBackend.entries.forEach { b ->
                    FilterChip(selected = backend == b, onClick = { backend = b }, label = { Text(b.label) })
                }
            }

            Text("Performance Preset", style = MaterialTheme.typography.labelMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PerformancePreset.entries.forEach { p ->
                    FilterChip(selected = preset == p, onClick = { preset = p }, label = { Text(p.label) })
                }
            }

            Text("Target Frame Rate", style = MaterialTheme.typography.labelMedium)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TargetFpsMode.entries.forEach { mode ->
                    FilterChip(selected = targetFps == mode, onClick = { targetFps = mode }, label = { Text(mode.label) })
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Dynamic resolution scaling under load", style = MaterialTheme.typography.bodyMedium)
                Switch(checked = dynamicRes, onCheckedChange = { dynamicRes = it })
            }

            Button(
                onClick = {
                    val updated = buildUpdatedProfile()
                    scope.launch {
                        container.library.save(updated)
                        onShowMessage("Saved configuration for ${updated.name}")
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Save Configuration")
            }
        }
    }

    if (showExePicker) {
        ExecutablePickerDialog(
            profile = profile,
            onRescan = {
                scope.launch {
                    val res = container.installerCoordinator.rescanPrefixExecutables(profile.id)
                    onShowMessage("Discovered ${res?.candidates?.size ?: 0} executable(s)")
                }
            },
            onSelect = { cand ->
                scope.launch {
                    container.installerCoordinator.selectLaunchExecutable(profile.id, cand)
                    showExePicker = false
                    onShowMessage("Selected ${cand.fileName}")
                }
            },
            onDismiss = { showExePicker = false },
        )
    }

    if (showLogs) {
        InstallLogDialog(
            appName = profile.name,
            lines = container.installerCoordinator.readSavedInstallLog(profile),
            onDismiss = { showLogs = false },
        )
    }
}

private fun queryDisplayMeta(context: Context, uri: Uri): Pair<String, Long?> {
    var name = uri.lastPathSegment ?: "app.exe"
    var size: Long? = null
    runCatching {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0 && !cursor.isNull(nameIdx)) name = cursor.getString(nameIdx)
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
            }
        }
    }
    return name to size
}
