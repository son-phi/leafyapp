package com.example.leafyapp.data.iot

import org.junit.Assert.*
import org.junit.Test

class IotPickerStatusTest {
    @Test fun stalePumpNeverLooksLikeLiveWatering() {
        val status = IotPickerStatus.describe("REAL", false, true, false, true, true, true, "WATERING")
        assertEquals("Mất kết nối", status.title)
        assertTrue(status.attention)
        assertTrue(status.description.contains("Chưa xác nhận"))
    }
    @Test fun bareBoardExplainsMissingHardware() {
        val status = IotPickerStatus.describe("DISABLED", false, null, false, false, false, false, "DISABLED")
        assertEquals("Chưa lắp phần cứng", status.title)
        assertFalse(status.attention)
    }
    @Test fun activePumpTakesPriorityOverMissingPlant() {
        assertEquals("Đang tưới", IotPickerStatus.describe("REAL", true, true, false, false, true, true, "WATERING").title)
        assertEquals("Cần kiểm tra", IotPickerStatus.describe("REAL", true, true, true, true, true, true, "FAULT").title)
    }
}
