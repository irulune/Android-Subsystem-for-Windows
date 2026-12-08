package io.github.irulune.windroid.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.irulune.windroid.WinDroidContainer
import io.github.irulune.windroid.core.compat.KnownApps
import io.github.irulune.windroid.core.memory.MemoryPressureLevel
import io.github.irulune.windroid.core.memory.ResourceProfile
import io.github.irulune.windroid.core.model.AppCategory
import io.github.irulune.windroid.core.model.GraphicsBackend
import io.github.irulune.windroid.core.model.PerformancePreset
import io.github.irulune.windroid.core.performance.PerformanceAdvisor
import io.github.irulune.windroid.core.runtime.ComponentState
import io.github.irulune.windroid.core.runtime.ComponentStatus
import io.github.irulune.windroid.ui.theme.WinDroidAmber
import io.github.irulune.windroid.ui.theme.WinDroidCoral
import io.github.irulune.windroid.ui.theme.WinDroidMint
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HardwareMonitorScreen(container: WinDroidContainer) {
    val scope = rememberCoroutineScope()
    val hw by container.hardwareMonitor.snapshot.collectAsState()
    val ramState by container.ramManager.state.collectAsState()
    val perfConfig by container.performanceConfig.collectAsState()
    var componentStatuses by remember { mutableStateOf<List<ComponentStatus>>(emptyList()) }

    LaunchedEffect(Unit) {
        componentStatuses = container.runtime.componentStatus()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Device, RAM & Runtime") },
                actions = {
                    IconButton(
                        onClick = {
                            container.hardwareMonitor.refreshAsync()
                            scope.launch { componentStatuses = container.runtime.componentStatus() }
                        },
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh hardware telemetry")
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
            // 1. Adaptive RAM Thermometer Card
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Adaptive RAM Thermometer", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    val therm = ramState.thermometer
                    val mem = ramState.snapshot
                    if (therm != null && mem != null) {
                        val barColor = when (therm.pressure) {
                            MemoryPressureLevel.NORMAL -> WinDroidMint
                            MemoryPressureLevel.ELEVATED, MemoryPressureLevel.MODERATE -> WinDroidAmber
                            MemoryPressureLevel.HIGH, MemoryPressureLevel.CRITICAL -> WinDroidCoral
                        }
                        LinearProgressIndicator(
                            progress = { therm.temperatureFraction },
                            color = barColor,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            "Pressure: ${therm.pressure.label} • ${(therm.temperatureFraction * 100).toInt()}% • " +
                                "${mem.availableSystemRamBytes / (1024 * 1024)} MiB free / ${mem.totalSystemRamBytes / (1024 * 1024)} MiB total",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            "WinDroid PSS: ${mem.appPssBytes / (1024 * 1024)} MiB • " +
                                "Cache budget: ${ramState.decision.recommendedCacheBudgetMb} MiB (Translation: ${ramState.decision.translationCacheBudgetMb} MiB) • " +
                                "Trims: ${ramState.trimCount}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(therm.statusText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        Text("Sampling real Android memory metrics...", style = MaterialTheme.typography.bodySmall)
                    }

                    Text("Resource Profile", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ResourceProfile.entries.forEach { rp ->
                            FilterChip(
                                selected = ramState.profile == rp,
                                onClick = {
                                    val updated = perfConfig.copy(resourceProfile = rp)
                                    container.applyPerformanceConfig(updated)
                                    scope.launch { container.preferencesRepository.savePerformanceConfig(updated) }
                                },
                                label = { Text(rp.label) },
                            )
                        }
                    }
                    Text(ramState.profile.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            // 2. CPU, GPU & Thermal Monitor Card
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("CPU, GPU & Thermal Capabilities", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    val p = hw.profile
                    if (p == null) {
                        Text("Probing hardware...", style = MaterialTheme.typography.bodySmall)
                    } else {
                        Text("Device: ${p.deviceName} (Android ${p.androidRelease}, SDK ${p.sdkLevel})", style = MaterialTheme.typography.bodySmall)
                        Text(
                            "SoC: ${p.socName ?: "Unknown"} • MediaTek: ${if (p.isMediaTek) "Yes" else "No"} • " +
                                "ABIs: ${p.abis.joinToString()} (32-bit: ${if (p.has32BitSupport) "Yes" else "No / WoW64 required"})",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        val cpuPct = hw.processCpuPercent?.let { "%.1f%%".format(java.util.Locale.US, it) } ?: "Sampling"
                        Text(
                            "CPU: ${p.cpuCores} cores • Max ${p.maxCpuFrequencyMhz ?: "?"} MHz • App CPU: $cpuPct • Page size: ${p.pageSizeBytes / 1024} KB",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        val tempTxt = hw.cpuTempCelsius?.let { " (%.1f°C)".format(java.util.Locale.US, it) } ?: ""
                        Text("Thermal Status: ${p.thermal.label}$tempTxt", style = MaterialTheme.typography.bodySmall)
                        Text(
                            "GPU: ${p.gpuName ?: "Unknown"} (${p.gpuFamily.label})",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        val vk = p.vulkan
                        Text(
                            if (vk != null) {
                                "Vulkan ${vk.version} • BC textures: ${vk.textureCompressionBc} • GeometryShader: ${vk.geometryShader} • ${vk.extensions.size} exts"
                            } else {
                                "Vulkan: Unavailable"
                            },
                            style = MaterialTheme.typography.bodySmall,
                        )
                        val gles = p.openGlEs
                        Text(
                            if (gles != null) {
                                "OpenGL ES ${gles.majorVersion}.${gles.minorVersion} (${gles.vendor} / ${gles.renderer})"
                            } else {
                                "OpenGL ES: Not reported"
                            },
                            style = MaterialTheme.typography.bodySmall,
                        )

                        val generalPlan = PerformanceAdvisor.buildPlan(
                            AppCategory.UTILITIES, p, GraphicsBackend.AUTO, PerformancePreset.BALANCED,
                            perfConfig, ramState.decision.pressure,
                        )
                        val creativePlan = PerformanceAdvisor.buildPlan(
                            AppCategory.CREATIVE, p, GraphicsBackend.AUTO, PerformancePreset.BALANCED,
                            perfConfig, ramState.decision.pressure,
                        )
                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                        Text(
                            "Selected backend: ${generalPlan.graphicsBackend.label}",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            "Target FPS goals — General: ${generalPlan.targetFps ?: "Uncapped"} FPS • Creative: ${creativePlan.targetFps ?: "Uncapped"} FPS (Scale ${(generalPlan.resolutionScale * 100).toInt()}%)",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }

            // 3. Runtime Components Card
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Runtime Components (filesDir/runtime)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    componentStatuses.forEach { status ->
                        val stateLabel = when (val s = status.state) {
                            ComponentState.NotIntegrated -> "Not installed"
                            is ComponentState.Ready -> "Ready (${s.version})"
                            is ComponentState.Broken -> "Error: ${s.reason}"
                        }
                        Text(
                            "• ${status.component.displayName} [${status.component.license}]: $stateLabel",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }

            // 4. Honest Compatibility Database Card
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Compatibility Database (Pre-Test Estimates)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    KnownApps.allEntries().forEach { app ->
                        Text(
                            "• ${app.displayName} — ${app.status.label} (${app.level.label})",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            "  ${app.note}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
