package com.example.leafyapp.data.iot

import org.junit.Assert.*
import org.junit.Test

class IotPolicyTest {
    @Test fun statusDoesNotClaimReadyOnStaleFaultOrMissingPump() {
        fun status(age: Long = 10, pump: Boolean? = false, fault: Boolean = false,
                   enabled: Boolean = true, synced: Boolean = true, mode: String = "MANUAL") =
            IotPolicy.statusText(true, age, pump, fault, true, synced, false, enabled, mode, "IDLE")
        assertTrue(status().startsWith("Sẵn sàng"))
        assertTrue(status(age = 45001, pump = true).contains("chưa xác nhận bơm đã dừng"))
        assertTrue(status(fault = true, mode = "AUTO").contains("báo lỗi"))
        assertTrue(status(pump = null).contains("Chưa xác định"))
        assertTrue(status(enabled = false).contains("đang khóa"))
        assertTrue(status(synced = false).contains("đồng bộ"))
        assertTrue(status(mode = "AUTO").contains("Chuyển sang thủ công"))
    }
    @Test fun startRequiresFreshAcknowledgedManualState() {
        fun can(age: Long = 1000, applied: Int = 2, phase: String = "IDLE", mode: String = "MANUAL", pending: Boolean = false, pump: Boolean? = false) =
            IotPolicy.canStart(true, age, true, mode, 2, applied, phase, pump, true, pending)
        assertTrue(can())
        assertFalse(can(age = 45001)); assertFalse(can(age = -1)); assertFalse(can(applied = 1))
        assertFalse(can(phase = "COOLDOWN")); assertFalse(can(mode = "AUTO")); assertFalse(can(pending = true))
        assertFalse(can(pump = null)); assertFalse(can(pump = true))
    }
    @Test fun thresholdsRejectMissingEqualUnorderedAndNonFiniteValues() {
        assertTrue(IotPolicy.validThresholds(listOf(25.0, 50.0, 75.0, 85.0)))
        assertFalse(IotPolicy.validThresholds(listOf(25.0, 25.0, 75.0, 85.0)))
        assertFalse(IotPolicy.validThresholds(listOf(Double.NaN, 50.0, 75.0, 85.0)))
        assertFalse(IotPolicy.validThresholds(listOf(25.0, 90.0, 75.0, 85.0)))
    }
    @Test fun timingPreservesHardwareAndHourlyLimits() {
        val good = listOf(5, 10, 15, 15, 60, 60, 5)
        assertTrue(IotPolicy.validTiming(good))
        assertFalse(IotPolicy.validTiming(listOf(5, 10, 16, 15, 60, 60, 5)))
        assertFalse(IotPolicy.validTiming(listOf(5, 10, 15, 30, 60, 20, 5)))
        assertFalse(IotPolicy.validTiming(listOf(5, 9, 15, 15, 60, 60, 5)))
        assertFalse(IotPolicy.validTiming(listOf(5, 10, 4, 15, 60, 60, 5)))
    }
}
