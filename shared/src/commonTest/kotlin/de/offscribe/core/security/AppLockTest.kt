package de.offscribe.core.security

import kotlin.test.Test
import kotlin.test.assertFailsWith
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
    fun graceKeepsShortTripsUnlocked() {
        val lock = AppLock(enabled = true, deviceSecure = true, graceMillis = 10_000)
        lock.unlocked()
        lock.onBackground(0)
        lock.onForeground(9_999)
        assertFalse(lock.locked)
        lock.onBackground(20_000)
        lock.onForeground(30_000)
        assertTrue(lock.locked)
    }

    @Test
    fun clockGoingBackwardsLocks() {
        val lock = AppLock(enabled = true, deviceSecure = true, graceMillis = 10_000)
        lock.unlocked()
        lock.onBackground(50_000)
        lock.onForeground(1_000)
        assertTrue(lock.locked)
    }

    @Test
    fun firstBackgroundTimeCounts() {
        val lock = AppLock(enabled = true, deviceSecure = true, graceMillis = 10_000)
        lock.unlocked()
        lock.onBackground(0)
        lock.onBackground(9_000)
        lock.onForeground(10_000)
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

    @Test
    fun rejectsNegativeGrace() {
        assertFailsWith<IllegalArgumentException> { AppLock(enabled = true, deviceSecure = true, graceMillis = -1) }
    }
}
