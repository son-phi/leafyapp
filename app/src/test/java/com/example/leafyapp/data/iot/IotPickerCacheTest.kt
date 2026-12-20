package com.example.leafyapp.data.iot

import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class IotPickerCacheTest {
    private val sample = IotPickerCache.Entry("user_a", "PERSONAL:user_a", "{}", "[]", "{}", 0)
    @After fun cleanup() = IotPickerCache.clear()
    @Test fun supportsReopeningAndEmptyGardens() {
        IotPickerCache.save(sample)
        assertEquals(sample, IotPickerCache.read("user_a"))
        assertEquals(sample, IotPickerCache.read("user_a", "PERSONAL:user_a"))
    }
    @Test fun neverReturnsAnotherUsersGarden() {
        IotPickerCache.save(sample)
        assertNull(IotPickerCache.read("user_b"))
        assertNull(IotPickerCache.read("user_a"))
    }
    @Test fun scopeSwitchDoesNotReuseWrongGarden() {
        IotPickerCache.save(sample)
        assertNull(IotPickerCache.read("user_a", "GARDEN:another"))
        assertEquals(sample, IotPickerCache.read("user_a"))
    }
    @Test fun logoutInvalidatesEvenIfSameUserSignsInAgain() {
        IotPickerCache.save(sample)
        IotPickerCache.clear()
        assertNull(IotPickerCache.read("user_a"))
    }
}
