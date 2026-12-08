package io.github.irulune.windroid.core

import io.github.irulune.windroid.core.memory.AdaptiveRamManager
import io.github.irulune.windroid.core.memory.MemoryPressureLevel
import io.github.irulune.windroid.core.memory.MemorySnapshot
import io.github.irulune.windroid.core.memory.ResourceProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveRamManagerTest {
    private val mib = AdaptiveRamManager.MIB
    private val total6Gb = 5_800L * mib

    private fun snapshot(
        availableMb: Long,
        appPssMb: Long = 120L,
        runtimeRssMb: Long? = null,
        lowMemory: Boolean = false,
        trimLevel: Int = 0,
        foreground: Boolean = true,
    ) = MemorySnapshot(
        totalSystemRamBytes = total6Gb,
        availableSystemRamBytes = availableMb * mib,
        lowMemoryThresholdBytes = 256L * mib,
        systemLowMemory = lowMemory,
        appPssBytes = appPssMb * mib,
        runtimeRssBytes = runtimeRssMb?.let { it * mib },
        trimLevel = trimLevel,
        isAppForeground = foreground,
        timestampMillis = 1_000L,
    )

    @Test fun doesNotExpandCachesWhenNoRuntimeIsActive() {
        val manager = AdaptiveRamManager(ResourceProfile.BALANCED, clock = { 1_000L })
        val state = manager.updateSnapshot(snapshot(availableMb = 2_600L))
        assertEquals(MemoryPressureLevel.NORMAL, state.thermometer!!.pressure)
        assertFalse(state.thermometer!!.canBeneficiallyExpandCache)
        assertEquals(32, state.decision.recommendedCacheBudgetMb)
        assertEquals(0, state.decision.translationCacheBudgetMb)
    }

    @Test fun expandsUsefulCacheWhenRuntimeIsActiveAndHeadroomIsHealthy() {
        val manager = AdaptiveRamManager(ResourceProfile.BALANCED, clock = { 1_000L })
        manager.setRuntimeActive(true)
        val state = manager.updateSnapshot(snapshot(availableMb = 2_400L, appPssMb = 140L, runtimeRssMb = 350L))
        assertEquals(MemoryPressureLevel.NORMAL, state.thermometer!!.pressure)
        assertTrue(state.thermometer!!.canBeneficiallyExpandCache)
        assertEquals(160, state.decision.recommendedCacheBudgetMb)
        assertTrue(state.decision.translationCacheBudgetMb > 0)
        assertFalse(state.decision.shouldTrimCaches)
    }

    @Test fun trimsCachesAndPausesBackgroundWorkUnderHighPressure() {
        val manager = AdaptiveRamManager(ResourceProfile.PERFORMANCE, clock = { 5_000L })
        manager.setRuntimeActive(true)
        var trimmedLevel: MemoryPressureLevel? = null
        manager.registerCacheTrimmer("test") { trimmedLevel = it }

        val state = manager.updateSnapshot(snapshot(availableMb = 450L, appPssMb = 200L, runtimeRssMb = 900L))
        assertEquals(MemoryPressureLevel.HIGH, state.thermometer!!.pressure)
        assertTrue(state.decision.shouldTrimCaches)
        assertTrue(state.decision.shouldPauseBackgroundWork)
        assertEquals(16, state.decision.recommendedCacheBudgetMb)
        assertEquals(MemoryPressureLevel.HIGH, trimmedLevel)
        assertEquals(1, state.trimCount)
    }

    @Test fun systemLowMemoryTrimTriggersCriticalRecovery() {
        val manager = AdaptiveRamManager(ResourceProfile.BALANCED, clock = { 9_000L })
        manager.setRuntimeActive(true)
        var trimmed = 0
        manager.registerCacheTrimmer("cache") { trimmed++ }

        val state = manager.onSystemTrimMemory(AdaptiveRamManager.TRIM_COMPLETE)
        assertEquals(MemoryPressureLevel.CRITICAL, state.decision.pressure)
        assertTrue(state.decision.lowMemoryRecoveryActive)
        assertEquals(0, state.decision.recommendedCacheBudgetMb)
        assertEquals(1, trimmed)
    }

    @Test fun batterySaverStaysConservativeEvenWithHighAvailableRam() {
        val manager = AdaptiveRamManager(ResourceProfile.BATTERY_SAVER, clock = { 1_000L })
        manager.setRuntimeActive(true)
        val state = manager.updateSnapshot(snapshot(availableMb = 3_000L, runtimeRssMb = 200L))
        assertFalse(state.thermometer!!.canBeneficiallyExpandCache)
        assertTrue(state.decision.recommendedCacheBudgetMb <= 48)
        assertEquals(10_000L, state.decision.monitoringIntervalMs)
    }
}
