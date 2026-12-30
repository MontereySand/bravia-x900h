package dev.tvworkbench.game

import android.view.KeyEvent.*
import org.junit.Assert.*
import org.junit.Test

class PadEditorTest {
    private val map = PadMap(null) {}
    private val pad = Pad(PadDevice(1, "pad", PadModel.PS5), 0, 1, map)
    private val editor = PadEditor(pad, advance = true)
    private var time = 0L

    private fun tap(code: Int, canceled: Boolean = false, target: PadEditor = editor): Boolean {
        target.key(code, ++time, down = true, canceled = false)
        return target.key(code, time, down = false, canceled = canceled)
    }

    @Test fun onlyAFreshCompletedButtonTapCanAssign() {
        tap(KEYCODE_BUTTON_A)
        tap(KEYCODE_DPAD_RIGHT)
        val held = ++time
        editor.key(KEYCODE_BUTTON_X, held, down = true, canceled = false)
        tap(KEYCODE_BUTTON_A)
        editor.key(KEYCODE_BUTTON_X, held, down = false, canceled = false)
        tap(KEYCODE_BUTTON_START, canceled = true)
        tap(KEYCODE_DPAD_LEFT)
        tap(KEYCODE_MENU)
        assertTrue(editor.capturing)
        assertEquals(PadKey.EAST, map.keyFor(PadAction.B))
        assertFalse(tap(KEYCODE_BUTTON_A))
        assertEquals(PadKey.SOUTH, map.keyFor(PadAction.B))
        assertFalse(editor.editing)
    }

    @Test fun menuButtonsTriggersAndStickClicksAreOrdinaryAssignmentTargets() {
        for (key in listOf(PadKey.EAST, PadKey.START, PadKey.L2, PadKey.R2, PadKey.L3, PadKey.R3)) {
            tap(KEYCODE_BUTTON_A)
            tap(KEYCODE_BUTTON_A)
            assertFalse(tap(key.code))
            assertEquals(key, map.keyFor(PadAction.A))
        }
        assertTrue(tap(KEYCODE_BUTTON_START))
        assertTrue(tap(KEYCODE_BUTTON_B))
    }

    @Test fun cancelOrLossOfFocusCannotCommitPendingChanges() {
        tap(KEYCODE_BUTTON_A)
        tap(KEYCODE_BUTTON_A)
        editor.key(KEYCODE_BUTTON_R2, ++time, down = true, canceled = false)
        editor.clear()
        editor.key(KEYCODE_BUTTON_R2, time, down = false, canceled = false)
        assertEquals(PadKey.SOUTH, map.keyFor(PadAction.A))
        map.assign(PadAction.A, PadKey.R2)
        tap(KEYCODE_BUTTON_A)
        tap(KEYCODE_DPAD_UP)
        tap(KEYCODE_BUTTON_A)
        tap(KEYCODE_BUTTON_A, canceled = true)
        tap(KEYCODE_BUTTON_B)
        assertEquals(PadKey.R2, map.keyFor(PadAction.A))
        tap(KEYCODE_BUTTON_A)
        tap(KEYCODE_DPAD_LEFT)
        tap(KEYCODE_BUTTON_A)
        tap(KEYCODE_BUTTON_A)
        assertEquals(PadKey.SOUTH, map.keyFor(PadAction.A))
    }

    @Test fun nonAdvanceActionPickerSkipsShouldersAndDoesNotCaptureAnotherPadsInput() {
        val otherMap = PadMap(null) {}
        val other = PadEditor(Pad(PadDevice(2, "other", PadModel.ONE), 0, 2, otherMap), advance = false)
        tap(KEYCODE_BUTTON_A, target = other)
        repeat(4) { tap(KEYCODE_DPAD_DOWN, target = other) }
        tap(KEYCODE_BUTTON_A, target = other)
        tap(KEYCODE_BUTTON_L1)
        tap(KEYCODE_BUTTON_R2, target = other)
        assertEquals(PadKey.R2, otherMap.keyFor(PadAction.SPEED))
        assertEquals(PadKey.SELECT, map.keyFor(PadAction.SPEED))
    }
}
