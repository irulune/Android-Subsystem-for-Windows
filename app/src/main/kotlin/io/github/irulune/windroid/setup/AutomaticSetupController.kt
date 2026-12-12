package io.github.irulune.windroid.setup

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Build
import android.system.Os
import android.system.OsConstants
import io.github.irulune.windroid.core.deps.InstallOptions
import io.github.irulune.windroid.core.deps.SetupManager
import io.github.irulune.windroid.core.deps.SetupState
import io.github.irulune.windroid.core.deps.UpdateStatus
import io.github.irulune.windroid.core.deps.registry.DependencyRegistry
import io.github.irulune.windroid.core.deps.resolve.DeviceFacts
import io.github.irulune.windroid.core.deps.resolve.GpuKind
import io.github.irulune.windroid.core.deps.resolve.SetupPlan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The app's handle on automatic setup. The work runs in a process-wide scope, so leaving the screen
 * does not stop it, and a foreground service keeps the process alive while it downloads.
 */
class AutomaticSetupController(
    private val application: Application,
    private val manager: SetupManager,
    val registry: DependencyRegistry,
    private val facts: () -> DeviceFacts?,
    private val scope: CoroutineScope,
) {
    val state: StateFlow<SetupState> = manager.state

    private val mutablePlan = MutableStateFlow<SetupPlan?>(null)
    val plan: StateFlow<SetupPlan?> = mutablePlan.asStateFlow()

    private var job: Job? = null

    val isBusy: Boolean get() = job?.isActive == true

    /** Checks the signed package lists and works out what would be installed. Downloads nothing large. */
    fun scan() {
        if (isBusy) return
        val device = facts() ?: basicFacts()
        job = scope.launch {
            try {
                mutablePlan.value = manager.prepare(device)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutablePlan.value = null // the manager has already published the failure
            }
        }
    }

    fun install(options: InstallOptions) {
        val current = mutablePlan.value ?: return
        if (isBusy) return
        SetupService.start(application)
        job = scope.launch {
            try {
                manager.install(current, options)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // published as a failed state
            }
        }
    }

    fun cancel() {
        job?.cancel()
    }

    fun reset() {
        if (isBusy) return
        manager.reset()
        mutablePlan.value = null
    }

    fun updateStatus(plan: SetupPlan): UpdateStatus = manager.updateStatus(plan)

    /** Used only if the hardware monitor has not produced a profile yet. */
    private fun basicFacts(): DeviceFacts {
        val memory = ActivityManager.MemoryInfo()
        (application.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(memory)
        return DeviceFacts(
            androidSdk = Build.VERSION.SDK_INT,
            appTargetSdk = application.applicationInfo.targetSdkVersion,
            abis = Build.SUPPORTED_ABIS.toList(),
            pageSizeBytes = Os.sysconf(OsConstants._SC_PAGESIZE),
            totalRamBytes = memory.totalMem,
            freeStorageBytes = application.filesDir.usableSpace,
            gpu = GpuKind.UNKNOWN,
        )
    }
}
