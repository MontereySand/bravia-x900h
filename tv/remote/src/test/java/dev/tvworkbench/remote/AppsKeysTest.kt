package dev.tvworkbench.remote

import dev.tvworkbench.remote.AppsKeys.Route.CANCELED_RELEASE
import dev.tvworkbench.remote.AppsKeys.Route.CONSUME
import dev.tvworkbench.remote.AppsKeys.Route.PASS
import dev.tvworkbench.remote.AppsKeys.Route.RELAY
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppsKeysTest {
    @Test fun aHeldAppsKeyRelaysOneDownAndOneMatchingUp() {
        val keys = AppsKeys()
        assertEquals(RELAY, keys.down(1, 10, initial = true, eligible = true))
        assertEquals(CONSUME, keys.down(1, 10, initial = true, eligible = true))
        assertEquals(CONSUME, keys.down(1, 10, initial = false, eligible = true))
        assertEquals(PASS, keys.up(2, 10))
        assertEquals(PASS, keys.up(1, 9))
        assertTrue(keys.pending)
        assertEquals(RELAY, keys.up(1, 10))
        assertFalse(keys.pending)
        assertEquals(PASS, keys.up(1, 10))
    }

    @Test fun losingTheGameWindowCancelsReleaseEvenIfItReturns() {
        val keys = AppsKeys()
        assertEquals(RELAY, keys.down(1, 10, initial = true, eligible = true))
        keys.cancelRelay()
        assertTrue(keys.pending)
        assertEquals(CONSUME, keys.down(1, 10, initial = false, eligible = false))
        assertEquals(CONSUME, keys.down(1, 10, initial = false, eligible = true))
        assertEquals(CANCELED_RELEASE, keys.up(1, 10))
        assertFalse(keys.pending)
        assertEquals(RELAY, keys.down(1, 11, initial = true, eligible = true))
        assertEquals(RELAY, keys.up(1, 11))
    }

    @Test fun aPressThatStartedElsewhereNeverGetsStolenMidHold() {
        val keys = AppsKeys()
        assertEquals(PASS, keys.down(1, 10, initial = true, eligible = false))
        assertEquals(PASS, keys.down(1, 10, initial = false, eligible = true))
        assertEquals(PASS, keys.up(1, 10))
        assertFalse(keys.pending)
    }

    @Test fun disconnectAndFreshPressesDoNotKeepOldKeysCaptured() {
        val keys = AppsKeys()
        assertEquals(RELAY, keys.down(1, 10, initial = true, eligible = true))
        assertEquals(RELAY, keys.down(2, 10, initial = true, eligible = true))
        assertTrue(keys.removeDevice(1))
        assertEquals(PASS, keys.up(1, 10))
        assertTrue(keys.pending)
        assertEquals(PASS, keys.down(2, 20, initial = true, eligible = false))
        assertFalse(keys.pending)
        assertEquals(PASS, keys.up(2, 20))
    }
}
