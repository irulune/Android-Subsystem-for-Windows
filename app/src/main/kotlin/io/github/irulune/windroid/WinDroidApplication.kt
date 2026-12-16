package io.github.irulune.windroid

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.res.Configuration
import io.github.irulune.windroid.core.deps.SetupManager
import io.github.irulune.windroid.core.deps.catalog.DependencyCatalog
import io.github.irulune.windroid.core.deps.net.JdkHttpClient
import io.github.irulune.windroid.core.deps.registry.DependencyRegistry
import io.github.irulune.windroid.core.deps.resolve.toDeviceFacts
import io.github.irulune.windroid.core.error.ErrorLog
import io.github.irulune.windroid.core.error.WinDroidError
import io.github.irulune.windroid.core.importing.ExecutableImporter
import io.github.irulune.windroid.core.importing.ImportCoordinator
import io.github.irulune.windroid.core.input.InputDispatcher
import io.github.irulune.windroid.core.installer.InstallerCoordinator
import io.github.irulune.windroid.core.installer.WinePrefixManager
import io.github.irulune.windroid.core.library.JsonAppLibrary
import io.github.irulune.windroid.core.memory.AdaptiveRamManager
import io.github.irulune.windroid.core.performance.FpsTracker
import io.github.irulune.windroid.core.performance.PerformanceAdvisor
import io.github.irulune.windroid.core.performance.PerformanceConfig
import io.github.irulune.windroid.core.runtime.HangoverSelfTest
import io.github.irulune.windroid.core.runtime.ManagedWindowsRuntime
import io.github.irulune.windroid.core.runtime.RuntimeDirectoryLayout
import io.github.irulune.windroid.core.runtime.RuntimeProvisioner
import io.github.irulune.windroid.core.runtime.SystemRuntimeProcessStarter
import io.github.irulune.windroid.core.window.DesktopWindowManager
import io.github.irulune.windroid.data.AppPreferencesRepository
import io.github.irulune.windroid.hardware.AndroidHardwareMonitor
import io.github.irulune.windroid.input.AndroidInputBridge
import io.github.irulune.windroid.setup.AutomaticSetupController
import io.github.irulune.windroid.setup.termuxX11State
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Application-scoped container wiring :core subsystem logic with real Android probes, input, storage, and windows. */
class WinDroidContainer(application: Application) {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val errorLog = ErrorLog(File(application.filesDir, "errors.json"))
    val libraryRoot = File(application.filesDir, "library")
    val library = JsonAppLibrary(
        file = File(libraryRoot, "library.json"),
        onCorrupt = { backup, cause ->
            errorLog.record(
                WinDroidError.StorageFailure(
                    "Library file was unreadable and backed up to ${backup.name}.",
                    cause.toString(),
                ),
            )
        },
    )
    val importer = ExecutableImporter(libraryRoot)
    val importCoordinator = ImportCoordinator(importer, library)

    val ramManager = AdaptiveRamManager()
    val inputDispatcher = InputDispatcher()
    val preferencesRepository = AppPreferencesRepository(application)
    val runtimeLayout = RuntimeDirectoryLayout(File(application.filesDir, "runtime"))
    val prefixManager = WinePrefixManager(runtimeLayout)
    val runtimeProvisioner = RuntimeProvisioner(runtimeLayout)
    val dependencyRegistry = DependencyRegistry(runtimeLayout.rootDir)
    val fpsTracker = FpsTracker()

    private val mutablePerformanceConfig = MutableStateFlow(PerformanceConfig())
    val performanceConfig: StateFlow<PerformanceConfig> = mutablePerformanceConfig.asStateFlow()

    private val mutableDarkTheme = MutableStateFlow(true)
    val darkTheme: StateFlow<Boolean> = mutableDarkTheme.asStateFlow()

    val hardwareMonitor: AndroidHardwareMonitor = AndroidHardwareMonitor(
        context = application,
        ramManager = ramManager,
        runtimePidProvider = { runtime.activePid() },
    )

    val runtime: ManagedWindowsRuntime = ManagedWindowsRuntime(
        layout = runtimeLayout,
        displayServerProbe = { termuxX11State(application) },
        hardwareProvider = { hardwareMonitor.snapshot.value.profile },
        performanceProvider = { profile ->
            PerformanceAdvisor.buildPlan(
                category = profile.category,
                hardware = hardwareMonitor.snapshot.value.profile,
                requestedBackend = profile.launch.graphicsBackend,
                preset = profile.launch.performancePreset,
                config = mutablePerformanceConfig.value,
                memoryPressure = ramManager.state.value.decision.pressure,
            )
        },
        thermometerProvider = { ramManager.state.value.thermometer },
    )

    val setupController = AutomaticSetupController(
        application = application,
        manager = SetupManager(
            catalog = DependencyCatalog.bundled(),
            http = JdkHttpClient(),
            root = runtimeLayout.rootDir,
            registry = dependencyRegistry,
            selfTest = HangoverSelfTest(SystemRuntimeProcessStarter(), runtimeLayout.tmpDir),
        ),
        registry = dependencyRegistry,
        facts = { hardwareMonitor.snapshot.value.profile?.toDeviceFacts(application.applicationInfo.targetSdkVersion) },
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    )

    val installerCoordinator: InstallerCoordinator = InstallerCoordinator(
        library = library,
        importer = importer,
        layout = runtimeLayout,
        runtime = runtime,
        prefixManager = prefixManager,
        hardwareProvider = { hardwareMonitor.snapshot.value.profile },
        performanceProvider = { profile ->
            PerformanceAdvisor.buildPlan(
                category = profile.category,
                hardware = hardwareMonitor.snapshot.value.profile,
                requestedBackend = profile.launch.graphicsBackend,
                preset = profile.launch.performancePreset,
                config = mutablePerformanceConfig.value,
                memoryPressure = ramManager.state.value.decision.pressure,
            )
        },
        thermometerProvider = { ramManager.state.value.thermometer },
    )

    val windowManager: DesktopWindowManager = DesktopWindowManager(
        onFocusSession = { sessionId -> runtime.setFocusedSession(sessionId) },
        onTerminateSession = { sessionId -> runtime.stopSession(sessionId) },
    )

    val inputBridge: AndroidInputBridge = AndroidInputBridge(application, inputDispatcher)

    init {
        inputDispatcher.attachSink("runtime", runtime)
        ramManager.registerCacheTrimmer("hardwareMonitor") { hardwareMonitor.trimCaches() }

        appScope.launch(Dispatchers.IO) {
            runtimeLayout.ensureBaseDirectories()
            importer.clearStaging()
            library.load()
            val saved = preferencesRepository.settings.first()
            inputDispatcher.updateSettings { saved.input }
            mutableDarkTheme.value = saved.darkTheme
            applyPerformanceConfig(saved.performance)
        }
        appScope.launch {
            runtime.sessions.collect { sessions ->
                val anyRunning = sessions.values.any { it.exitCode == null }
                ramManager.setRuntimeActive(anyRunning)
                windowManager.syncRuntimeSessions(sessions)
            }
        }
        hardwareMonitor.startMonitoring()
        inputBridge.startListening()
    }

    fun applyPerformanceConfig(config: PerformanceConfig) {
        mutablePerformanceConfig.value = config
        ramManager.setProfile(config.resourceProfile)
    }

    fun setDarkTheme(dark: Boolean) {
        mutableDarkTheme.value = dark
        appScope.launch { preferencesRepository.saveDarkTheme(dark) }
    }

    fun resolveIconFile(relativePath: String?): File? {
        val rel = relativePath?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val rootCanonical = libraryRoot.canonicalFile
        val candidate = File(rootCanonical, rel).canonicalFile
        return if (candidate.isFile && candidate.path.startsWith(rootCanonical.path + File.separator)) candidate else null
    }
}

class WinDroidApplication : Application() {
    lateinit var container: WinDroidContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = WinDroidContainer(this)
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { container.errorLog.recordCrash(thread.name, throwable) }
            previousHandler?.uncaughtException(thread, throwable)
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        container.ramManager.onSystemTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            container.hardwareMonitor.setForeground(false)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onLowMemory() {
        super.onLowMemory()
        container.ramManager.onSystemTrimMemory(AdaptiveRamManager.TRIM_COMPLETE)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        container.inputBridge.refreshConnectedDevices()
    }
}
