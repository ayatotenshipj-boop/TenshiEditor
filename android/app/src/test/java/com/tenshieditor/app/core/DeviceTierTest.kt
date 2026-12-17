package com.tenshieditor.app.core

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceTierTest {

    @Test
    fun classifyDeviceTier_maps_low_mid_high_thresholds() {
        assertEquals(DeviceTier.LOW, classifyDeviceTier(totalRamMb = 3_072L, cpuCores = 8))
        assertEquals(DeviceTier.LOW, classifyDeviceTier(totalRamMb = 8_192L, cpuCores = 4))
        assertEquals(DeviceTier.MID, classifyDeviceTier(totalRamMb = 6_144L, cpuCores = 8))
        assertEquals(DeviceTier.HIGH, classifyDeviceTier(totalRamMb = 12_288L, cpuCores = 8))
    }
}
