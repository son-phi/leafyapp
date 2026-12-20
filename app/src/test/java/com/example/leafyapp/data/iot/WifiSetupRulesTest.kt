package com.example.leafyapp.data.iot

import com.example.leafyapp.data.iot.WifiSetupRules.Network
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class WifiSetupRulesTest {
    @Test fun popNeedsEightChars() {
        assertNotNull(WifiSetupRules.popError(""))
        assertNotNull(WifiSetupRules.popError("ABC1234"))
        assertNull(WifiSetupRules.popError("ABCD2345"))
    }

    @Test fun ssidLimitIsBytes() {
        assertNotNull(WifiSetupRules.ssidError(" "))
        assertNull(WifiSetupRules.ssidError("a".repeat(32)))
        assertNotNull(WifiSetupRules.ssidError("a".repeat(33)))
        // 11 Vietnamese letters of 3 bytes each = 33 bytes.
        assertNotNull(WifiSetupRules.ssidError("ệ".repeat(11)))
    }

    @Test fun passwordRules() {
        assertNull(WifiSetupRules.passwordError("", open = true))
        assertNotNull(WifiSetupRules.passwordError("", open = false))
        assertNotNull(WifiSetupRules.passwordError("1234567", open = false))
        assertNull(WifiSetupRules.passwordError("12345678", open = false))
        assertNull(WifiSetupRules.passwordError("x".repeat(63), open = false))
        assertNotNull(WifiSetupRules.passwordError("x".repeat(64), open = false))
    }

    @Test fun networksDedupedStrongestFirst() {
        val result = WifiSetupRules.networks(listOf(
            Network("home", -80, false), Network("", -30, true),
            Network("cafe", -50, true), Network("home", -55, false)))
        assertEquals(listOf("home" to -55, "cafe" to -50).sortedByDescending { it.second },
            result.map { it.ssid to it.rssi })
    }
}
