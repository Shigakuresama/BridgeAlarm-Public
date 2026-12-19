package app.bridgealarm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Updating must never change whether alarms open over other apps. */
class AlarmDisplayChoiceTest {
    @Test
    fun anUpdateKeepsTheOnDefaultEarlierVersionsHad() {
        assertEquals(true, AlarmDisplay.settle(stored = null, updated = true, granted = true))
    }

    @Test
    fun anUpdateWithoutAndroidAccessStaysUndecided() {
        assertNull(AlarmDisplay.settle(stored = null, updated = true, granted = false))
    }

    @Test
    fun aFreshInstallStaysUndecidedUntilChosen() {
        assertNull(AlarmDisplay.settle(stored = null, updated = false, granted = true))
    }

    @Test
    fun aStoredChoiceAlwaysWins() {
        assertEquals(false, AlarmDisplay.settle(stored = false, updated = true, granted = true))
        assertEquals(true, AlarmDisplay.settle(stored = true, updated = false, granted = false))
    }
}
