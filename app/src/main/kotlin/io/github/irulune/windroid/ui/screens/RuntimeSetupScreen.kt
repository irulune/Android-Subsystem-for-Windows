package io.github.irulune.windroid.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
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
import io.github.irulune.windroid.core.deps.InstallOptions
import io.github.irulune.windroid.core.deps.SetupState
import io.github.irulune.windroid.core.deps.UpdateStatus
import io.github.irulune.windroid.core.deps.registry.SetStatus
import io.github.irulune.windroid.core.deps.resolve.DeviceFacts
import io.github.irulune.windroid.core.deps.resolve.ItemState
import io.github.irulune.windroid.core.deps.resolve.SetupPlan
import io.github.irulune.windroid.core.deps.resolve.toDeviceFacts
import io.github.irulune.windroid.setup.AutomaticSetupController
import io.github.irulune.windroid.setup.installApk
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class SetupMode { AUTOMATIC, MANUAL }

private fun formatSize(bytes: Long): String =
    if (bytes >= 1_000_000_000L) String.format(java.util.Locale.US, "%.1f GB", bytes / 1_000_000_000.0) else "${bytes / 1_000_000} MB"

/** The two ways to get a runtime: let WinDroid fetch it, or import your own files. Both stay available. */
@Composable
fun RuntimeSetupChooser(
    container: WinDroidContainer,
    mode: SetupMode,
    onModeChange: (SetupMode) -> Unit,
    onShowMessage: (String) -> Unit,
) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Runtime setup", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            ModeChoice(
                selected = mode == SetupMode.AUTOMATIC,
                title = "Automatic Setup",
                description = "Automatically find, download, verify, and install compatible runtime components.",
                onSelect = { onModeChange(SetupMode.AUTOMATIC) },
            )
            ModeChoice(
                selected = mode == SetupMode.MANUAL,
                title = "Manual Setup",
                description = "Import your own Wine, Box64, Box86, graphics driver, and display-server files.",
                onSelect = { onModeChange(SetupMode.MANUAL) },
            )
            Text(
                "You can switch at any time. Nothing you installed either way is deleted when you switch.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
    if (mode == SetupMode.AUTOMATIC) {
        AutomaticSetupCard(container, onShowMessage)
        InstalledVersionsCard(container, onShowMessage)
    }
}

@Composable
private fun ModeChoice(selected: Boolean, title: String, description: String, onSelect: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onSelect).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onSelect)
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            Text(description, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun CheckRow(checked: Boolean, text: String, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable { onChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = onChange)
        Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun DeviceSummary(facts: DeviceFacts?) {
    if (facts == null) {
        Text("Reading hardware information...", style = MaterialTheme.typography.bodySmall)
        return
    }
    Text("Android API ${facts.androidSdk}, ${facts.abis.joinToString()}", style = MaterialTheme.typography.bodySmall)
    Text(
        "${formatSize(facts.totalRamBytes)} RAM, ${formatSize(facts.freeStorageBytes)} free storage, ${facts.pageSizeBytes / 1024} KB memory pages",
        style = MaterialTheme.typography.bodySmall,
    )
    Text(
        "GPU: ${facts.gpuName ?: facts.gpu.label}${if (facts.isMediaTek) " (MediaTek)" else ""}, " +
            "Vulkan ${facts.vulkanVersion ?: "not found"}, OpenGL ES ${facts.glEsVersion ?: "unknown"}",
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun AutomaticSetupCard(container: WinDroidContainer, onShowMessage: (String) -> Unit) {
    val controller = container.setupController
    val state by controller.state.collectAsState()
    val hardware by container.hardwareMonitor.snapshot.collectAsState()
    val context = LocalContext.current
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Automatic Setup", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            DeviceSummary(hardware.profile?.toDeviceFacts(null))
            when (val current = state) {
                SetupState.Idle -> {
                    Text(
                        "WinDroid checks Termux's signed package lists, picks one compatible set for this phone and shows " +
                            "you exactly what it will download before anything large is fetched.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    var interrupted by remember { mutableStateOf(controller.pendingSetup()) }
                    if (interrupted != null) {
                        Text(
                            "An earlier setup was interrupted. Downloaded and unpacked files were kept, so it can continue where it stopped.",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { controller.resumePending() }) { Text("Resume setup") }
                            OutlinedButton(onClick = {
                                controller.discardPending()
                                interrupted = null
                            }) { Text("Discard") }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { controller.scan() }) { Text("Scan device and check sources") }
                        OutlinedButton(onClick = { controller.scan(refresh = true) }) { Text("Refresh lists") }
                    }
                }
                is SetupState.Working -> WorkingView(current, controller)
                is SetupState.Planned -> PlanView(current.plan, controller)
                is SetupState.Succeeded -> {
                    Text("Runtime ready: Wine ${current.set.version("WINE") ?: "installed"}.", fontWeight = FontWeight.SemiBold)
                    Text(
                        if (current.activated) {
                            "It passed its start-up check and is now the active runtime."
                        } else {
                            "It passed its start-up check but is not active. Switch to it under Installed runtime versions when you are ready."
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                    val apk = current.apkFile
                    if (apk != null) {
                        Text(
                            "The Termux:X11 display app was downloaded and checked against GitHub's checksum. " +
                                "Installing it is your decision: Android will ask you to confirm.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Button(onClick = { if (!installApk(context, apk)) onShowMessage("Could not open Android's installer for Termux:X11") }) {
                            Text("Install Termux:X11")
                        }
                    }
                    Text(
                        "Note: WinDroid cannot start the display server yet, so programs that need a window are not usable in this version.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedButton(onClick = { controller.reset() }) { Text("Done") }
                }
                is SetupState.Failed -> {
                    Text("Setup stopped: ${current.message}", color = MaterialTheme.colorScheme.error)
                    Text("Nothing was activated and your existing runtime was not changed.", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { controller.reset(); controller.scan() }) { Text("Try again") }
                        OutlinedButton(onClick = { controller.reset() }) { Text("Back") }
                    }
                }
                SetupState.Cancelled -> {
                    Text(
                        "Setup was cancelled. Partly downloaded files are kept, so a later run resumes where this one stopped.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { controller.reset(); controller.scan() }) { Text("Check again") }
                        OutlinedButton(onClick = { controller.reset() }) { Text("Back") }
                    }
                }
            }
        }
    }
}

@Composable
private fun WorkingView(state: SetupState.Working, controller: AutomaticSetupController) {
    Text(state.label, fontWeight = FontWeight.SemiBold)
    val total = state.bytesTotal
    if (total != null && total > 0) {
        LinearProgressIndicator(progress = { (state.bytesDone.toFloat() / total.toFloat()).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
        Text("${formatSize(state.bytesDone)} of ${formatSize(total)}", style = MaterialTheme.typography.bodySmall)
    } else {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }
    OutlinedButton(onClick = { controller.cancel() }) { Text("Cancel") }
    Text(
        "If Android closes WinDroid meanwhile, open it again: setup continues from the files already downloaded and unpacked. " +
            "If your phone keeps closing it, set WinDroid's battery usage to Unrestricted in Android's settings.",
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun PlanView(plan: SetupPlan, controller: AutomaticSetupController) {
    var includeApk by remember(plan) { mutableStateOf(false) }
    val activeOutOfDate = remember(plan) {
        controller.registry.activeSetId()?.let { !File(controller.registry.setDir(it), "bin/proot").isFile } == true
    }
    var activateAfter by remember(plan) { mutableStateOf(controller.registry.activeSetId() == null || activeOutOfDate) }
    when (val update = controller.updateStatus(plan)) {
        is UpdateStatus.Newer -> Text(
            "A newer Wine (${update.version}) is available. Your current runtime stays untouched unless you choose to switch.",
            style = MaterialTheme.typography.bodySmall,
        )
        is UpdateStatus.Changed -> Text(
            "An updated build of Wine ${update.version} is available. It differs from yours in its components, so it is installed beside it.",
            style = MaterialTheme.typography.bodySmall,
        )
        UpdateStatus.UpToDate -> Text("You already have the newest compatible Wine.", style = MaterialTheme.typography.bodySmall)
        UpdateStatus.NoRuntime -> Unit
    }
    if (activeOutOfDate) {
        Text(
            "The runtime you have installed is out of date: Wine in it cannot create its server folder. This update fixes that.",
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
        )
    }
    plan.listsCheckedAtMillis?.let { checked ->
        val hours = ((System.currentTimeMillis() - checked) / 3_600_000L).coerceAtLeast(0L)
        val age = when {
            hours < 1L -> "just now"
            hours < 48L -> "$hours hours ago"
            else -> "${hours / 24L} days ago"
        }
        Text(
            "Package lists last fetched $age. They are saved for a week and verified again every time they are used.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
    Text("This is what would be installed:", fontWeight = FontWeight.SemiBold)
    plan.items.forEach { item ->
        HorizontalDivider()
        val status = when (item.state) {
            ItemState.WILL_INSTALL -> "will be installed"
            ItemState.UNAVAILABLE -> "not available"
            ItemState.NOT_NEEDED -> "not needed"
        }
        Text("${item.title}: $status", fontWeight = FontWeight.SemiBold)
        val facts = listOfNotNull(
            item.version?.let { "version $it" },
            item.downloadBytes.takeIf { it > 0 }?.let { formatSize(it) },
            item.trust?.label,
            item.license.takeIf { item.state == ItemState.WILL_INSTALL },
        )
        if (facts.isNotEmpty()) Text(facts.joinToString("  |  "), style = MaterialTheme.typography.bodySmall)
        item.note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
    HorizontalDivider()
    plan.warnings.forEach { Text("Warning: $it", style = MaterialTheme.typography.bodySmall) }
    plan.blockers.forEach { Text("Cannot continue: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    Text(
        "Total download: ${formatSize(plan.downloadBytes)}. About ${formatSize(plan.installedBytes)} of storage once installed.",
        fontWeight = FontWeight.SemiBold,
    )
    if (plan.apk != null) {
        CheckRow(
            includeApk,
            "Also download the Termux:X11 display app. Its signature cannot prove who built it, so it is only checked against " +
                "GitHub's checksum. Android will ask you to approve the install.",
        ) { includeApk = it }
    }
    CheckRow(
        activateAfter,
        if (controller.registry.activeSetId() != null) {
            "Switch to this version when it passes its start-up check (your current runtime stays installed)"
        } else {
            "Start using it when it passes its start-up check"
        },
    ) { activateAfter = it }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            enabled = plan.canInstall,
            onClick = { controller.install(InstallOptions(activate = activateAfter, includeApk = includeApk && plan.apk != null)) },
        ) { Text("Download and install") }
        OutlinedButton(onClick = { controller.reset() }) { Text("Not now") }
        OutlinedButton(onClick = {
            controller.reset()
            controller.scan(refresh = true)
        }) { Text("Refresh lists") }
    }
}

@Composable
private fun InstalledVersionsCard(container: WinDroidContainer, onShowMessage: (String) -> Unit) {
    val registry = container.dependencyRegistry
    val data by registry.data.collectAsState()
    var activeId by remember { mutableStateOf(registry.activeSetId()) }
    LaunchedEffect(data) { activeId = registry.activeSetId() }
    val scope = rememberCoroutineScope()
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Installed runtime versions", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            if (data.sets.isEmpty()) Text("Nothing has been installed automatically yet.", style = MaterialTheme.typography.bodySmall)
            data.sets.sortedByDescending { it.createdAtMillis }.forEach { set ->
                HorizontalDivider()
                val active = set.id == activeId
                val label = set.version("WINE") ?: set.id
                val outOfDate = !File(registry.setDir(set.id), "bin/proot").isFile
                Text("Wine $label${if (active) "  (in use)" else ""}", fontWeight = FontWeight.SemiBold)
                val health = if (set.status == SetStatus.INSTALLED) "passed its checks" else "failed: ${set.statusNote ?: "unknown reason"}"
                Text("${formatSize(set.installedBytes)}  |  $health", style = MaterialTheme.typography.bodySmall)
                if (outOfDate) {
                    Text(
                        "Out of date: Wine in this version cannot create its server folder. Run Automatic Setup to get an updated one, then remove this one.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!active && set.status == SetStatus.INSTALLED && !outOfDate) {
                        Button(onClick = {
                            try {
                                registry.activate(set.id)
                                activeId = registry.activeSetId()
                                onShowMessage("Switched to Wine $label")
                            } catch (e: Exception) {
                                onShowMessage(e.message ?: "Could not switch")
                            }
                        }) { Text("Use this version") }
                    }
                    if (!active) {
                        OutlinedButton(onClick = {
                            scope.launch {
                                val problem = withContext(Dispatchers.IO) {
                                    try {
                                        registry.removeSet(set.id)
                                        null
                                    } catch (e: Exception) {
                                        e.message ?: "Could not remove it"
                                    }
                                }
                                onShowMessage(problem ?: "Removed Wine $label")
                            }
                        }) { Text("Remove") }
                    }
                }
                if (set.status == SetStatus.BROKEN) {
                    Text("To reinstall: remove this version, then run Automatic Setup again.", style = MaterialTheme.typography.bodySmall)
                }
            }
            if (activeId != null) {
                HorizontalDivider()
                Text(
                    "An automatic version is in use. Your manually imported files are untouched.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedButton(onClick = {
                    registry.deactivate()
                    activeId = null
                    onShowMessage("Now using your manually imported files")
                }) { Text("Use manually imported files instead") }
            }
            if (data.manual.isNotEmpty()) {
                Text(
                    "Manually imported: ${data.manual.joinToString { "${it.componentId} ${it.version ?: ""}".trim() }}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}
