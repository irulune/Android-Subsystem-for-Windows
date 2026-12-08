package io.github.irulune.windroid.ui.screens

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.irulune.windroid.WinDroidContainer
import io.github.irulune.windroid.core.compat.CompatibilityAssessor
import io.github.irulune.windroid.core.compat.KnownApps
import io.github.irulune.windroid.core.compat.Severity
import io.github.irulune.windroid.core.importing.ConfirmImportResult
import io.github.irulune.windroid.core.importing.DuplicateKind
import io.github.irulune.windroid.core.importing.StageAssessmentResult
import io.github.irulune.windroid.core.importing.StagedAssessment
import io.github.irulune.windroid.core.library.matching
import io.github.irulune.windroid.core.model.AppCategory
import io.github.irulune.windroid.core.model.AppProfile
import io.github.irulune.windroid.core.model.GraphicsBackend
import io.github.irulune.windroid.core.model.ImportKind
import io.github.irulune.windroid.core.model.LaunchSettings
import io.github.irulune.windroid.core.model.PerformancePreset
import io.github.irulune.windroid.core.model.TargetFpsMode
import io.github.irulune.windroid.core.performance.PerformanceAdvisor
import io.github.irulune.windroid.shortcut.PinShortcutResult
import io.github.irulune.windroid.shortcut.ShortcutHelper
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    container: WinDroidContainer,
    onOpenDetails: (AppProfile) -> Unit,
    onLaunchApp: (AppProfile) -> Unit,
    onShowMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val apps by container.library.apps.collectAsState()
    val hardwareSnap by container.hardwareMonitor.snapshot.collectAsState()

    var query by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf<AppCategory?>(null) }
    var importing by remember { mutableStateOf(false) }
    var stagedAssessment by remember { mutableStateOf<StagedAssessment?>(null) }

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
                title = { Text("WinDroid Library") },
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { if (!importing) filePicker.launch(arrayOf("*/*")) },
            ) {
                Icon(Icons.Default.Add, contentDescription = "Import EXE or MSI")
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
                label = { Text("Search Windows apps") },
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
                    Text("Loading library...", style = MaterialTheme.typography.bodyMedium)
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
                            Text("No Windows executables imported yet", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Tap + to import a .exe or .msi file. WinDroid inspects its PE/MSI header, " +
                                    "assesses MediaTek ARM64 compatibility, and lets you configure launch options or pin a Home Screen shortcut.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Button(onClick = { filePicker.launch(arrayOf("*/*")) }) {
                                Text("Import EXE / MSI")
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
                            val status = KnownApps.statusFor(profile.executable.fileName)
                            AppProfileCard(
                                profile = profile,
                                statusLabel = status.label,
                                onOpenDetails = { onOpenDetails(profile) },
                                onLaunch = { onLaunchApp(profile) },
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
            onDismiss = {
                val staged = assessment.staged
                stagedAssessment = null
                scope.launch { container.importCoordinator.discard(staged) }
            },
            onConfirm = { name, category, kind, allowDuplicate ->
                val staged = assessment.staged
                stagedAssessment = null
                scope.launch {
                    when (
                        val saved = container.importCoordinator.confirmImport(
                            staged = staged,
                            name = name,
                            category = category,
                            kind = kind,
                            allowDuplicate = allowDuplicate,
                        )
                    ) {
                        is ConfirmImportResult.Saved -> onShowMessage("Imported ${saved.profile.name}")
                        is ConfirmImportResult.Failed -> {
                            container.errorLog.record(saved.error)
                            onShowMessage(saved.error.message)
                        }
                    }
                }
            },
        )
    }
}

@Composable
private fun AppProfileCard(
    profile: AppProfile,
    statusLabel: String,
    onOpenDetails: () -> Unit,
    onLaunch: () -> Unit,
    onPinShortcut: () -> Unit,
) {
    Card(
        onClick = onOpenDetails,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(profile.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        "${profile.executable.fileName} • ${profile.executable.info.arch.label} • ${profile.kind.label}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                AssistChip(onClick = onOpenDetails, label = { Text(statusLabel) })
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onLaunch) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.size(4.dp))
                    Text("Launch")
                }
                OutlinedButton(onClick = onOpenDetails) {
                    Text("Details")
                }
                IconButton(onClick = onPinShortcut) {
                    Icon(Icons.Default.Share, contentDescription = "Add to Home Screen")
                }
            }
        }
    }
}

@Composable
private fun ConfirmImportDialog(
    assessment: StagedAssessment,
    onDismiss: () -> Unit,
    onConfirm: (name: String, category: AppCategory, kind: ImportKind, allowDuplicate: Boolean) -> Unit,
) {
    val staged = assessment.staged
    var name by remember { mutableStateOf(staged.suggestedName) }
    var category by remember { mutableStateOf(staged.suggestedCategory) }
    var kind by remember { mutableStateOf(staged.suggestedKind) }
    var allowDuplicate by remember { mutableStateOf(assessment.duplicate?.kind != DuplicateKind.EXACT_SHA256) }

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
                Text("Category", style = MaterialTheme.typography.labelMedium)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AppCategory.entries.forEach { c ->
                        FilterChip(
                            selected = category == c,
                            onClick = { category = c },
                            label = { Text(c.label) },
                        )
                    }
                }
                Text("Kind", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ImportKind.entries.forEach { k ->
                        FilterChip(
                            selected = kind == k,
                            onClick = { kind = k },
                            label = { Text(k.label) },
                        )
                    }
                }
                if (assessment.duplicate?.kind == DuplicateKind.EXACT_SHA256) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Import anyway", style = MaterialTheme.typography.bodySmall)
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
            Button(onClick = { onConfirm(name, category, kind, allowDuplicate) }) {
                Text("Add to Library")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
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
    var envText by remember(profile.id) {
        mutableStateOf(profile.launch.environment.entries.joinToString("\n") { "${it.key}=${it.value}" })
    }
    var backend by remember(profile.id) { mutableStateOf(profile.launch.graphicsBackend) }
    var preset by remember(profile.id) { mutableStateOf(profile.launch.performancePreset) }
    var targetFps by remember(profile.id) { mutableStateOf(profile.launch.targetFpsMode) }
    var dynamicRes by remember(profile.id) { mutableStateOf(profile.launch.dynamicResolution) }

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
        return profile.copy(
            launch = LaunchSettings(
                arguments = args,
                environment = envMap,
                graphicsBackend = backend,
                performancePreset = preset,
                targetFpsMode = targetFps,
                dynamicResolution = dynamicRes,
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
                                container.importCoordinator.deleteApp(profile)
                                onShowMessage("Deleted ${profile.name}")
                                onBack()
                            }
                        },
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = "Delete app")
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
                    Text("Launch")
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
                    Text("Executable & Compatibility", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text("${profile.executable.fileName} • ${profile.executable.info.arch.label} • ${profile.executable.info.subsystem.label}")
                    Text("SHA-256: ${profile.executable.sha256.take(16)}...")
                    Text("Forecast: ${report.level.label} • Status: ${report.status.label}")
                    Text("Resolved backend: ${plan.graphicsBackend.label} • Goal: ${plan.targetFps ?: "Uncapped"} FPS (${(plan.resolutionScale * 100).toInt()}%)")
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

            OutlinedTextField(
                value = args,
                onValueChange = { args = it },
                label = { Text("Launch Arguments") },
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
