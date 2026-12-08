package de.offscribe.core.security

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppLockTest {
    @Test
    fun coldStartIsLockedOnlyWhenEnabled() {
        assertTrue(AppLock(true, AppLockDelay.ONE_MINUTE).locked)
        assertFalse(AppLock(false, AppLockDelay.ONE_MINUTE).locked)
    }

    @Test
    fun locksAfterTheDelay() {
        val lock = unlocked(AppLockDelay.ONE_MINUTE)
        lock.onBackground(1_000)
        assertFalse(lock.onForeground(60_999))
        lock.onBackground(100_000)
        assertTrue(lock.onForeground(160_000))
    }

    @Test
    fun immediatelyLocksOnAnyReturn() {
        val lock = unlocked(AppLockDelay.IMMEDIATELY)
        lock.onBackground(5)
        assertTrue(lock.onForeground(5))
    }

    @Test
    fun clockGoingBackwardsLocks() {
        val lock = unlocked(AppLockDelay.FIVE_MINUTES)
        lock.onBackground(1_000_000)
        assertTrue(lock.onForeground(10))
    }

    @Test
    fun theUnlockDialogItselfDoesNotLockAgain() {
        val lock = AppLock(true, AppLockDelay.IMMEDIATELY)
        lock.authenticationStarted()
        lock.onBackground(0) // device-code screen covers the app
        lock.onForeground(10_000)
        lock.authenticationFinished(success = true)
        assertFalse(lock.locked)
        assertFalse(lock.onForeground(20_000))
    }

    @Test
    fun failedUnlockStaysLocked() {
        val lock = AppLock(true, AppLockDelay.ONE_MINUTE)
        lock.authenticationStarted()
        lock.authenticationFinished(success = false)
        assertTrue(lock.locked)
        assertFalse(lock.authenticating)
    }

    @Test
    fun foregroundWithoutBackgroundKeepsState() {
        val lock = unlocked(AppLockDelay.IMMEDIATELY)
        assertFalse(lock.onForeground(1_000))
    }

    @Test
    fun disabledNeverLocks() {
        val lock = AppLock(false, AppLockDelay.IMMEDIATELY)
        lock.onBackground(0)
        assertFalse(lock.onForeground(1_000_000))
        lock.enable(AppLockDelay.IMMEDIATELY)
        assertFalse(lock.locked) // enabling does not lock the screen the user is on
        lock.onBackground(2_000_000)
        assertTrue(lock.onForeground(2_000_001))
        lock.disable()
        assertFalse(lock.locked)
    }

    @Test
    fun delayCodesRoundTrip() {
        for (d in AppLockDelay.entries) assertEquals(d, AppLockDelay.fromCode(d.code))
        assertEquals(AppLockDelay.DEFAULT, AppLockDelay.fromCode(null))
        assertEquals(AppLockDelay.DEFAULT, AppLockDelay.fromCode("unbekannt"))
    }

    private fun unlocked(delay: AppLockDelay) = AppLock(true, delay).also {
        it.authenticationStarted()
        it.authenticationFinished(true)
    }
}
