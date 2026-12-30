package dev.tvworkbench.game

import android.app.Activity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.KeyEvent.*
import android.view.MotionEvent
import android.view.View

// The bundled mGBA core polls port zero. Sharing is explicit, never a second handheld.
internal class PadTurn(private var preferred: Int) {
    var shared = false
        private set

    fun current(pads: Pads) = pads[preferred] ?: pads.connected.firstOrNull()

    fun accepts(pads: Pads, id: Int) = if (shared) pads[id] != null else current(pads)?.id == id

    fun reconcile(pads: Pads) {
        preferred = current(pads)?.id ?: -1
        if (pads.connected.size < 2) shared = false
    }

    fun advance(pads: Pads, step: Int) {
        val index = if (shared) pads.connected.size else pads.connected.indexOfFirst { it.id == preferred }
        val next = Math.floorMod(index + step, pads.connected.size + 1)
        shared = next == pads.connected.size
        preferred = pads.connected[if (shared) 0 else next].id
    }
}

internal fun PadAction.bits(gba: Boolean) = when (this) {
    PadAction.A -> 256
    PadAction.B -> 1
    PadAction.SELECT -> 4
    PadAction.START -> 8
    PadAction.L -> if (gba) 1024 else 0
    PadAction.R -> if (gba) 2048 else 0
    PadAction.SPEED, PadAction.PAUSE -> 0
}

internal fun PadDevice.normalize(code: Int): Int {
    // On older Android, an unrecognised DualSense exposes C and Z in raw HID order.
    if (hidOrder) return when (code) {
        KEYCODE_BUTTON_A -> KEYCODE_BUTTON_X
        KEYCODE_BUTTON_B -> KEYCODE_BUTTON_A
        KEYCODE_BUTTON_C -> KEYCODE_BUTTON_B
        KEYCODE_BUTTON_X -> KEYCODE_BUTTON_Y
        KEYCODE_BUTTON_Y -> KEYCODE_BUTTON_L1
        KEYCODE_BUTTON_Z -> KEYCODE_BUTTON_R1
        KEYCODE_BUTTON_L1 -> KEYCODE_BUTTON_L2
        KEYCODE_BUTTON_R1 -> KEYCODE_BUTTON_R2
        KEYCODE_BUTTON_L2 -> KEYCODE_BUTTON_SELECT
        KEYCODE_BUTTON_R2 -> KEYCODE_BUTTON_START
        KEYCODE_BUTTON_SELECT -> KEYCODE_BUTTON_THUMBL
        KEYCODE_BUTTON_START -> KEYCODE_BUTTON_THUMBR
        else -> code
    }
    if (model.family == PadFamily.XBOX && code == KEYCODE_BACK) return KEYCODE_BUTTON_SELECT
    return code
}

internal fun PadDevice.key(event: KeyEvent) =
    if (event.isFromSource(InputDevice.SOURCE_JOYSTICK)) event.keyCode else normalize(event.keyCode)

internal fun shelfKey(code: Int) = when (code) {
    KEYCODE_BUTTON_A -> KEYCODE_DPAD_CENTER
    KEYCODE_BUTTON_B -> KEYCODE_BACK
    KEYCODE_BUTTON_X -> KEYCODE_PROG_RED
    KEYCODE_BUTTON_L1 -> KEYCODE_MEDIA_REWIND
    KEYCODE_BUTTON_R1 -> KEYCODE_MEDIA_FAST_FORWARD
    KEYCODE_BUTTON_L2 -> KEYCODE_CHANNEL_UP
    KEYCODE_BUTTON_R2 -> KEYCODE_CHANNEL_DOWN
    else -> code
}

internal fun KeyEvent.withCode(code: Int): KeyEvent = if (code == keyCode) this else
    KeyEvent(downTime, eventTime, action, code, repeatCount, metaState, deviceId, scanCode, flags, source)

private val arrows = intArrayOf(KEYCODE_DPAD_UP, KEYCODE_DPAD_DOWN, KEYCODE_DPAD_LEFT, KEYCODE_DPAD_RIGHT)
private val focusDirections = intArrayOf(View.FOCUS_UP, View.FOCUS_DOWN, View.FOCUS_LEFT, View.FOCUS_RIGHT)

internal fun Pad.triggerEdge(index: Int, value: Float, time: Long): Long {
    val press = triggers[index]
    if (press == 0L) {
        if (value < .55f) return 0L
        triggers[index] = time
        return time
    }
    if (value > .35f) return 0L
    triggers[index] = 0L
    return press
}

// Send only edges, including a short hat tap batched between two Android motion events.
internal fun Activity.padMotion(event: MotionEvent, pads: Pads, since: Long): Boolean {
    if (!event.isFromSource(InputDevice.SOURCE_JOYSTICK)) return false
    val pad = pads[event.deviceId] ?: return false
    if (!hasWindowFocus()) return true
    val axes = pad.axes
    val end = event.historySize
    for (i in 0..end) {
        val time = if (i == end) event.eventTime else event.getHistoricalEventTime(i)
        if (time < since) continue
        fun axis(code: Int): Float = when {
            event.actionMasked == MotionEvent.ACTION_CANCEL -> 0f
            i == end -> event.getAxisValue(code)
            else -> event.getHistoricalAxisValue(code, i)
        }
        for (side in 0..1) {
            val value = if (side == 0) {
                if (!pad.device.analogLeft) continue
                maxOf(axis(MotionEvent.AXIS_LTRIGGER), axis(MotionEvent.AXIS_BRAKE))
            } else {
                if (!pad.device.analogRight) continue
                maxOf(axis(MotionEvent.AXIS_RTRIGGER), axis(MotionEvent.AXIS_GAS))
            }
            val press = pad.triggerEdge(side, value, time)
            if (press == 0L) continue
            dispatchKeyEvent(KeyEvent(press, time, if (pad.triggers[side] == 0L) ACTION_UP else ACTION_DOWN,
                if (side == 0) KEYCODE_BUTTON_L2 else KEYCODE_BUTTON_R2, 0, 0, pad.id, 0,
                if (event.actionMasked == MotionEvent.ACTION_CANCEL) FLAG_CANCELED else 0, InputDevice.SOURCE_JOYSTICK))
        }
        val previous = axes.directions
        val now = axes.update(axis(MotionEvent.AXIS_X), axis(MotionEvent.AXIS_Y),
            axis(MotionEvent.AXIS_HAT_X), axis(MotionEvent.AXIS_HAT_Y))
        val changed = now xor previous
        if (changed == 0) continue
        for (j in arrows.indices) {
            val bit = 16 shl j
            if (changed and bit == 0) continue
            val down = now and bit != 0
            if (down) axes.pressed[j] = time
            val key = KeyEvent(axes.pressed[j], time, if (down) ACTION_DOWN else ACTION_UP,
                arrows[j], 0, 0, pad.id, 0, if (event.actionMasked == MotionEvent.ACTION_CANCEL) FLAG_CANCELED else 0,
                InputDevice.SOURCE_JOYSTICK)
            // Locally dispatched arrows bypass Android's final focus-navigation step.
            if (!dispatchKeyEvent(key) && down) {
                val direction = focusDirections[j]
                currentFocus?.focusSearch(direction)?.requestFocus(direction)
            }
        }
    }
    return true
}
