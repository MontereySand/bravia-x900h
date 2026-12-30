package dev.tvworkbench.game

import android.content.Context
import android.content.SharedPreferences
import android.view.InputDevice
import android.view.KeyEvent
import android.view.KeyEvent.*
import java.util.Collections
import kotlin.math.floor
import kotlin.math.roundToInt

internal data class Picture(val width: Int, val height: Int)

internal fun picture(w: Int, h: Int, vw: Int, vh: Int, fit: Boolean): Picture {
    val scale = minOf(w.toDouble() / vw, h.toDouble() / vh)
    val factor = if (fit || scale < 1) scale else floor(scale)
    return Picture((factor * vw).roundToInt(), (factor * vh).roundToInt())
}

// libretro joypad bits, not Android key indices. A shared handheld has one pad.
internal fun button(code: Int, advanceRemote: Boolean = false): Int = when (code) {
    KEYCODE_MEDIA_REWIND -> if (advanceRemote) 1024 else 0
    KEYCODE_MEDIA_FAST_FORWARD -> if (advanceRemote) 2048 else 0
    KEYCODE_BACK, KEYCODE_PROG_RED, KEYCODE_X -> 1
    KEYCODE_PROG_YELLOW, KEYCODE_TAB -> 4
    KEYCODE_PROG_GREEN, KEYCODE_SPACE -> 8
    KEYCODE_DPAD_UP -> 16
    KEYCODE_DPAD_DOWN -> 32
    KEYCODE_DPAD_LEFT -> 64
    KEYCODE_DPAD_RIGHT -> 128
    KEYCODE_DPAD_CENTER, KEYCODE_ENTER, KEYCODE_NUMPAD_ENTER, KEYCODE_Z -> 256
    KEYCODE_L -> 1024
    KEYCODE_R -> 2048
    else -> 0
}

internal enum class Shortcut { SYSTEM, MENU, BACK, NONE }

internal fun shortcut(code: Int, playing: Boolean): Shortcut = when (code) {
    KEYCODE_HOME, KEYCODE_ASSIST, KEYCODE_VOICE_ASSIST, KEYCODE_SEARCH, KEYCODE_POWER, KEYCODE_TV_POWER,
    KEYCODE_VOLUME_UP, KEYCODE_VOLUME_DOWN, KEYCODE_VOLUME_MUTE, KEYCODE_MUTE -> Shortcut.SYSTEM
    KEYCODE_MEDIA_PAUSE, KEYCODE_MEDIA_PLAY_PAUSE, KEYCODE_PROG_BLUE -> Shortcut.MENU
    KEYCODE_ESCAPE -> Shortcut.BACK
    KEYCODE_BACK -> if (playing) Shortcut.NONE else Shortcut.BACK
    // A Sony key can reach the window and still open a TV panel. Never double-trigger gameplay.
    KEYCODE_TV, KEYCODE_TV_INPUT, KEYCODE_GUIDE, KEYCODE_DVR, KEYCODE_SETTINGS -> Shortcut.SYSTEM
    else -> Shortcut.NONE
}

// Some Sony builds keep Apps for the system. The old number pair follows the same remaps.
internal fun remoteKey(code: Int) = when (code) {
    KEYCODE_4, KEYCODE_NUMPAD_DOT -> KEYCODE_PERIOD
    KEYCODE_6 -> KEYCODE_ALL_APPS
    else -> code
}

internal enum class RemoteAction(val key: Int, val keyName: String, val speed: Int = 0) {
    L(KEYCODE_PERIOD, "DOT"), R(KEYCODE_ALL_APPS, "APPS"),
    B(KEYCODE_PROG_RED, "RED"), START(KEYCODE_PROG_GREEN, "GREEN"), SELECT(KEYCODE_PROG_YELLOW, "YELLOW"),
    DOUBLE(KEYCODE_MEDIA_FAST_FORWARD, "FAST FWD", 2), NORMAL(KEYCODE_MEDIA_REWIND, "REWIND", 1)
}

private const val REMOTE_KEYS = "remoteKeys"

internal class RemoteMap(saved: String?, private val save: (String?) -> Unit) {
    constructor(context: Context) : this(context.getSharedPreferences("shelf", Context.MODE_PRIVATE))
    private constructor(prefs: SharedPreferences) : this(prefs.getString(REMOTE_KEYS, null), {
        prefs.edit().putString(REMOTE_KEYS, it).apply()
    })

    private val actions = RemoteAction.entries.toMutableList()

    init {
        // Accept only complete permutations: no duplicate, missing or reserved keys.
        val names = saved?.split(',')
        if (names != null && names.size == actions.size && actions.all { it.name in names }) {
            names.forEachIndexed { i, name -> actions[i] = RemoteAction.valueOf(name) }
        }
    }

    operator fun get(row: RemoteAction) = actions[row.ordinal]

    private fun action(code: Int): RemoteAction? {
        val key = remoteKey(code)
        for (row in RemoteAction.entries) if (row.key == key) return this[row]
        return null
    }

    fun button(code: Int, advance: Boolean): Int = when (val mapped = action(code)) {
        RemoteAction.L -> if (advance) 1024 else 0
        RemoteAction.R -> if (advance) 2048 else 0
        else -> dev.tvworkbench.game.button(mapped?.key ?: code)
    }

    fun speed(code: Int) = action(code)?.speed ?: 0

    fun swap(a: RemoteAction, b: RemoteAction) {
        if (a == b) return
        Collections.swap(actions, a.ordinal, b.ordinal)
        save(actions.joinToString(",") { it.name })
    }

    fun reset() {
        for (row in RemoteAction.entries) actions[row.ordinal] = row
        save(null)
    }
}

// Act on matched, uncanceled releases only. A held OK cannot also confirm its own selection.
internal class RemoteEditor(private val map: RemoteMap) {
    val resetRow = RemoteAction.entries.size
    var cursor = -1
        private set
    var first = -1
        private set

    fun clear() {
        cursor = -1
        first = -1
    }

    fun release(code: Int, longPress: Boolean): Boolean {
        val ok = code == KEYCODE_DPAD_CENTER || code == KEYCODE_ENTER || code == KEYCODE_NUMPAD_ENTER
        if (code == KEYCODE_BACK || code == KEYCODE_ESCAPE) {
            if (cursor < 0) return true
            clear()
        } else if (cursor < 0) {
            if (ok && longPress) cursor = 0
        } else if (ok) {
            if (first < 0) {
                first = cursor
            } else {
                if (first == resetRow) map.reset()
                else map.swap(RemoteAction.entries[first], RemoteAction.entries[cursor])
                clear()
            }
        } else if (first != resetRow) {
            val count = if (first < 0) resetRow + 1 else resetRow
            when (code) {
                KEYCODE_DPAD_UP -> cursor = (cursor + count - 1) % count
                KEYCODE_DPAD_DOWN -> cursor = (cursor + 1) % count
            }
        }
        return false
    }
}

internal val KeyEvent.pressChannel: Int
    get() = if (isFromSource(InputDevice.SOURCE_JOYSTICK)) -keyCode else keyCode

private fun pressKey(device: Int, code: Int): Long =
    (device.toLong() shl 32) or (code.toLong() and 0xffffffffL)

private fun Long.pressDevice() = (this shr 32).toInt()

internal class PressHistory {
    private val latest = mutableMapOf<Long, Long>()

    fun first(device: Int, code: Int, downTime: Long): Boolean {
        val key = pressKey(device, code)
        val previous = latest[key]
        if (previous != null && downTime <= previous) return false
        latest[key] = downTime
        return true
    }

    fun clear(device: Int) {
        latest.keys.removeAll { it.pressDevice() == device }
    }

    fun clear() = latest.clear()
}

// Match each physical channel, not the merged game button.
internal class RemoteCheck {
    private data class Press(val code: Int, val time: Long)
    private val history = PressHistory()
    private val presses = mutableMapOf<Long, Press>()
    val hasHeld get() = presses.isNotEmpty()
    val held get() = presses.values.mapTo(linkedSetOf()) { it.code }

    fun key(device: Int, code: Int, time: Long, down: Boolean, canceled: Boolean = false, channel: Int = code): Boolean {
        val key = pressKey(device, channel)
        if (down) {
            if (canceled || !history.first(device, channel, time)) return false
            presses[key] = Press(code, time)
        } else {
            val press = presses[key] ?: return false
            if (press.time != time || press.code != code) return false
            presses.remove(key)
        }
        return true
    }

    fun matches(device: Int, channel: Int, time: Long) = presses[pressKey(device, channel)]?.time == time

    fun clearHeld() = presses.clear()

    fun clear(device: Int) {
        presses.keys.removeAll { it.pressDevice() == device }
        history.clear(device)
    }

    fun clear() {
        clearHeld()
        history.clear()
    }
}

internal class BackPress {
    private var device = 0
    private var code = 0
    private var time: Long? = null

    fun start(id: Int, key: Int, downTime: Long) {
        device = id
        code = key
        time = downTime
    }

    fun matches(id: Int, key: Int, downTime: Long) = id == device && key == code && downTime == time

    fun release(id: Int, key: Int, downTime: Long): Boolean {
        if (!matches(id, key, downTime)) return false
        clear()
        return true
    }

    fun clear(id: Int = device): Boolean {
        if (id != device || time == null) return false
        time = null
        return true
    }
}

internal class Controls {
    private data class Held(val downTime: Long, val bits: Int, val frame: Long)
    private val history = PressHistory()
    private val devices = mutableMapOf<Int, MutableMap<Int, Held>>()
    private var held = 0
    private var taps = 0
    private var active = false
    private var since = 0L
    private var frame = 0L
    private var pressedAt = 0L
    var sampledAt = 0L
        private set

    // A press shorter than one frame must reach the handheld once, not disappear
    // between two input polls. Repeated system DOWNs cannot resurrect old holds.
    @Synchronized fun key(device: Int, code: Int, bits: Int, time: Long, down: Boolean, cancel: Boolean = false): Boolean {
        if (!active || time < since) return false
        if (down) {
            if (cancel || !history.first(device, code, time)) return false
            devices.getOrPut(device) { mutableMapOf() }[code] = Held(time, bits, frame)
            if (pressedAt == 0L) pressedAt = System.nanoTime()
        } else {
            val keys = devices[device] ?: return false
            val press = keys[code] ?: return false
            if (press.downTime != time) return false
            keys.remove(code)
            if (!cancel && press.frame == frame) taps = taps or press.bits
        }
        update()
        return true
    }

    private fun update() {
        held = 0
        for (keys in devices.values) for (press in keys.values) held = held or press.bits
    }

    @Synchronized fun sample(): Int {
        ++frame
        val bits = held or taps
        sampledAt = if (bits == 0) 0 else pressedAt
        pressedAt = 0
        taps = 0
        return bits
    }

    @Synchronized fun reset(enabled: Boolean, uptime: Long = 0) {
        active = enabled
        since = uptime
        pressedAt = 0
        history.clear()
        devices.clear()
        held = 0
        taps = 0
    }

    @Synchronized fun used(id: Int) = id in devices
}

internal inline fun Controls.sampleFrames(fast: Boolean, running: () -> Boolean, advance: (Int, Boolean) -> Unit): Boolean {
    val count = if (fast) 2 else 1
    repeat(count) { index ->
        val keys = synchronized(this) {
            if (!running()) return false
            sample()
        }
        advance(keys, index == count - 1)
    }
    return true
}
