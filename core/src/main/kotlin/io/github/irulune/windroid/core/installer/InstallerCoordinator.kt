package io.github.irulune.windroid.core.installer

import io.github.irulune.windroid.core.error.WinDroidError
import io.github.irulune.windroid.core.executable.FileFormat
import io.github.irulune.windroid.core.executable.PeResourceExtractor
import io.github.irulune.windroid.core.hardware.HardwareProfile
import io.github.irulune.windroid.core.importing.ExecutableImporter
import io.github.irulune.windroid.core.library.AppLibrary
import io.github.irulune.windroid.core.memory.ThermometerReading
import io.github.irulune.windroid.core.model.AppProfile
import io.github.irulune.windroid.core.model.DiscoveredExecutable
import io.github.irulune.windroid.core.model.ImportKind
import io.github.irulune.windroid.core.model.InstallationState
import io.github.irulune.windroid.core.model.PrefixConfig
import io.github.irulune.windroid.core.model.PrefixSharingMode
import io.github.irulune.windroid.core.performance.PerformancePlan
import io.github.irulune.windroid.core.runtime.ManagedProcessHandle
import io.github.irulune.windroid.core.runtime.ManagedWindowsRuntime
import io.github.irulune.windroid.core.runtime.RuntimeDirectoryLayout
import io.github.irulune.windroid.core.runtime.RuntimeProcessStarter
import io.github.irulune.windroid.core.runtime.SystemRuntimeProcessStarter
import io.github.irulune.windroid.core.runtime.WineEnvironmentBuilder
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class InstallRequest(
    val profileId: String,
    val confirmedByUser: Boolean,
    val appName: String? = null,
    val customInstallSubdir: String = "",
    val installerArguments: String = "",
    val prefixSharingMode: PrefixSharingMode = PrefixSharingMode.ISOLATED,
    val sharedPrefixId: String? = null,
    val sharedWithNote: String? = null,
)

enum class InstallPhase {
    IDLE,
    RUNNING,
    SUCCEEDED,
    FAILED,
    CANCELLED,
}

data class InstallSessionState(
    val profileId: String,
    val appName: String,
    val phase: InstallPhase,
    val progressMessage: String,
    val isMsi: Boolean,
    val logs: List<String> = emptyList(),
    val discoveredExecutables: List<DiscoveredExecutable> = emptyList(),
    val selectedExecutable: DiscoveredExecutable? = null,
    val isAmbiguous: Boolean = false,
    val error: WinDroidError? = null,
    val startedAtMillis: Long = 0L,
    val finishedAtMillis: Long? = null,
)

/**
 * Coordinates user-confirmed Windows `.exe` / `.msi` installer execution in isolated prefixes,
 * live log capture, timeout/cancellation recovery, and post-install executable discovery.
 */
class InstallerCoordinator(
    private val library: AppLibrary,
    private val importer: ExecutableImporter,
    private val layout: RuntimeDirectoryLayout,
    private val runtime: ManagedWindowsRuntime,
    private val prefixManager: WinePrefixManager = WinePrefixManager(layout),
    private val processStarter: RuntimeProcessStarter = SystemRuntimeProcessStarter(),
    private val hardwareProvider: () -> HardwareProfile? = { null },
    private val performanceProvider: (AppProfile) -> PerformancePlan? = { null },
    private val thermometerProvider: () -> ThermometerReading? = { null },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val defaultTimeoutMillis: Long = DEFAULT_INSTALL_TIMEOUT_MILLIS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val mutableStates = MutableStateFlow<Map<String, InstallSessionState>>(emptyMap())
    val installStates: StateFlow<Map<String, InstallSessionState>> = mutableStates.asStateFlow()

    private val activeHandles = LinkedHashMap<String, ManagedProcessHandle>()
    private val activeJobs = LinkedHashMap<String, Job>()
    private val startingProfiles = LinkedHashSet<String>()

    /**
     * Resolves the executable that should be launched for [profile].
     * Uses the discovered/selected prefix binary for installed apps, or the stored binary for portable `.exe`s.
     */
    fun resolveLaunchExecutable(profile: AppProfile): File =
        if (profile.kind == ImportKind.INSTALLER) {
            prefixManager.resolveExecutableInPrefix(profile) ?: importer.fileFor(profile)
        } else {
            importer.fileFor(profile)
        }

    /** Refreshes discovered executables inside an existing prefix without re-running the installer. */
    suspend fun rescanPrefixExecutables(profileId: String): DiscoveryResult? {
        library.load()
        val profile = library.apps.value.orEmpty().firstOrNull { it.id == profileId } ?: return null
        val prefixDir = prefixManager.prefixDir(profile.effectivePrefixId())
        val discovery = PrefixExecutableScanner.discover(prefixDir, profile.name)
        val iconRel = extractIconForSelection(profile, discovery.suggestedDefault, prefixDir)
        val updated = profile.copy(
            discoveredExecutables = discovery.candidates,
            launchExecutableRelativePath = profile.launchExecutableRelativePath ?: discovery.suggestedDefault?.relativePathInPrefix,
            extractedIconRelativePath = iconRel ?: profile.extractedIconRelativePath,
        )
        library.save(updated)
        return discovery
    }

    suspend fun selectLaunchExecutable(profileId: String, candidate: DiscoveredExecutable): AppProfile? {
        library.load()
        val profile = library.apps.value.orEmpty().firstOrNull { it.id == profileId } ?: return null
        val prefixDir = prefixManager.prefixDir(profile.effectivePrefixId())
        val iconRel = extractIconForSelection(profile, candidate, prefixDir) ?: profile.extractedIconRelativePath
        val updated = profile.copy(
            launchExecutableRelativePath = candidate.relativePathInPrefix,
            installState = InstallationState.INSTALLED,
            discoveredExecutables = if (profile.discoveredExecutables.any { it.relativePathInPrefix == candidate.relativePathInPrefix }) {
                profile.discoveredExecutables
            } else {
                profile.discoveredExecutables + candidate
            },
            extractedIconRelativePath = iconRel,
        )
        library.save(updated)
        mutableStates.value[profileId]?.let { cur ->
            mutableStates.value = mutableStates.value + (profileId to cur.copy(selectedExecutable = candidate))
        }
        return updated
    }

    /**
     * Validates preconditions and starts installation asynchronously.
     * Refuses to execute unless [InstallRequest.confirmedByUser] is true and no duplicate
     * installation is already running for the same profile.
     */
    suspend fun startInstall(request: InstallRequest): Boolean {
        if (!request.confirmedByUser) {
            updateState(
                request.profileId,
                InstallSessionState(
                    profileId = request.profileId,
                    appName = request.appName ?: "Windows App",
                    phase = InstallPhase.FAILED,
                    progressMessage = "Installation requires explicit user confirmation.",
                    isMsi = false,
                    error = WinDroidError.InstallerFailed(request.appName ?: "App", detail = "User confirmation required."),
                ),
            )
            return false
        }

        synchronized(this) {
            if (activeJobs[request.profileId]?.isActive == true || request.profileId in startingProfiles) {
                val existing = mutableStates.value[request.profileId]
                if (existing != null) {
                    updateState(
                        request.profileId,
                        existing.copy(
                            logs = existing.logs + "[ASW] Duplicate install request ignored: installation already active.",
                        ),
                    )
                }
                return false
            }
            startingProfiles.add(request.profileId)
        }
        return try {
            startInstallInternal(request)
        } finally {
            synchronized(this) {
                startingProfiles.remove(request.profileId)
            }
        }
    }

    private suspend fun startInstallInternal(request: InstallRequest): Boolean {

        library.load()
        val profile = library.apps.value.orEmpty().firstOrNull { it.id == request.profileId } ?: return false
        val appName = request.appName?.trim()?.takeIf { it.isNotEmpty() } ?: profile.name
        val installerFile = importer.fileFor(profile)
        val isMsi = installerFile.extension.equals("msi", ignoreCase = true) ||
            profile.executable.info.format == FileFormat.MSI

        if (profile.kind == ImportKind.PROGRAM) {
            library.save(profile.copy(name = appName, installState = InstallationState.PORTABLE))
            updateState(
                profile.id,
                InstallSessionState(
                    profileId = profile.id,
                    appName = appName,
                    phase = InstallPhase.SUCCEEDED,
                    progressMessage = "Portable application ready — no installation required.",
                    isMsi = false,
                    startedAtMillis = clock(),
                    finishedAtMillis = clock(),
                ),
            )
            return true
        }

        if (!installerFile.isFile) {
            val err = WinDroidError.InstallerFailed(appName, detail = "Installer file missing at ${installerFile.absolutePath}")
            library.save(profile.copy(name = appName, installState = InstallationState.FAILED))
            updateState(
                profile.id,
                InstallSessionState(
                    profileId = profile.id,
                    appName = appName,
                    phase = InstallPhase.FAILED,
                    progressMessage = err.message,
                    isMsi = isMsi,
                    error = err,
                    startedAtMillis = clock(),
                    finishedAtMillis = clock(),
                ),
            )
            return false
        }

        val resolvedPrefixId = if (
            request.prefixSharingMode == PrefixSharingMode.SHARED_EXPLICIT &&
            !request.sharedPrefixId.isNullOrBlank()
        ) {
            request.sharedPrefixId.trim()
        } else {
            profile.effectivePrefixId()
        }
        val prefixConfig = PrefixConfig(
            prefixId = resolvedPrefixId,
            sharingMode = request.prefixSharingMode,
            sharedWithNote = request.sharedWithNote,
            customInstallSubdir = request.customInstallSubdir.trim(),
        )
        layout.ensureBaseDirectories()
        val prefixDir = prefixManager.preparePrefix(profile.id, prefixConfig)
        val logFile = layout.installLogFile(profile.id)
        val logRelPath = logFile.relativeTo(layout.rootDir).invariantSeparatorsPath

        val missing = runtime.findMissingComponents(profile)
        if (missing.isNotEmpty()) {
            val detail = "Missing or non-executable runtime components: ${missing.joinToString { it.displayName }}"
            val err = WinDroidError.RuntimeUnavailable(appName, detail)
            val failLogs = listOf(
                "[ASW] Installer pre-flight failed for $appName (${installerFile.name})",
                "[ASW] $detail",
                "[ASW] Prefix prepared at ${prefixDir.absolutePath}; user installer file preserved.",
            )
            writeInstallLog(logFile, failLogs)
            library.save(
                profile.copy(
                    name = appName,
                    installState = InstallationState.FAILED,
                    prefix = prefixConfig,
                    installLogRelativePath = logRelPath,
                ),
            )
            updateState(
                profile.id,
                InstallSessionState(
                    profileId = profile.id,
                    appName = appName,
                    phase = InstallPhase.FAILED,
                    progressMessage = err.message,
                    isMsi = isMsi,
                    logs = failLogs,
                    error = err,
                    startedAtMillis = clock(),
                    finishedAtMillis = clock(),
                ),
            )
            return false
        }

        val targetInstallDir = prefixManager.resolveInstallDirectory(
            prefixId = prefixConfig.prefixId,
            appName = appName,
            customSubdir = prefixConfig.customInstallSubdir,
        )
        val preSnapshot = PrefixExecutableScanner.snapshotExePaths(prefixDir)
        val updatedProfile = profile.copy(
            name = appName,
            installState = InstallationState.INSTALLING,
            prefix = prefixConfig,
            installLogRelativePath = logRelPath,
        )
        library.save(updatedProfile)

        val spec = WineEnvironmentBuilder.buildInstaller(
            profile = updatedProfile,
            installerFile = installerFile,
            layout = layout,
            hardware = hardwareProvider(),
            performance = performanceProvider(updatedProfile),
            ramThermometer = thermometerProvider(),
            installerArguments = request.installerArguments,
            customInstallSubdir = prefixConfig.customInstallSubdir,
            targetMsiInstallDir = targetInstallDir,
        )

        val startedAt = clock()
        val initLogs = listOf(
            "[ASW] Starting ${if (isMsi) "Wine MSI" else "Wine EXE"} installer for $appName",
            "[ASW] Prefix: ${prefixDir.absolutePath} (${prefixConfig.sharingMode.label})",
            "[ASW] Command: ${spec.command.joinToString(" ")}",
        )
        updateState(
            profile.id,
            InstallSessionState(
                profileId = profile.id,
                appName = appName,
                phase = InstallPhase.RUNNING,
                progressMessage = if (isMsi) "Running MSI installer via Wine..." else "Running EXE installer via Wine...",
                isMsi = isMsi,
                logs = initLogs,
                startedAtMillis = startedAt,
            ),
        )

        val startedSignal = CompletableDeferred<Boolean>()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            runInstallerProcess(
                profile = updatedProfile,
                appName = appName,
                prefixDir = prefixDir,
                logFile = logFile,
                logRelPath = logRelPath,
                preSnapshot = preSnapshot,
                spec = spec,
                isMsi = isMsi,
                startedAt = startedAt,
                startedSignal = startedSignal,
            )
        }
        synchronized(this) {
            activeJobs[profile.id] = job
        }
        job.invokeOnCompletion { startedSignal.complete(false) }
        job.start()
        return startedSignal.await()
    }

    suspend fun awaitInstall(profileId: String) {
        val job = synchronized(this) { activeJobs[profileId] }
        job?.join()
    }

    fun cancelInstall(profileId: String) {
        scope.launch { cancelAndAwait(profileId) }
    }

    suspend fun cancelAndAwait(profileId: String) {
        val handle = synchronized(this) { activeHandles.remove(profileId) }
        val job = synchronized(this) { activeJobs.remove(profileId) }
        job?.cancel()
        handle?.destroy()
        job?.join()

        val cur = mutableStates.value[profileId] ?: return
        val cancelLogs = (cur.logs + "[ASW] Installation cancelled by user. Imported installer preserved.").takeLast(400)
        layout.logsDir.mkdirs()
        writeInstallLog(layout.installLogFile(profileId), cancelLogs)
        library.load()
        library.apps.value.orEmpty().firstOrNull { it.id == profileId }?.let { profile ->
            library.save(profile.copy(installState = InstallationState.NOT_INSTALLED))
        }
        updateState(
            profileId,
            cur.copy(
                phase = InstallPhase.CANCELLED,
                progressMessage = "Installation cancelled",
                logs = cancelLogs,
                error = WinDroidError.InstallerCancelled(cur.appName),
                finishedAtMillis = clock(),
            ),
        )
    }

    fun readSavedInstallLog(profile: AppProfile): List<String> {
        val rel = profile.installLogRelativePath ?: return emptyList()
        val rootCanonical = layout.rootDir.canonicalFile
        val file = File(rootCanonical, rel).canonicalFile
        if (!file.path.startsWith(rootCanonical.path + File.separator)) return emptyList()
        return if (file.isFile) runCatching { file.readLines() }.getOrDefault(emptyList()) else emptyList()
    }

    private suspend fun runInstallerProcess(
        profile: AppProfile,
        appName: String,
        prefixDir: File,
        logFile: File,
        logRelPath: String,
        preSnapshot: Set<String>,
        spec: io.github.irulune.windroid.core.runtime.RuntimeLaunchSpec,
        isMsi: Boolean,
        startedAt: Long,
        startedSignal: CompletableDeferred<Boolean>,
    ) {
        val collectedLogs = (mutableStates.value[profile.id]?.logs ?: emptyList()).toMutableList()
        fun appendLog(line: String) {
            synchronized(collectedLogs) {
                collectedLogs.add(line)
                if (collectedLogs.size > 400) collectedLogs.removeAt(0)
                val cur = mutableStates.value[profile.id]
                if (cur != null && cur.phase == InstallPhase.RUNNING) {
                    updateState(profile.id, cur.copy(logs = collectedLogs.toList()))
                }
            }
        }

        val handle = try {
            processStarter.start(spec) { line -> appendLog(line) }
        } catch (t: Throwable) {
            startedSignal.complete(false)
            appendLog("[ASW] Failed to start installer process: $t")
            writeInstallLog(logFile, collectedLogs)
            val err = WinDroidError.InstallerFailed(appName, detail = t.toString())
            library.save(profile.copy(installState = InstallationState.FAILED, installLogRelativePath = logRelPath))
            updateState(
                profile.id,
                InstallSessionState(
                    profileId = profile.id,
                    appName = appName,
                    phase = InstallPhase.FAILED,
                    progressMessage = err.message,
                    isMsi = isMsi,
                    logs = collectedLogs.toList(),
                    error = err,
                    startedAtMillis = startedAt,
                    finishedAtMillis = clock(),
                ),
            )
            synchronized(this) { activeJobs.remove(profile.id) }
            return
        }

        synchronized(this) { activeHandles[profile.id] = handle }
        startedSignal.complete(true)

        try {
            val exitCode = withTimeoutOrNull(defaultTimeoutMillis) {
                handle.awaitExit()
            }
            currentCoroutineContext().ensureActive()
            if (exitCode == null) {
                handle.destroy()
                val timeoutSecs = (defaultTimeoutMillis / 1_000L).coerceAtLeast(1L)
                appendLog("[ASW] Installer timed out after ${timeoutSecs}s and was terminated.")
                writeInstallLog(logFile, collectedLogs)
                val err = WinDroidError.InstallerTimeout(appName, timeoutSecs)
                library.save(profile.copy(installState = InstallationState.FAILED, installLogRelativePath = logRelPath))
                updateState(
                    profile.id,
                    InstallSessionState(
                        profileId = profile.id,
                        appName = appName,
                        phase = InstallPhase.FAILED,
                        progressMessage = err.message,
                        isMsi = isMsi,
                        logs = collectedLogs.toList(),
                        error = err,
                        startedAtMillis = startedAt,
                        finishedAtMillis = clock(),
                    ),
                )
                return
            }

            appendLog("[ASW] Installer exited with code $exitCode")
            if (exitCode != 0) {
                writeInstallLog(logFile, collectedLogs)
                val err = WinDroidError.InstallerFailed(appName, exitCode = exitCode, detail = "Process exited with $exitCode")
                library.save(profile.copy(installState = InstallationState.FAILED, installLogRelativePath = logRelPath))
                updateState(
                    profile.id,
                    InstallSessionState(
                        profileId = profile.id,
                        appName = appName,
                        phase = InstallPhase.FAILED,
                        progressMessage = err.message,
                        isMsi = isMsi,
                        logs = collectedLogs.toList(),
                        error = err,
                        startedAtMillis = startedAt,
                        finishedAtMillis = clock(),
                    ),
                )
                return
            }

            // Scan Wine prefix to locate the actual launch executable(s).
            val discovery = PrefixExecutableScanner.discover(prefixDir, appName, preSnapshot)
            val chosen = discovery.suggestedDefault
            val iconRel = extractIconForSelection(profile, chosen, prefixDir)
            if (chosen == null) {
                appendLog("[ASW] Installer exited 0, but no launchable main .exe was auto-detected inside prefix.")
                writeInstallLog(logFile, collectedLogs)
                val err = WinDroidError.InstallerFailed(
                    appName,
                    detail = "Installer exited normally, but no application .exe was discovered in the Wine prefix. Use 'Select Executable' manually if files were placed elsewhere.",
                )
                library.save(
                    profile.copy(
                        installState = InstallationState.FAILED,
                        discoveredExecutables = discovery.candidates,
                        installLogRelativePath = logRelPath,
                    ),
                )
                updateState(
                    profile.id,
                    InstallSessionState(
                        profileId = profile.id,
                        appName = appName,
                        phase = InstallPhase.FAILED,
                        progressMessage = err.message,
                        isMsi = isMsi,
                        logs = collectedLogs.toList(),
                        discoveredExecutables = discovery.candidates,
                        isAmbiguous = true,
                        error = err,
                        startedAtMillis = startedAt,
                        finishedAtMillis = clock(),
                    ),
                )
                return
            }

            appendLog("[ASW] Discovered ${discovery.candidates.size} executable(s). Selected: ${chosen.relativePathInPrefix}")
            writeInstallLog(logFile, collectedLogs)
            library.save(
                profile.copy(
                    installState = InstallationState.INSTALLED,
                    launchExecutableRelativePath = chosen.relativePathInPrefix,
                    discoveredExecutables = discovery.candidates,
                    installLogRelativePath = logRelPath,
                    extractedIconRelativePath = iconRel ?: profile.extractedIconRelativePath,
                ),
            )
            updateState(
                profile.id,
                InstallSessionState(
                    profileId = profile.id,
                    appName = appName,
                    phase = InstallPhase.SUCCEEDED,
                    progressMessage = if (discovery.isAmbiguous) {
                        "Installed (${chosen.fileName} selected — multiple executables found)"
                    } else {
                        "Installed cleanly (${chosen.fileName})"
                    },
                    isMsi = isMsi,
                    logs = collectedLogs.toList(),
                    discoveredExecutables = discovery.candidates,
                    selectedExecutable = chosen,
                    isAmbiguous = discovery.isAmbiguous,
                    startedAtMillis = startedAt,
                    finishedAtMillis = clock(),
                ),
            )
        } catch (ce: CancellationException) {
            handle.destroy()
            throw ce
        } finally {
            synchronized(this) {
                activeHandles.remove(profile.id)
                activeJobs.remove(profile.id)
            }
        }
    }

    private fun extractIconForSelection(
        profile: AppProfile,
        candidate: DiscoveredExecutable?,
        prefixDir: File,
    ): String? {
        val targetExe = candidate?.let { File(prefixDir, it.relativePathInPrefix) }
            ?.takeIf { it.isFile }
            ?: importer.fileFor(profile).takeIf { it.isFile }
            ?: return null
        val appDir = importer.fileFor(profile).parentFile ?: return null
        val extracted = PeResourceExtractor.extractIcon(targetExe, appDir, "app-icon")
        return extracted.extractedFile?.let { "apps/${profile.id}/${it.name}" }
    }

    private fun writeInstallLog(logFile: File, lines: List<String>) {
        runCatching {
            logFile.parentFile?.mkdirs()
            logFile.writeText(lines.joinToString("\n"))
        }
    }

    private fun updateState(profileId: String, state: InstallSessionState) {
        mutableStates.value = mutableStates.value + (profileId to state)
    }

    companion object {
        const val DEFAULT_INSTALL_TIMEOUT_MILLIS = 10L * 60L * 1_000L
    }
}
