package dev.tvworkbench.game

import android.view.KeyEvent.*

internal class PadEditor(private val pad: Pad, advance: Boolean) {
    val actions = if (advance) PadAction.entries else PadAction.entries.filterNot { it == PadAction.L || it == PadAction.R }
    private val check = RemoteCheck()
    var held = emptySet<Int>()
        private set
    var released = KEYCODE_UNKNOWN
        private set
    var cursor = -1
        private set
    var confirming = false
        private set
    var restored = false
        private set
    val editing get() = cursor >= 0
    val action get() = actions.getOrNull(cursor)
    val capturing get() = confirming && action != null

    fun clear() = reset(resetHistory = true)

    private fun reset(resetHistory: Boolean) {
        if (resetHistory) check.clear() else check.clearHeld()
        held = emptySet()
        released = KEYCODE_UNKNOWN
        cursor = -1
        confirming = false
        restored = false
    }

    /** Returns true only for a request to close the guide. */
    fun key(code: Int, time: Long, down: Boolean, canceled: Boolean, channel: Int = code): Boolean {
        val button = padKey(code)
        if (button == null && code !in KEYCODE_DPAD_UP..KEYCODE_DPAD_RIGHT) return false
        if (down && (canceled || capturing && (button == null || held.isNotEmpty()))) return false
        if (!check.key(pad.id, code, time, down, canceled, channel)) return false
        held = check.held
        if (down) {
            released = KEYCODE_UNKNOWN
            restored = false
        } else if (!canceled) {
            when {
                capturing -> {
                    pad.map.assign(action!!, checkNotNull(button))
                    reset(resetHistory = false)
                    released = code
                }
                button == PadKey.START -> return true
                button == PadKey.EAST -> {
                    if (!editing) return true
                    reset(resetHistory = false)
                }
                button == PadKey.SOUTH -> when {
                    !editing -> {
                        reset(resetHistory = false)
                        cursor = 0
                    }
                    !confirming -> {
                        // Only a fresh press after the prompt can assign a button or confirm reset.
                        check.clearHeld()
                        held = emptySet()
                        confirming = true
                    }
                    else -> {
                        pad.map.reset()
                        reset(resetHistory = false)
                        restored = true
                    }
                }
                !editing -> released = code
                !confirming && button == null -> {
                    val count = actions.size + 1 // Defaults follows the last action.
                    val step = if (code == KEYCODE_DPAD_LEFT || code == KEYCODE_DPAD_UP) -1 else 1
                    cursor = (cursor + count + step) % count
                }
            }
        }
        return false
    }
}
