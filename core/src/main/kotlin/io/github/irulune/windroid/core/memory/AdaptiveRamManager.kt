package io.github.irulune.windroid.core.memory

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ResourceProfile(val label: String, val summary: String) {
    BATTERY_SAVER(
        "Battery Saver",
        "Lower background activity, conservative cache limits, and slower polling.",
    ),
    BALANCED(
        "Balanced",
        "Recommended default: expands useful caches only when runtime headroom is healthy.",
    ),
    PERFORMANCE(
        "Performance",
        "Allows larger shader/translation caches while memory and thermal headroom permit.",
    ),
}

enum class MemoryPressureLevel(val label: String, val severityOrder: Int) {
    NORMAL("Normal", 0),
    ELEVATED("Elevated", 1),
    MODERATE("Moderate", 2),
    HIGH("High", 3),
    CRITICAL("Critical", 4),
}

/**
 * Snapshot populated from real Android APIs (ActivityManager.MemoryInfo, Debug.MemoryInfo,
 * ComponentCallbacks2 trim level, and /proc/<pid>/status when accessible). Never fabricated.
 */
data class MemorySnapshot(
    val totalSystemRamBytes: Long,
    val availableSystemRamBytes: Long,
    val lowMemoryThresholdBytes: Long,
    val systemLowMemory: Boolean,
    val appPssBytes: Long,
    val runtimeRssBytes: Long? = null,
    val trimLevel: Int = 0,
    val isAppForeground: Boolean = true,
    val timestampMillis: Long = System.currentTimeMillis(),
) {
    val usedSystemRamBytes: Long
        get() = (totalSystemRamBytes - availableSystemRamBytes).coerceAtLeast(0L)

    val winDroidTotalBytes: Long
        get() = (appPssBytes + (runtimeRssBytes ?: 0L)).coerceAtLeast(0L)
}

/** Thermometer-style summary of current RAM pressure and whether more cache headroom helps. */
data class ThermometerReading(
    val temperatureFraction: Float,
    val pressure: MemoryPressureLevel,
    val headroomBytes: Long,
    val winDroidShareFraction: Float,
    val canBeneficiallyExpandCache: Boolean,
    val statusText: String,
)

data class AdaptiveResourceDecision(
    val profile: ResourceProfile,
    val pressure: MemoryPressureLevel,
    val recommendedCacheBudgetMb: Int,
    val translationCacheBudgetMb: Int,
    val monitoringIntervalMs: Long,
    val shouldTrimCaches: Boolean,
    val shouldPauseBackgroundWork: Boolean,
    val protectForegroundRuntime: Boolean,
    val lowMemoryRecoveryActive: Boolean,
    val rationale: String,
)

data class AdaptiveRamState(
    val profile: ResourceProfile = ResourceProfile.BALANCED,
    val snapshot: MemorySnapshot? = null,
    val thermometer: ThermometerReading? = null,
    val decision: AdaptiveResourceDecision = AdaptiveRamManager.defaultDecision(ResourceProfile.BALANCED),
    val lastTrimEventMillis: Long? = null,
    val trimCount: Int = 0,
)

/**
 * Adaptive thermometer-like RAM manager designed around 6 GB ARM64 Android targets.
 *
 * Rules:
 * - Never allocates artificial memory or blindly reserves all free RAM.
 * - Expands useful cache ceilings only when an active workload benefits and headroom is safe.
 * - Releases caches and throttles background work immediately under pressure or Android trim callbacks.
 */
class AdaptiveRamManager(
    initialProfile: ResourceProfile = ResourceProfile.BALANCED,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val mutableState = MutableStateFlow(
        AdaptiveRamState(
            profile = initialProfile,
            decision = defaultDecision(initialProfile),
        ),
    )
    val state: StateFlow<AdaptiveRamState> = mutableState.asStateFlow()

    private val trimListeners = LinkedHashMap<String, (MemoryPressureLevel) -> Unit>()
    private var activeRuntime = false

    @Synchronized
    fun registerCacheTrimmer(key: String, onTrim: (MemoryPressureLevel) -> Unit) {
        trimListeners[key] = onTrim
    }

    @Synchronized
    fun unregisterCacheTrimmer(key: String) {
        trimListeners.remove(key)
    }

    @Synchronized
    fun setProfile(profile: ResourceProfile) {
        val current = mutableState.value
        if (current.profile == profile && current.snapshot == null) return
        val updated = evaluate(profile, current.snapshot, activeRuntime)
        mutableState.value = updated.copy(
            lastTrimEventMillis = current.lastTrimEventMillis,
            trimCount = current.trimCount,
        )
    }

    @Synchronized
    fun setRuntimeActive(active: Boolean) {
        if (activeRuntime == active) return
        activeRuntime = active
        val current = mutableState.value
        val updated = evaluate(current.profile, current.snapshot, activeRuntime)
        mutableState.value = updated.copy(
            lastTrimEventMillis = current.lastTrimEventMillis,
            trimCount = current.trimCount,
        )
    }

    @Synchronized
    fun updateSnapshot(snapshot: MemorySnapshot): AdaptiveRamState {
        val prev = mutableState.value
        val evaluated = evaluate(prev.profile, snapshot, activeRuntime)
        val trimmed = maybeInvokeTrimmers(evaluated.decision)
        val result = evaluated.copy(
            lastTrimEventMillis = if (trimmed) clock() else prev.lastTrimEventMillis,
            trimCount = prev.trimCount + if (trimmed) 1 else 0,
        )
        mutableState.value = result
        return result
    }

    /** Called directly from Android ComponentCallbacks2.onTrimMemory / onLowMemory. */
    @Synchronized
    fun onSystemTrimMemory(trimLevel: Int): AdaptiveRamState {
        val prev = mutableState.value
        val baseSnapshot = prev.snapshot ?: MemorySnapshot(
            totalSystemRamBytes = DEFAULT_TARGET_RAM_BYTES,
            availableSystemRamBytes = 512L * MIB,
            lowMemoryThresholdBytes = 384L * MIB,
            systemLowMemory = trimLevel >= TRIM_COMPLETE,
            appPssBytes = 0L,
            trimLevel = trimLevel,
            isAppForeground = trimLevel < TRIM_UI_HIDDEN,
            timestampMillis = clock(),
        )
        val updatedSnapshot = baseSnapshot.copy(
            trimLevel = trimLevel,
            systemLowMemory = baseSnapshot.systemLowMemory || trimLevel >= TRIM_COMPLETE,
            isAppForeground = if (trimLevel >= TRIM_UI_HIDDEN) false else baseSnapshot.isAppForeground,
            timestampMillis = clock(),
        )
        return updateSnapshot(updatedSnapshot)
    }

    private fun maybeInvokeTrimmers(decision: AdaptiveResourceDecision): Boolean {
        if (!decision.shouldTrimCaches) return false
        for (listener in trimListeners.values.toList()) {
            runCatching { listener(decision.pressure) }
        }
        return true
    }

    private fun evaluate(
        profile: ResourceProfile,
        snapshot: MemorySnapshot?,
        hasActiveRuntime: Boolean,
    ): AdaptiveRamState {
        if (snapshot == null) {
            return AdaptiveRamState(
                profile = profile,
                snapshot = null,
                thermometer = null,
                decision = defaultDecision(profile),
            )
        }

        val total = snapshot.totalSystemRamBytes.coerceAtLeast(1L)
        val available = snapshot.availableSystemRamBytes.coerceAtLeast(0L)
        val usedFraction = (snapshot.usedSystemRamBytes.toFloat() / total.toFloat()).coerceIn(0f, 1f)
        val winDroidShare = (snapshot.winDroidTotalBytes.toFloat() / total.toFloat()).coerceIn(0f, 1f)

        val pressure = classifyPressure(snapshot, usedFraction)
        val canExpand = pressure == MemoryPressureLevel.NORMAL &&
            snapshot.isAppForeground &&
            hasActiveRuntime &&
            profile != ResourceProfile.BATTERY_SAVER &&
            winDroidShare < 0.25f &&
            available >= 1_536L * MIB

        val statusText = when {
            pressure == MemoryPressureLevel.CRITICAL ->
                "Critical RAM pressure: emergency cache release and background pause active."
            pressure == MemoryPressureLevel.HIGH ->
                "High RAM pressure: shrinking caches to avoid Android low-memory kill."
            pressure == MemoryPressureLevel.MODERATE ->
                "Moderate RAM pressure: trimming optional caches and reducing polling."
            pressure == MemoryPressureLevel.ELEVATED ->
                "Elevated RAM usage: holding steady caches while protecting Android headroom."
            canExpand ->
                "Cool & healthy headroom (${available / MIB} MiB free): expanded useful runtime cache budget."
            !hasActiveRuntime ->
                "Cool (${available / MIB} MiB free): idle UI needs minimal RAM; leaving memory free for Android."
            else ->
                "Healthy RAM balance (${available / MIB} MiB free)."
        }

        val thermometer = ThermometerReading(
            temperatureFraction = computeThermometerLevel(usedFraction, pressure),
            pressure = pressure,
            headroomBytes = (available - snapshot.lowMemoryThresholdBytes).coerceAtLeast(0L),
            winDroidShareFraction = winDroidShare,
            canBeneficiallyExpandCache = canExpand,
            statusText = statusText,
        )

        val decision = decide(profile, snapshot, pressure, canExpand, hasActiveRuntime)
        return AdaptiveRamState(
            profile = profile,
            snapshot = snapshot,
            thermometer = thermometer,
            decision = decision,
        )
    }

    private fun classifyPressure(snapshot: MemorySnapshot, usedFraction: Float): MemoryPressureLevel {
        val avail = snapshot.availableSystemRamBytes
        val lowThresh = snapshot.lowMemoryThresholdBytes.coerceAtLeast(256L * MIB)
        return when {
            snapshot.systemLowMemory ||
                avail <= lowThresh ||
                snapshot.trimLevel >= TRIM_COMPLETE ||
                avail < 300L * MIB -> MemoryPressureLevel.CRITICAL

            snapshot.trimLevel >= TRIM_MODERATE ||
                avail < 550L * MIB ||
                usedFraction >= 0.90f -> MemoryPressureLevel.HIGH

            snapshot.trimLevel >= TRIM_BACKGROUND ||
                snapshot.trimLevel == TRIM_RUNNING_CRITICAL ||
                avail < 900L * MIB ||
                usedFraction >= 0.82f -> MemoryPressureLevel.MODERATE

            snapshot.trimLevel >= TRIM_RUNNING_MODERATE ||
                avail < 1_400L * MIB ||
                usedFraction >= 0.72f -> MemoryPressureLevel.ELEVATED

            else -> MemoryPressureLevel.NORMAL
        }
    }

    private fun computeThermometerLevel(usedFraction: Float, pressure: MemoryPressureLevel): Float {
        val pressureFloor = when (pressure) {
            MemoryPressureLevel.NORMAL -> 0.0f
            MemoryPressureLevel.ELEVATED -> 0.55f
            MemoryPressureLevel.MODERATE -> 0.72f
            MemoryPressureLevel.HIGH -> 0.85f
            MemoryPressureLevel.CRITICAL -> 0.95f
        }
        return maxOf(usedFraction, pressureFloor).coerceIn(0f, 1f)
    }

    private fun decide(
        profile: ResourceProfile,
        snapshot: MemorySnapshot,
        pressure: MemoryPressureLevel,
        canExpand: Boolean,
        hasActiveRuntime: Boolean,
    ): AdaptiveResourceDecision {
        val isLarge6GbPlus = snapshot.totalSystemRamBytes >= 5_400L * MIB
        val cacheBudgetMb = when (pressure) {
            MemoryPressureLevel.CRITICAL -> 0
            MemoryPressureLevel.HIGH -> 16
            MemoryPressureLevel.MODERATE -> when (profile) {
                ResourceProfile.BATTERY_SAVER -> 16
                ResourceProfile.BALANCED -> 32
                ResourceProfile.PERFORMANCE -> 48
            }
            MemoryPressureLevel.ELEVATED -> when (profile) {
                ResourceProfile.BATTERY_SAVER -> 24
                ResourceProfile.BALANCED -> 64
                ResourceProfile.PERFORMANCE -> 96
            }
            MemoryPressureLevel.NORMAL -> when (profile) {
                ResourceProfile.BATTERY_SAVER -> if (hasActiveRuntime) 48 else 24
                ResourceProfile.BALANCED -> when {
                    !hasActiveRuntime -> 32
                    canExpand && isLarge6GbPlus -> 160
                    else -> 96
                }
                ResourceProfile.PERFORMANCE -> when {
                    !hasActiveRuntime -> 48
                    canExpand && isLarge6GbPlus -> 256
                    else -> 128
                }
            }
        }

        val translationBudgetMb = if (hasActiveRuntime) (cacheBudgetMb * 2 / 3).coerceAtLeast(0) else 0
        val intervalMs = when {
            !snapshot.isAppForeground -> 15_000L
            profile == ResourceProfile.BATTERY_SAVER -> 10_000L
            pressure >= MemoryPressureLevel.HIGH -> 2_000L
            profile == ResourceProfile.PERFORMANCE -> 2_500L
            else -> 4_000L
        }

        val shouldTrim = pressure >= MemoryPressureLevel.MODERATE || snapshot.trimLevel >= TRIM_RUNNING_LOW
        val shouldPauseBg = !snapshot.isAppForeground ||
            pressure >= MemoryPressureLevel.HIGH ||
            (profile == ResourceProfile.BATTERY_SAVER && pressure >= MemoryPressureLevel.MODERATE)

        val rationale = buildString {
            append("${profile.label} / ${pressure.label}: ")
            if (!hasActiveRuntime) {
                append("no runtime session active, keeping cache ceiling low (${cacheBudgetMb} MiB).")
            } else if (canExpand) {
                append("runtime active with healthy RAM headroom, allowing up to ${cacheBudgetMb} MiB cache.")
            } else if (shouldTrim) {
                append("releasing caches (cap ${cacheBudgetMb} MiB) and reducing background work.")
            } else {
                append("holding ${cacheBudgetMb} MiB cache budget.")
            }
        }

        return AdaptiveResourceDecision(
            profile = profile,
            pressure = pressure,
            recommendedCacheBudgetMb = cacheBudgetMb,
            translationCacheBudgetMb = translationBudgetMb,
            monitoringIntervalMs = intervalMs,
            shouldTrimCaches = shouldTrim,
            shouldPauseBackgroundWork = shouldPauseBg,
            protectForegroundRuntime = hasActiveRuntime && snapshot.isAppForeground,
            lowMemoryRecoveryActive = pressure == MemoryPressureLevel.CRITICAL,
            rationale = rationale,
        )
    }

    companion object {
        const val MIB = 1024L * 1024L
        private const val DEFAULT_TARGET_RAM_BYTES = 6L * 1024L * MIB

        // Mirror standard Android ComponentCallbacks2 integer constants without Android dependency in :core.
        const val TRIM_RUNNING_MODERATE = 5
        const val TRIM_RUNNING_LOW = 10
        const val TRIM_RUNNING_CRITICAL = 15
        const val TRIM_UI_HIDDEN = 20
        const val TRIM_BACKGROUND = 40
        const val TRIM_MODERATE = 60
        const val TRIM_COMPLETE = 80

        fun defaultDecision(profile: ResourceProfile): AdaptiveResourceDecision {
            val budget = when (profile) {
                ResourceProfile.BATTERY_SAVER -> 32
                ResourceProfile.BALANCED -> 64
                ResourceProfile.PERFORMANCE -> 96
            }
            val interval = when (profile) {
                ResourceProfile.BATTERY_SAVER -> 10_000L
                ResourceProfile.BALANCED -> 4_000L
                ResourceProfile.PERFORMANCE -> 2_500L
            }
            return AdaptiveResourceDecision(
                profile = profile,
                pressure = MemoryPressureLevel.NORMAL,
                recommendedCacheBudgetMb = budget,
                translationCacheBudgetMb = 0,
                monitoringIntervalMs = interval,
                shouldTrimCaches = false,
                shouldPauseBackgroundWork = false,
                protectForegroundRuntime = false,
                lowMemoryRecoveryActive = false,
                rationale = "${profile.label}: awaiting live memory telemetry.",
            )
        }
    }
}
