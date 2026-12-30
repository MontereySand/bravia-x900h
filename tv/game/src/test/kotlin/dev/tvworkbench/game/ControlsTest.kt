package dev.tvworkbench.game

import android.view.KeyEvent.*
import org.junit.Assert.*
import org.junit.Test

class ControlsTest {
    @Test fun integerAndFitAreComputedFromSurfaceNotPanel() {
        assertEquals(Picture(1120, 1008), picture(1920, 1080, 160, 144, false))
        assertEquals(Picture(1200, 1080), picture(1920, 1080, 160, 144, true))
        assertEquals(Picture(1440, 960), picture(1920, 1080, 240, 160, false))
        assertEquals(Picture(1620, 1080), picture(1920, 1080, 240, 160, true))
        assertEquals(Picture(2400, 2160), picture(3840, 2160, 160, 144, false))
        assertEquals(Picture(3120, 2080), picture(3840, 2160, 240, 160, false))
        assertEquals(Picture(3240, 2160), picture(3840, 2160, 240, 160, true))
        assertEquals(Picture(120, 80), picture(120, 100, 240, 160, false))
    }

    @Test fun sharedShouldersAndDuplicateControlsReleaseIndependently() {
        for (first in listOf(KEYCODE_MEDIA_REWIND, KEYCODE_MEDIA_FAST_FORWARD)) {
            val other = if (first == KEYCODE_MEDIA_REWIND) KEYCODE_MEDIA_FAST_FORWARD else KEYCODE_MEDIA_REWIND
            val pad = Controls()
            pad.reset(true)
            fun key(id: Int, code: Int, time: Long, down: Boolean) =
                pad.key(id, code, button(code, advanceRemote = true), time, down)
            key(3, first, 100, true)
            key(4, other, 101, true)
            assertEquals(3072, pad.sample())
            key(3, first, 100, false)
            assertEquals(button(other, true), pad.sample())
            key(3, other, 102, true)
            key(4, other, 101, false)
            assertEquals(button(other, true), pad.sample())
            pad.reset(false)
            assertEquals(0, pad.sample())
        }
    }

    @Test fun shouldersAreOnlyUsedOnAdvance() {
        assertEquals(1024, button(KEYCODE_MEDIA_REWIND, true))
        assertEquals(2048, button(KEYCODE_MEDIA_FAST_FORWARD, true))
        assertEquals(0, button(KEYCODE_MEDIA_REWIND))
        assertEquals(0, button(KEYCODE_MEDIA_FAST_FORWARD))
    }

    @Test fun shelfSeparatesShouldersAndSpeedWithoutChangingTheCompanion() {
        val map = RemoteMap(null) { fail("Reading keys must not save a setting") }
        for (gba in listOf(false, true)) {
            for (key in listOf(KEYCODE_PERIOD, KEYCODE_NUMPAD_DOT, KEYCODE_4)) {
                assertEquals(if (gba) 1024 else 0, map.button(key, gba))
                assertEquals(0, map.speed(key))
            }
            for (key in listOf(KEYCODE_ALL_APPS, KEYCODE_6)) {
                assertEquals(if (gba) 2048 else 0, map.button(key, gba))
                assertEquals(0, map.speed(key))
            }
            assertEquals(0, map.button(KEYCODE_APP_SWITCH, gba))
            assertEquals(0, map.button(KEYCODE_MEDIA_FAST_FORWARD, gba))
            assertEquals(0, map.button(KEYCODE_MEDIA_REWIND, gba))
            assertEquals(2, map.speed(KEYCODE_MEDIA_FAST_FORWARD))
            assertEquals(1, map.speed(KEYCODE_MEDIA_REWIND))
            assertEquals(0, button(KEYCODE_4, gba))
            assertEquals(0, button(KEYCODE_6, gba))
        }
    }

    @Test fun swappingPadAndSpeedKeysSurvivesReopeningWithoutDoubleTriggers() {
        var saved: String? = null
        fun open() = RemoteMap(saved) { saved = it }
        val original = open()
        original.swap(RemoteAction.L, RemoteAction.DOUBLE)
        original.swap(RemoteAction.B, RemoteAction.START)
        original.swap(RemoteAction.SELECT, RemoteAction.NORMAL)
        for (map in listOf(original, open())) {
            assertEquals(2, map.speed(KEYCODE_4))
            assertEquals(2, map.speed(KEYCODE_PERIOD))
            assertEquals(0, map.button(KEYCODE_NUMPAD_DOT, true))
            assertEquals(1024, map.button(KEYCODE_MEDIA_FAST_FORWARD, true))
            assertEquals(0, map.button(KEYCODE_MEDIA_FAST_FORWARD, false))
            assertEquals(8, map.button(KEYCODE_PROG_RED, false))
            assertEquals(1, map.button(KEYCODE_PROG_GREEN, true))
            assertEquals(1, map.speed(KEYCODE_PROG_YELLOW))
            assertEquals(4, map.button(KEYCODE_MEDIA_REWIND, true))
            for (row in RemoteAction.entries) {
                assertTrue((map.button(row.key, true) != 0) xor (map.speed(row.key) != 0))
            }
        }
        original.reset()
        assertNull(saved)
        for (map in listOf(original, open())) {
            assertEquals(1024, map.button(KEYCODE_4, true))
            assertEquals(2, map.speed(KEYCODE_MEDIA_FAST_FORWARD))
            assertEquals(1, map.button(KEYCODE_PROG_RED, true))
            assertEquals(4, map.button(KEYCODE_PROG_YELLOW, false))
        }
    }

    @Test fun duplicateMissingAndReservedAssignmentsRejectTheWholeSetting() {
        for (saved in listOf("R,R,B,START,SELECT,DOUBLE,NORMAL", "R,L,B,START,SELECT,DOUBLE",
                "R,L,B,START,HOME,DOUBLE,NORMAL", "R,L,B,START,SELECT,DOUBLE,NORMAL,")) {
            val map = RemoteMap(saved) { fail("Loading an invalid setting should not rewrite it") }
            assertEquals(1024, map.button(KEYCODE_4, true))
            assertEquals(2048, map.button(KEYCODE_6, true))
            assertEquals(4, map.button(KEYCODE_PROG_YELLOW, false))
            assertEquals(1, map.speed(KEYCODE_MEDIA_REWIND))
        }
    }

    @Test fun testerBackCancelsWhileEditingAndResetRequiresConfirmation() {
        var saved: String? = null
        val map = RemoteMap(null) { saved = it }
        val editor = RemoteEditor(map)
        fun press(key: Int, hold: Boolean = false) = editor.release(key, hold)
        press(KEYCODE_DPAD_CENTER)
        assertTrue(press(KEYCODE_BACK))
        press(KEYCODE_DPAD_CENTER, true)
        press(KEYCODE_DPAD_CENTER)
        press(KEYCODE_DPAD_DOWN)
        assertFalse(press(KEYCODE_BACK))
        assertNull(saved)
        assertTrue(press(KEYCODE_BACK))

        press(KEYCODE_DPAD_CENTER, true)
        press(KEYCODE_DPAD_CENTER)
        press(KEYCODE_DPAD_DOWN)
        press(KEYCODE_DPAD_CENTER)
        assertEquals(2048, map.button(KEYCODE_PERIOD, true))
        assertEquals(1024, map.button(KEYCODE_ALL_APPS, true))
        assertEquals(2048, map.button(KEYCODE_4, true))
        assertEquals(1024, map.button(KEYCODE_6, true))
        press(KEYCODE_DPAD_CENTER, true)
        press(KEYCODE_DPAD_UP)
        press(KEYCODE_DPAD_CENTER)
        assertEquals(2048, map.button(KEYCODE_4, true))
        editor.clear()
        press(KEYCODE_DPAD_CENTER)
        assertEquals(2048, map.button(KEYCODE_4, true))
        press(KEYCODE_DPAD_CENTER, true)
        press(KEYCODE_DPAD_UP)
        press(KEYCODE_DPAD_CENTER)
        press(KEYCODE_DPAD_CENTER)
        assertEquals(1024, map.button(KEYCODE_4, true))
        assertNull(saved)
    }

    @Test fun gameBackHoldsAndTapsBWithoutReleasingRedOrNavigating() {
        assertEquals(Shortcut.NONE, shortcut(KEYCODE_BACK, playing = true))
        assertEquals(Shortcut.BACK, shortcut(KEYCODE_BACK, playing = false))
        val pad = Controls()
        pad.reset(true)
        fun press(code: Int, time: Long, down: Boolean) = pad.key(1, code, button(code), time, down)
        press(KEYCODE_BACK, 10, true)
        assertEquals(1, pad.sample())
        assertEquals(1, pad.sample())
        press(KEYCODE_PROG_RED, 11, true)
        press(KEYCODE_BACK, 10, false)
        assertEquals(1, pad.sample())
        press(KEYCODE_PROG_RED, 11, false)
        assertEquals(0, pad.sample())
        press(KEYCODE_BACK, 12, true)
        press(KEYCODE_BACK, 12, false)
        assertEquals(1, pad.sample())
        assertEquals(0, pad.sample())
    }

    @Test fun startSelectAndMenuStaySeparateFromShouldersAndSystemKeys() {
        val map = RemoteMap(null) { }
        map.swap(RemoteAction.B, RemoteAction.DOUBLE)
        assertEquals(1, map.button(KEYCODE_BACK, true))
        assertEquals(0, map.speed(KEYCODE_BACK))
        assertEquals(256, map.button(KEYCODE_DPAD_CENTER, true))
        assertEquals(0, map.speed(KEYCODE_DPAD_CENTER))
        for (gba in listOf(false, true)) {
            assertEquals(256, button(KEYCODE_DPAD_CENTER, gba))
            assertEquals(8, button(KEYCODE_PROG_GREEN, gba))
            assertEquals(4, button(KEYCODE_PROG_YELLOW, gba))
        }
        for (code in listOf(KEYCODE_MEDIA_PAUSE, KEYCODE_MEDIA_PLAY_PAUSE, KEYCODE_PROG_BLUE)) {
            assertEquals(Shortcut.MENU, shortcut(code, playing = true))
            assertEquals(0, button(code, true))
            assertEquals(0, map.button(code, true))
            assertEquals(0, map.speed(code))
        }
        for (code in listOf(KEYCODE_TV, KEYCODE_TV_INPUT, KEYCODE_GUIDE, KEYCODE_DVR, KEYCODE_SETTINGS,
                KEYCODE_HOME, KEYCODE_VOICE_ASSIST, KEYCODE_ASSIST, KEYCODE_POWER,
                KEYCODE_VOLUME_MUTE, KEYCODE_VOLUME_DOWN, KEYCODE_VOLUME_UP)) {
            assertEquals(0, button(code, true))
            assertEquals(0, map.button(code, true))
            assertEquals(0, map.speed(code))
            assertEquals(Shortcut.SYSTEM, shortcut(code, playing = true))
            assertEquals(Shortcut.SYSTEM, shortcut(code, playing = false))
        }
    }

    @Test fun testerShowsPhysicalCombinationsAndRejectsOrphanReleasesAfterInterruption() {
        val test = RemoteCheck()
        assertTrue(test.key(1, KEYCODE_DPAD_LEFT, 10, true))
        assertTrue(test.key(1, KEYCODE_MEDIA_REWIND, 11, true))
        assertFalse(test.key(1, KEYCODE_MEDIA_REWIND, 11, true))
        assertEquals(setOf(KEYCODE_DPAD_LEFT, KEYCODE_MEDIA_REWIND), test.held)
        assertTrue(test.key(1, KEYCODE_MEDIA_REWIND, 11, false))
        assertEquals(setOf(KEYCODE_DPAD_LEFT), test.held)
        assertTrue(test.key(2, KEYCODE_DPAD_LEFT, 12, true))
        assertTrue(test.key(1, KEYCODE_DPAD_LEFT, 10, false))
        assertEquals(setOf(KEYCODE_DPAD_LEFT), test.held)
        assertTrue(test.key(1, KEYCODE_BACK, 13, true))
        test.clear()
        assertTrue(test.held.isEmpty())
        assertTrue(test.key(1, KEYCODE_BACK, 14, true))
        assertFalse(test.key(1, KEYCODE_BACK, 13, false))
        assertEquals(setOf(KEYCODE_BACK), test.held)
        assertTrue(test.key(1, KEYCODE_BACK, 14, false))
        assertTrue(test.held.isEmpty())
    }

    @Test fun cancelingAnotherKeyDoesNotEatAShortTap() {
        val pad = Controls()
        pad.reset(true)
        pad.key(1, KEYCODE_ENTER, 256, 10, true)
        pad.key(1, KEYCODE_ENTER, 256, 10, false)
        pad.key(2, KEYCODE_DPAD_CENTER, 256, 11, true)
        pad.key(2, KEYCODE_DPAD_CENTER, 256, 11, false, true)
        assertEquals(256, pad.sample())
        assertEquals(0, pad.sample())
    }

    @Test fun resumeRejectsQueuedPressAndOrphanRelease() {
        val pad = Controls()
        pad.reset(true, 100)
        pad.key(1, KEYCODE_ENTER, 256, 99, true)
        pad.key(3, KEYCODE_ENTER, 256, 101, false)
        assertEquals(0, pad.sample())
        assertFalse(pad.used(3))
        pad.key(1, KEYCODE_ENTER, 256, 105, true)
        pad.key(1, KEYCODE_ENTER, 256, 104, true)
        assertEquals(256, pad.sample())
        pad.key(1, KEYCODE_ENTER, 256, 105, false)
        assertEquals(0, pad.sample())
    }

    @Test fun backCannotExitAcrossPauseDisconnectOrAnotherKey() {
        val back = BackPress()
        back.start(1, KEYCODE_BACK, 10)
        back.clear()
        assertFalse(back.release(1, KEYCODE_BACK, 10))
        back.start(2, KEYCODE_BACK, 11)
        back.clear(2)
        assertFalse(back.release(2, KEYCODE_BACK, 11))
        back.start(2, KEYCODE_BACK, 12)
        assertFalse(back.release(2, KEYCODE_ESCAPE, 12))
        assertFalse(back.release(1, KEYCODE_BACK, 12))
        assertTrue(back.release(2, KEYCODE_BACK, 12))
        assertFalse(back.release(2, KEYCODE_BACK, 12))
    }

    @Test fun staleReleaseAfterDisconnectAndCanceledTaps() {
        val pad = Controls()
        pad.reset(true)
        pad.key(1, 3, 256, 5, true)
        pad.key(1, 3, 256, 5, false)
        assertEquals(256, pad.sample())
        assertEquals(0, pad.sample())
        pad.key(1, 3, 256, 6, true)
        pad.key(1, 3, 256, 6, false, true)
        assertEquals(0, pad.sample())
        pad.key(2, KEYCODE_DPAD_LEFT, 64, 6, true)
        pad.key(2, KEYCODE_DPAD_DOWN, 32, 6, true)
        assertEquals(96, pad.sample())
        assertTrue(pad.used(2))
        pad.reset(false)
        pad.reset(true)
        pad.key(1, 3, 256, 7, true)
        pad.key(1, 3, 256, 5, false)
        assertEquals(256, pad.sample())
        assertEquals(256, pad.sample())
    }

    @Test fun quickDistinctTapsReachTheGameButReplayedPairsAndRepeatsDoNotCreateEdges() {
        val controls = Controls()
        controls.reset(true)
        fun left(time: Long, down: Boolean) = controls.key(1, KEYCODE_DPAD_LEFT, 64, time, down)
        fun tap(time: Long) {
            assertTrue(left(time, true))
            assertTrue(left(time, false))
            assertEquals(64, controls.sample())
            assertEquals(0, controls.sample())
        }
        tap(10)
        assertFalse(left(10, true))
        assertFalse(left(10, false))
        assertEquals(0, controls.sample())
        tap(11)
        assertTrue(left(12, true))
        assertEquals(64, controls.sample())
        assertFalse(left(12, true))
        assertEquals(64, controls.sample())
        assertFalse(left(11, false))
        assertEquals(64, controls.sample())
        assertTrue(left(12, false))
        assertEquals(0, controls.sample())
    }

    @Test fun aPausedFastTickDoesNotConsumeTheNextSessionsTap() {
        val pad = Controls()
        pad.reset(true)
        assertTrue(pad.key(1, KEYCODE_DPAD_LEFT, 64, 10, down = true))
        var running = true
        var frames = 0
        assertFalse(pad.sampleFrames(fast = true, running = { running }) { bits, _ ->
            assertEquals(64, bits)
            frames++
            running = false
            pad.reset(true, 20)
            assertTrue(pad.key(1, KEYCODE_DPAD_RIGHT, 128, 21, down = true))
            assertTrue(pad.key(1, KEYCODE_DPAD_RIGHT, 128, 21, down = false))
        })
        assertEquals(1, frames)
        assertEquals(128, pad.sample())
        assertEquals(0, pad.sample())
    }

    @Test fun matchedReleaseDropsOnlyItsOwnBitAndCanceledDownDoesNotStartAKey() {
        for (leftFirst in listOf(false, true)) {
            val controls = Controls()
            controls.reset(true)
            assertFalse(controls.key(1, KEYCODE_DPAD_RIGHT, 128, 10, down = true, cancel = true))
            assertTrue(controls.key(1, KEYCODE_DPAD_RIGHT, 128, 10, down = true))
            assertEquals(128, controls.sample())
            assertTrue(controls.key(1, KEYCODE_DPAD_RIGHT, 128, 10, down = false, cancel = true))
            assertEquals(0, controls.sample())
            assertTrue(controls.key(1, KEYCODE_DPAD_LEFT, 64, 11, down = true))
            assertTrue(controls.key(1, KEYCODE_DPAD_CENTER, 256, 12, down = true))
            assertEquals(320, controls.sample())
            assertFalse(controls.key(1, KEYCODE_DPAD_CENTER, 256, 11, down = false, cancel = true))
            assertEquals(320, controls.sample())
            val releaseLeft = { controls.key(1, KEYCODE_DPAD_LEFT, 0, 11, down = false) }
            val releaseA = { controls.key(1, KEYCODE_DPAD_CENTER, 0, 12, down = false) }
            assertTrue(if (leftFirst) releaseLeft() else releaseA())
            assertEquals(if (leftFirst) 256 else 64, controls.sample())
            assertTrue(if (leftFirst) releaseA() else releaseLeft())
            assertEquals(0, controls.sample())
        }
    }

    @Test fun shelfRepeatsRequireTheLiveRawChannelAndCannotResumeAfterRelease() {
        val presses = RemoteCheck()
        fun left(time: Long, down: Boolean, channel: Int = KEYCODE_DPAD_LEFT, canceled: Boolean = false) =
            presses.key(1, KEYCODE_DPAD_LEFT, time, down, canceled, channel)
        assertFalse(left(10, true, canceled = true))
        assertTrue(left(10, true))
        assertTrue(presses.matches(1, KEYCODE_DPAD_LEFT, 10))
        assertFalse(presses.matches(1, -KEYCODE_DPAD_LEFT, 10))
        assertFalse(presses.matches(2, KEYCODE_DPAD_LEFT, 10))
        assertFalse(left(9, false, canceled = true))
        assertTrue(presses.matches(1, KEYCODE_DPAD_LEFT, 10))
        assertTrue(left(10, false, canceled = true))
        assertFalse(presses.matches(1, KEYCODE_DPAD_LEFT, 10))
        assertFalse(left(10, true))
        assertTrue(left(11, true))
        assertTrue(presses.key(-1, KEYCODE_DPAD_LEFT, 11, true, channel = -KEYCODE_DPAD_LEFT))
        presses.clear(-1)
        assertFalse(presses.matches(-1, -KEYCODE_DPAD_LEFT, 11))
        assertTrue(presses.matches(1, KEYCODE_DPAD_LEFT, 11))
        assertTrue(presses.key(-1, KEYCODE_DPAD_LEFT, 11, true, channel = -KEYCODE_DPAD_LEFT))
        assertFalse(left(11, true))
        presses.clear()
        assertFalse(presses.matches(1, KEYCODE_DPAD_LEFT, 11))
        assertFalse(left(11, false))
    }
}
