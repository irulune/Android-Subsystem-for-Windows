package io.github.irulune.windroid.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.irulune.windroid.WinDroidContainer
import io.github.irulune.windroid.core.deps.registry.ManualRecord
import io.github.irulune.windroid.core.model.TargetFpsMode
import io.github.irulune.windroid.core.runtime.ComponentId
import io.github.irulune.windroid.core.runtime.ComponentState
import io.github.irulune.windroid.core.runtime.PackageInstallResult
import io.github.irulune.windroid.core.runtime.RuntimeComponentPlanItem
import io.github.irulune.windroid.ui.input.InputQuickSettingsPanel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsAndDiagnosticsScreen(
    container: WinDroidContainer,
    onShowMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val darkTheme by container.darkTheme.collectAsState()
    val perfConfig by container.performanceConfig.collectAsState()
    val inputSettings by container.inputDispatcher.settings.collectAsState()
    val devices by container.inputDispatcher.connectedDevices.collectAsState()
    val errors by container.errorLog.entries.collectAsState()
    val hardwareSnap by container.hardwareMonitor.snapshot.collectAsState()

    var planItems by remember { mutableStateOf<List<RuntimeComponentPlanItem>>(emptyList()) }
    var pendingComponentForZip by remember { mutableStateOf<ComponentId?>(null) }

    suspend fun refreshPlan() {
        val items = withContext(Dispatchers.IO) {
            runCatching { container.runtimeProvisioner.buildProvisioningPlan(hardwareSnap.profile) }
                .getOrDefault(emptyList())
        }
        planItems = items
    }

    LaunchedEffect(hardwareSnap.profile) {
        refreshPlan()
    }

    val packagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        val component = pendingComponentForZip
        pendingComponentForZip = null
        if (uri == null || component == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                val stream = context.contentResolver.openInputStream(uri)
                if (stream == null) {
                    PackageInstallResult.Rejected("Could not open selected archive.")
                } else {
                    stream.use {
                        container.runtimeProvisioner.installZipPackage(
                            component = component,
                            version = "Custom",
                            archiveStream = it,
                        )
                    }
                }
            }
            refreshPlan()
            when (result) {
                is PackageInstallResult.Installed -> {
                        container.dependencyRegistry.recordManual(ManualRecord(result.component.name, null, result.sha256, System.currentTimeMillis()))
                        onShowMessage("Installed ${result.component.displayName} (${result.sha256.take(10)})")
                }
                is PackageInstallResult.Rejected ->
                    onShowMessage(result.reason)
            }
        }
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("ASW Settings & Runtime") }) },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 840.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Appearance & Window Manager", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    ToggleSettingRow(
                        label = "Dark obsidian theme (toggle off for light windows)",
                        checked = darkTheme,
                        onCheckedChange = { container.setDarkTheme(it) },
                    )
                }
            }

            var setupMode by remember { mutableStateOf(SetupMode.AUTOMATIC) }
            RuntimeSetupChooser(
                container = container,
                mode = setupMode,
                onModeChange = { setupMode = it },
                onShowMessage = onShowMessage,
            )
            if (setupMode == SetupMode.MANUAL) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("ARM64 Runtime Integration & Packages", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        "Provision verified Wine WoW64, Box64, Mesa/GL, or X11 display bridge .zip packages into app storage without root.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    planItems.forEach { item ->
                        HorizontalDivider()
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            val stateText = when (val st = item.currentState) {
                                is ComponentState.Ready -> "Ready (${st.version})"
                                is ComponentState.Broken -> "Broken: ${st.reason}"
                                ComponentState.NotIntegrated -> "Not installed"
                            }
                            Text(
                                "${item.component.displayName} — $stateText" + if (!item.recommended) " [Optional/Skip]" else "",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(item.note, style = MaterialTheme.typography.bodySmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = {
                                        pendingComponentForZip = item.component
                                        packagePicker.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                                    },
                                ) {
                                    Text("Import .zip")
                                }
                                if (item.currentState is ComponentState.Ready) {
                                    OutlinedButton(
                                        onClick = {
                                            container.runtimeProvisioner.removeComponent(item.component)
                                            container.dependencyRegistry.removeManual(item.component.name)
                                            scope.launch { refreshPlan() }
                                            onShowMessage("Removed ${item.component.displayName}")
                                        },
                                    ) {
                                        Text("Remove")
                                    }
                                }
                            }
                        }
                    }
                }
            }
            }

            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Performance Optimizations", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    ToggleSettingRow(
                        label = "Dynamic resolution scaling",
                        checked = perfConfig.dynamicResolutionScaling,
                        onCheckedChange = { v ->
                            val updated = perfConfig.copy(dynamicResolutionScaling = v)
                            container.applyPerformanceConfig(updated)
                            scope.launch { container.preferencesRepository.savePerformanceConfig(updated) }
                        },
                    )
                    ToggleSettingRow(
                        label = "Frame pacing (target 30/60 FPS goals)",
                        checked = perfConfig.framePacingEnabled,
                        onCheckedChange = { v ->
                            val updated = perfConfig.copy(framePacingEnabled = v)
                            container.applyPerformanceConfig(updated)
                            scope.launch { container.preferencesRepository.savePerformanceConfig(updated) }
                        },
                    )
                    ToggleSettingRow(
                        label = "Thermal-aware workload reduction",
                        checked = perfConfig.thermalReductionEnabled,
                        onCheckedChange = { v ->
                            val updated = perfConfig.copy(thermalReductionEnabled = v)
                            container.applyPerformanceConfig(updated)
                            scope.launch { container.preferencesRepository.savePerformanceConfig(updated) }
                        },
                    )
                    Text("Global Target FPS Mode", style = MaterialTheme.typography.labelMedium)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        TargetFpsMode.entries.forEach { mode ->
                            FilterChip(
                                selected = perfConfig.targetFpsMode == mode,
                                onClick = {
                                    val updated = perfConfig.copy(targetFpsMode = mode)
                                    container.applyPerformanceConfig(updated)
                                    scope.launch { container.preferencesRepository.savePerformanceConfig(updated) }
                                },
                                label = { Text(mode.label) },
                            )
                        }
                    }
                }
            }

            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Physical & Floating Input", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        "Connected keyboards: ${devices.keyboardNames.ifEmpty { listOf("None") }.joinToString()}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        "Connected mice/trackpads: ${devices.mouseNames.ifEmpty { listOf("None") }.joinToString()}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    HorizontalDivider()
                    ToggleSettingRow(
                        label = "Enable floating input ball",
                        checked = inputSettings.floatingBallEnabled,
                        onCheckedChange = { v ->
                            container.inputDispatcher.updateSettings { it.copy(floatingBallEnabled = v) }
                            scope.launch { container.preferencesRepository.saveInputSettings(container.inputDispatcher.settings.value) }
                        },
                    )
                    InputQuickSettingsPanel(
                        context = context,
                        settings = inputSettings,
                        onUpdateSettings = { transform ->
                            container.inputDispatcher.updateSettings(transform)
                            scope.launch { container.preferencesRepository.saveInputSettings(container.inputDispatcher.settings.value) }
                        },
                        scrollable = false,
                    )
                }
            }

            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Runtime Storage Paths", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("Root: ${container.runtimeLayout.rootDir.absolutePath}", style = MaterialTheme.typography.bodySmall)
                    Text("Prefixes: ${container.runtimeLayout.prefixesDir.absolutePath}", style = MaterialTheme.typography.bodySmall)
                    Text("Wine: ${container.runtimeLayout.wine64Bin.absolutePath}", style = MaterialTheme.typography.bodySmall)
                    Text("Box64: ${container.runtimeLayout.box64Bin.absolutePath}", style = MaterialTheme.typography.bodySmall)
                    Text("Mesa/GL: ${container.runtimeLayout.mesaDir.absolutePath}", style = MaterialTheme.typography.bodySmall)
                    Text("DXVK: ${container.runtimeLayout.dxvkDir.absolutePath}", style = MaterialTheme.typography.bodySmall)
                }
            }

            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Diagnostics Log (${errors.size})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                val text = errors.joinToString("\n\n") {
                                    "[${it.code}] ${it.message}${it.detail?.let { d -> "\n$d" } ?: ""}"
                                }
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cm?.setPrimaryClip(ClipData.newPlainText("ASW Diagnostics", text))
                                onShowMessage("Copied diagnostics log")
                            },
                            enabled = errors.isNotEmpty(),
                        ) { Text("Copy Log") }
                        OutlinedButton(
                            onClick = {
                                container.errorLog.clear()
                                onShowMessage("Cleared diagnostics log")
                            },
                            enabled = errors.isNotEmpty(),
                        ) { Text("Clear") }
                    }
                    if (errors.isEmpty()) {
                        Text("No errors recorded.", style = MaterialTheme.typography.bodySmall)
                    } else {
                        errors.take(20).forEach { entry ->
                            Text(
                                "• [${entry.code}] ${entry.message}",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                            )
                            entry.detail?.let {
                                Text("  $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
        }
    }
}

@Composable
private fun ToggleSettingRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
