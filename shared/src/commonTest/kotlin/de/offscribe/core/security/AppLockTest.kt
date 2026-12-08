package de.offscribe.core.security

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppLockTest {
    @Test
    fun coldStartIsLockedWhenActive() {
        assertTrue(AppLock(enabled = true, deviceSecure = true).locked)
        assertFalse(AppLock(enabled = false, deviceSecure = true).locked)
        // No screen lock on the device: nothing could unlock it.
        assertFalse(AppLock(enabled = true, deviceSecure = false).locked)
    }

    @Test
    fun locksAfterBackgroundAndUnlocksAfterPrompt() {
        val lock = AppLock(enabled = true, deviceSecure = true)
        lock.unlocked()
        assertFalse(lock.locked)
        lock.onBackground(1_000)
        assertFalse(lock.locked, "locks on return, not while away")
        lock.onForeground(1_001)
        assertTrue(lock.locked)
        lock.unlocked()
        assertFalse(lock.locked)
    }

    @Test
    fun foregroundWithoutBackgroundDoesNothing() {
        val lock = AppLock(enabled = true, deviceSecure = true)
        lock.unlocked()
        lock.onForeground(5_000)
        assertFalse(lock.locked)
    }

    @Test
    fun delayKeepsShortTripsUnlocked() {
        val lock = AppLock(enabled = true, deviceSecure = true, delay = AppLockDelay.ONE_MINUTE)
        lock.unlocked()
        lock.onBackground(0)
        lock.onForeground(59_999)
        assertFalse(lock.locked)
        lock.onBackground(100_000)
        lock.onForeground(160_000)
        assertTrue(lock.locked)
    }

    @Test
    fun fiveMinutes() {
        val lock = AppLock(enabled = true, deviceSecure = true, delay = AppLockDelay.FIVE_MINUTES)
        lock.unlocked()
        lock.onBackground(0)
        lock.onForeground(299_999)
        assertFalse(lock.locked)
        lock.onBackground(400_000)
        lock.onForeground(700_000)
        assertTrue(lock.locked)
    }

    @Test
    fun defaultIsImmediately() {
        assertEquals(AppLockDelay.IMMEDIATELY, AppLock(enabled = true, deviceSecure = true).delay)
        val lock = AppLock(enabled = true, deviceSecure = true)
        lock.unlocked()
        lock.onBackground(0)
        lock.onForeground(0)
        assertTrue(lock.locked, "even zero time away locks")
    }

    @Test
    fun changingTheDelayAppliesToTheCurrentTrip() {
        val lock = AppLock(enabled = true, deviceSecure = true, delay = AppLockDelay.FIVE_MINUTES)
        lock.unlocked()
        lock.onBackground(0)
        lock.changeDelay(AppLockDelay.IMMEDIATELY)
        lock.onForeground(1_000)
        assertTrue(lock.locked)
    }

    @Test
    fun delayCodesRoundTrip() {
        for (delay in AppLockDelay.all) assertEquals(delay, AppLockDelay.fromCode(delay.code))
        assertEquals(listOf("Sofort", "Nach 1 Minute", "Nach 5 Minuten"), AppLockDelay.all.map { it.label })
        assertEquals(AppLockDelay.DEFAULT, AppLockDelay.fromCode(null))
        assertEquals(AppLockDelay.DEFAULT, AppLockDelay.fromCode("10min"))
    }

    @Test
    fun clockGoingBackwardsLocks() {
        val lock = AppLock(enabled = true, deviceSecure = true, delay = AppLockDelay.ONE_MINUTE)
        lock.unlocked()
        lock.onBackground(50_000)
        lock.onForeground(1_000)
        assertTrue(lock.locked)
    }

    @Test
    fun firstBackgroundTimeCounts() {
        val lock = AppLock(enabled = true, deviceSecure = true, delay = AppLockDelay.ONE_MINUTE)
        lock.unlocked()
        lock.onBackground(0)
        lock.onBackground(55_000)
        lock.onForeground(60_000)
        assertTrue(lock.locked)
    }

    @Test
    fun disablingOrLosingTheScreenLockUnlocks() {
        val lock = AppLock(enabled = true, deviceSecure = true)
        lock.changeEnabled(false)
        assertFalse(lock.locked)
        assertFalse(lock.active)

        val other = AppLock(enabled = true, deviceSecure = true)
        other.changeDeviceSecure(false)
        assertFalse(other.locked)
        other.onBackground(0)
        other.onForeground(1)
        assertFalse(other.locked)
    }

    @Test
    fun enablingInsideTheAppAppliesFromNextBackground() {
        val lock = AppLock(enabled = false, deviceSecure = true)
        lock.changeEnabled(true)
        assertFalse(lock.locked)
        assertTrue(lock.active)
        lock.onBackground(0)
        lock.onForeground(1)
        assertTrue(lock.locked)
    }

}
