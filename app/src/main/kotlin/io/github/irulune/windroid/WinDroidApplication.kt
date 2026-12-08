package io.github.irulune.windroid

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.res.Configuration
import io.github.irulune.windroid.core.error.ErrorLog
import io.github.irulune.windroid.core.importing.ExecutableImporter
import io.github.irulune.windroid.core.importing.ImportCoordinator
import io.github.irulune.windroid.core.input.InputDispatcher
import io.github.irulune.windroid.core.library.JsonAppLibrary
import io.github.irulune.windroid.core.memory.AdaptiveRamManager
import io.github.irulune.windroid.core.performance.FpsTracker
import io.github.irulune.windroid.core.performance.PerformanceAdvisor
import io.github.irulune.windroid.core.performance.PerformanceConfig
import io.github.irulune.windroid.core.runtime.ManagedWindowsRuntime
import io.github.irulune.windroid.core.runtime.RuntimeDirectoryLayout
import io.github.irulune.windroid.data.AppPreferencesRepository
import io.github.irulune.windroid.hardware.AndroidHardwareMonitor
import io.github.irulune.windroid.input.AndroidInputBridge
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Application-scoped dependencies wiring :core logic with real Android probes, input, and storage. */
class WinDroidContainer(application: Application) {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val errorLog = ErrorLog(File(application.filesDir, "errors.json"))
    val libraryRoot = File(application.filesDir, "library")
    val library = JsonAppLibrary(
        file = File(libraryRoot, "library.json"),
        onCorrupt = { backup, cause ->
            errorLog.record(
                io.github.irulune.windroid.core.error.WinDroidError.StorageFailure(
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
    val fpsTracker = FpsTracker()

    private val mutablePerformanceConfig = MutableStateFlow(PerformanceConfig())
    val performanceConfig: StateFlow<PerformanceConfig> = mutablePerformanceConfig.asStateFlow()

    val hardwareMonitor = AndroidHardwareMonitor(
        context = application,
        ramManager = ramManager,
        runtimePidProvider = { null },
    )

    val runtime = ManagedWindowsRuntime(
        layout = runtimeLayout,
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

    val inputBridge = AndroidInputBridge(application, inputDispatcher)

    init {
        inputDispatcher.attachSink("runtime", runtime)
        ramManager.registerCacheTrimmer("hardwareMonitor") { hardwareMonitor.trimCaches() }

        appScope.launch(Dispatchers.IO) {
            runtimeLayout.ensureBaseDirectories()
            importer.clearStaging()
            library.load()
            val saved = preferencesRepository.settings.first()
            inputDispatcher.updateSettings { saved.input }
            applyPerformanceConfig(saved.performance)
        }
        appScope.launch {
            runtime.activeSession.collect { session ->
                ramManager.setRuntimeActive(session != null && session.exitCode == null)
            }
        }
        hardwareMonitor.startMonitoring()
        inputBridge.startListening()
    }

    fun applyPerformanceConfig(config: PerformanceConfig) {
        mutablePerformanceConfig.value = config
        ramManager.setProfile(config.resourceProfile)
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
