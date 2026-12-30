package dev.tvworkbench.remote

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WakePolicyTest {
    private val youtube = "com.google.android.youtube.tv"
    private val netflix = "com.netflix.ninja"
    private val player = "player.Main"

    private fun sleeping(pkg: String = youtube, source: String = player) = WakePolicy().apply {
        window(pkg, source, eligible = true)
        screenOff(1_000)
    }

    private fun waking() = sleeping().apply { assertTrue(screenOn(901_000, 5_000)) }

    @Test fun fifteenMinutesOfStandbyNotTimeInTheApp() {
        val policy = WakePolicy()
        policy.window(youtube, player, eligible = true)
        assertFalse(policy.screenOn(10_000_000, 8_000))
        policy.screenOff(10_000_000)
        assertFalse(policy.screenOn(10_899_999, 9_000))
        policy.window(youtube, player, eligible = true)
        assertFalse(policy.takeHomeRequest())
        policy.screenOff(11_000_000)
        assertTrue(policy.screenOn(11_900_000, 10_000))
        policy.window(youtube, player, eligible = true)
        assertTrue(policy.takeHomeRequest())
        assertFalse(policy.takeHomeRequest())
    }

    @Test fun overnightAndRepeatedBroadcastsProduceOnlyOneRequest() {
        for ((pkg, activity) in listOf(netflix to "com.netflix.ninja.MainActivity",
            "dev.tvworkbench.game" to "dev.tvworkbench.game.GameActivity", "example.new.tv" to "example.new.Watch")) {
            val policy = sleeping(pkg, activity)
            policy.screenOff(28_799_000)
            assertTrue(policy.screenOn(28_800_000, 8_000))
            assertFalse(policy.screenOn(28_800_500, 8_500))
            policy.window(pkg, activity, eligible = true)
            assertTrue(policy.takeHomeRequest())
            assertFalse(policy.takeHomeRequest())
            assertFalse(policy.screenOn(30_000_000, 9_000))
        }
    }

    @Test fun anUnconfirmedPaneCannotCauseHomeEvenIfTheActivityFollows() {
        val policy = waking()
        policy.window(youtube, "android.widget.FrameLayout", paneChange = true, eligible = false)
        assertFalse(policy.waiting)
        policy.window(youtube, player, eligible = true)
        assertFalse(policy.takeHomeRequest())
    }

    @Test fun protectedDestinationsCannotArmOrRestoreACancelledCycle() {
        for (pkg in listOf(null, "android", "com.android.systemui", "com.sony.dtv.tvx",
            "com.google.android.apps.mediashell", "com.sony.dtv.airplayapp", "com.android.tv.settings",
            "com.android.settings", "com.google.android.setupwizard")) {
            val policy = waking()
            policy.window(youtube, player, eligible = true)
            policy.window(pkg, "receiver.Player", eligible = true)
            assertFalse(policy.waiting)
            policy.window(youtube, player, eligible = true)
            assertFalse(policy.takeHomeRequest())
            policy.window(pkg, "receiver.Player", eligible = true)
            policy.screenOff(1_000_000)
            assertFalse(policy.screenOn(2_000_000, 9_000))
        }
    }

    @Test fun unresolvedWindowsAndOtherHomeOrInputHandlersFailClosed() {
        for (pkg in listOf("dev.tvworkbench.home", "other.home", "other.input", "other.dream", "dev.tvworkbench.remote")) {
            val policy = WakePolicy()
            policy.window(pkg, "player.MainActivity", eligible = false)
            policy.screenOff(0)
            assertFalse(policy.screenOn(900_000, 5_000))
        }
        for (source in listOf(null, "", "android.widget.FrameLayout")) {
            val policy = waking()
            policy.window(youtube, source, eligible = true)
            policy.window(youtube, player, eligible = true)
            assertFalse(policy.takeHomeRequest())
        }
        val lostEligibility = waking()
        lostEligibility.window(youtube, player, eligible = false)
        lostEligibility.window(youtube, player, eligible = true)
        assertFalse(lostEligibility.takeHomeRequest())
    }

    @Test fun onlyAFreshWindowDuringTheGuardCanConfirm() {
        val policy = sleeping()
        policy.window(youtube, player, eligible = true)
        assertTrue(policy.screenOn(901_000, 5_000))
        assertFalse(policy.takeHomeRequest())
        policy.window(youtube, player, eligible = true)
        assertFalse(policy.takeHomeRequest())
        for (time in listOf(4_999L, 8_001L)) {
            val stale = waking()
            stale.checkEventTime(time)
            stale.window(youtube, player, eligible = true)
            assertFalse(stale.takeHomeRequest())
        }
        val fresh = waking()
        fresh.checkEventTime(7_999)
        fresh.window(youtube, player, eligible = true)
        assertTrue(fresh.takeHomeRequest())
    }

    @Test fun changingActivityOrDestinationCancelsEvenIfItChangesBack() {
        val policy = sleeping()
        policy.window(netflix, player, eligible = true)
        policy.window(youtube, player, eligible = true)
        assertFalse(policy.screenOn(901_000, 5_000))
        val wake = waking()
        wake.window(youtube, player, eligible = true)
        wake.window(youtube, "player.Cast", eligible = true)
        wake.window(youtube, player, eligible = true)
        assertFalse(wake.takeHomeRequest())
    }

    @Test fun keyCancelsOneWakeButDoesNotForgetTheNextSleep() {
        val policy = waking()
        policy.window(youtube, player, eligible = true)
        policy.cancel()
        assertFalse(policy.takeHomeRequest())
        policy.screenOff(950_000)
        assertTrue(policy.screenOn(1_850_000, 8_000))
        policy.window(youtube, player, eligible = true)
        assertTrue(policy.takeHomeRequest())
    }

    @Test fun secondSleepNeedsItsOwnConfirmation() {
        val policy = waking()
        policy.window(youtube, player, eligible = true)
        policy.screenOff(902_000)
        assertFalse(policy.waiting)
        assertTrue(policy.screenOn(1_802_000, 9_000))
        assertFalse(policy.takeHomeRequest())
    }

    @Test fun disableWhileAsleepAndServiceInterruptForgetAllEvidence() {
        val disabled = sleeping()
        disabled.reset()
        disabled.window(youtube, player, eligible = true)
        assertFalse(disabled.screenOn(901_000, 5_000))
        disabled.screenOff(902_000)
        assertTrue(disabled.screenOn(1_802_000, 9_000))
        val interrupted = waking()
        interrupted.window(youtube, player, eligible = true)
        interrupted.reset()
        assertNull(interrupted.foreground)
        assertNull(interrupted.windowClass)
        assertFalse(interrupted.takeHomeRequest())
        interrupted.screenOff(950_000)
        assertFalse(interrupted.screenOn(1_850_000, 8_000))
    }
}
