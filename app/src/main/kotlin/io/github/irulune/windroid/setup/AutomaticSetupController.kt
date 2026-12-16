package io.github.irulune.windroid.setup

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Build
import android.system.Os
import android.system.OsConstants
import io.github.irulune.windroid.core.deps.InstallOptions
import io.github.irulune.windroid.core.deps.PendingSetup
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
 * does not stop it, and a foreground service keeps the process alive while it downloads. If Android
 * kills the process anyway, the unfinished install is kept and can be resumed.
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

    /**
     * Checks the signed package lists and works out what would be installed. Lists checked within the
     * last week are reused (and verified again) unless [refresh] is set. Downloads nothing large.
     */
    fun scan(refresh: Boolean = false) {
        if (isBusy) return
        val device = facts() ?: basicFacts()
        job = scope.launch {
            try {
                mutablePlan.value = manager.prepare(device, refresh)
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
        launchInstall { manager.install(current, options) }
    }

    /** An install that was cut short (for example the app was closed in the background), if any. */
    fun pendingSetup(): PendingSetup? = manager.pending()

    fun resumePending() {
        val saved = manager.pending() ?: return
        if (isBusy) return
        mutablePlan.value = saved.plan
        SetupService.start(application)
        launchInstall { manager.resumePending() }
    }

    /** Called when Android restarts the service after the process was killed in the middle of a setup. */
    fun resumeAfterKill() {
        if (isBusy || !manager.canAutoResume()) return
        manager.pending()?.let { mutablePlan.value = it.plan }
        launchInstall { manager.resumePending() }
    }

    fun discardPending() {
        manager.discardPending()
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

    private fun launchInstall(block: suspend () -> Unit) {
        job = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // published as a failed state
            }
        }
    }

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
