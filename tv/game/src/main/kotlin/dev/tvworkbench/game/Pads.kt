package dev.tvworkbench.game

import android.content.Context
import android.content.SharedPreferences
import android.view.InputDevice
import android.view.KeyEvent.*

internal enum class PadFamily { PLAYSTATION, XBOX, GENERIC }

internal enum class PadModel(val family: PadFamily, val label: String) {
    PS4(PadFamily.PLAYSTATION, "PS4"), PS5(PadFamily.PLAYSTATION, "PS5"),
    XBOX(PadFamily.XBOX, "XBOX"), ONE(PadFamily.XBOX, "XBOX ONE"), SERIES(PadFamily.XBOX, "XBOX SERIES"),
    GENERIC(PadFamily.GENERIC, "GAMEPAD")
}

internal fun padModel(sources: Int, virtual: Boolean, keyboard: Int, vendor: Int, product: Int, name: String): PadModel? {
    if (virtual || keyboard == InputDevice.KEYBOARD_TYPE_ALPHABETIC) return null
    if (sources and InputDevice.SOURCE_GAMEPAD != InputDevice.SOURCE_GAMEPAD &&
        sources and InputDevice.SOURCE_JOYSTICK != InputDevice.SOURCE_JOYSTICK) return null

    // Composite controllers can expose separate Android devices with the same VID/PID.
    val label = name.uppercase().replace(" ", "").replace("-", "")
    if ("REMOTE" in label || "KEYBOARD" in label || "SENSOR" in label || "TOUCHPAD" in label ||
        "MOUSE" in label || "BRAVIA" in label || label.startsWith("RMT")) return null
    when (vendor) {
        0x054c -> when (product) {
            0x05c4, 0x09cc, 0x0ba0 -> return PadModel.PS4
            0x0ce6, 0x0df2 -> return PadModel.PS5
        }
        0x045e -> when (product) {
            0x0b12, 0x0b13 -> return PadModel.SERIES
            0x02d1, 0x02dd, 0x02e0, 0x02e3, 0x02ea, 0x02fd, 0x0b00, 0x0b05,
            0x0b0a, 0x0b0c, 0x0b20, 0x0b21, 0x0b22 -> return PadModel.ONE
            0x0202, 0x0285, 0x0287, 0x0288, 0x0289, 0x028e, 0x028f, 0x0291, 0x02a9, 0x0719 -> return PadModel.XBOX
        }
    }
    return when {
        "DUALSENSE" in label || "PS5" in label || "PLAYSTATION5" in label -> PadModel.PS5
        "DUALSHOCK4" in label || "PS4" in label || "PLAYSTATION4" in label -> PadModel.PS4
        (vendor == 0x054c || "SONY" in label) && label.endsWith("WIRELESSCONTROLLER") -> PadModel.PS4
        "XBOXSERIES" in label -> PadModel.SERIES
        "XBOXONE" in label -> PadModel.ONE
        "XBOX" in label -> PadModel.XBOX
        else -> PadModel.GENERIC
    }
}

internal enum class PadKey(val code: Int) {
    SOUTH(KEYCODE_BUTTON_A), EAST(KEYCODE_BUTTON_B), WEST(KEYCODE_BUTTON_X), NORTH(KEYCODE_BUTTON_Y),
    L1(KEYCODE_BUTTON_L1), R1(KEYCODE_BUTTON_R1), SELECT(KEYCODE_BUTTON_SELECT), START(KEYCODE_BUTTON_START),
    L2(KEYCODE_BUTTON_L2), R2(KEYCODE_BUTTON_R2), L3(KEYCODE_BUTTON_THUMBL), R3(KEYCODE_BUTTON_THUMBR)
}

internal fun padKey(code: Int): PadKey? {
    for (key in PadKey.entries) if (key.code == code) return key
    return null
}

internal enum class PadAction(val defaultKey: PadKey) {
    A(PadKey.SOUTH), B(PadKey.EAST), SELECT(PadKey.WEST), START(PadKey.NORTH),
    L(PadKey.L1), R(PadKey.R1), SPEED(PadKey.SELECT), PAUSE(PadKey.START)
}

internal class PadMap(saved: String?, private val save: (String?) -> Unit) {
    private val actions = arrayOfNulls<PadAction>(PadKey.entries.size)

    init {
        if (saved == null || !restore(saved)) defaults()
    }

    private fun restore(saved: String): Boolean {
        // Physical key order. 2.3 named each action by its default key; empty slots are new.
        val names = saved.split(',', limit = actions.size + 1)
        val legacy = names.size == PadAction.entries.size
        if (!legacy && names.size != actions.size) return false
        if (names.count { it.isNotEmpty() } != PadAction.entries.size) return false
        for (action in PadAction.entries) {
            val index = names.indexOf(if (legacy) action.defaultKey.name else action.name)
            if (index < 0) return false
            actions[index] = action
        }
        return true
    }

    private fun defaults() {
        actions.fill(null)
        for (action in PadAction.entries) actions[action.defaultKey.ordinal] = action
    }

    operator fun get(key: PadKey) = actions[key.ordinal]

    fun keyFor(action: PadAction) = PadKey.entries[actions.indexOf(action)]

    fun assign(action: PadAction, key: PadKey) {
        val old = keyFor(action)
        if (old == key) return
        actions[old.ordinal] = this[key]
        actions[key.ordinal] = action
        save(actions.joinToString(",") { it?.name.orEmpty() })
    }

    fun reset() {
        defaults()
        save(null)
    }
}

internal class PadAxes {
    val pressed = LongArray(4)
    var directions = 0
        private set
    private var stick = 0

    private fun axis(value: Float, negative: Int, positive: Int, held: Int) = when {
        value <= -.55f || (value <= -.35f && held and negative != 0) -> negative
        value >= .55f || (value >= .35f && held and positive != 0) -> positive
        else -> 0
    }

    fun update(x: Float, y: Float, hatX: Float, hatY: Float): Int {
        // A hat press takes priority but must never latch a resting stick.
        stick = axis(x, 64, 128, stick) or axis(y, 16, 32, stick)
        val hat = axis(hatX, 64, 128, 0) or axis(hatY, 16, 32, 0)
        directions = if (hat != 0) hat else stick
        return directions
    }

    fun clear() {
        stick = 0
        directions = 0
    }
}

internal data class PadDevice(
    val id: Int, val descriptor: String, val model: PadModel, val hidOrder: Boolean = false,
    val analogLeft: Boolean = false, val analogRight: Boolean = false
)

internal data class Pad(
    val device: PadDevice, val occurrence: Int, val number: Int, val map: PadMap,
    val axes: PadAxes = PadAxes(), val triggers: LongArray = LongArray(2)
) {
    val id get() = device.id
    val family get() = device.model.family
    val name get() = device.model.label

    fun clearMotion() {
        axes.clear()
        triggers.fill(0)
    }
}

internal class Pads(private val mapFor: (String) -> PadMap) {
    constructor(context: Context) : this(context.getSharedPreferences("shelf", Context.MODE_PRIVATE))
    private constructor(prefs: SharedPreferences) : this({ key ->
        val saved = try { prefs.getString(key, null) } catch (_: ClassCastException) { null }
        PadMap(saved) { prefs.edit().putString(key, it).apply() }
    })

    var connected: List<Pad> = emptyList()
        private set

    operator fun get(id: Int): Pad? = connected.firstOrNull { it.id == id }

    fun refresh(): Boolean {
        val devices = ArrayList<PadDevice>()
        val ids = InputDevice.getDeviceIds()
        ids.sort()
        for (id in ids) {
            val d = InputDevice.getDevice(id) ?: continue
            val model = padModel(d.sources, d.isVirtual, d.keyboardType, d.vendorId, d.productId, d.name) ?: continue
            // Some TVs advertise the built-in keypad as GAMEPAD as well as DPAD.
            if (model == PadModel.GENERIC && !d.supportsSource(InputDevice.SOURCE_JOYSTICK)) continue
            val keys = d.hasKeys(KEYCODE_BUTTON_A, KEYCODE_BUTTON_B, KEYCODE_BUTTON_C, KEYCODE_BUTTON_Z,
                KEYCODE_BUTTON_L1, KEYCODE_BUTTON_R1, KEYCODE_BUTTON_L2, KEYCODE_BUTTON_R2)
            if (!keys[0] || !keys[1]) continue
            val rawSony = model.family == PadFamily.PLAYSTATION && keys[2] && keys[3]
            // Some controllers send both a button and an axis for one trigger pull.
            val trigger = if (rawSony) 4 else 6
            devices.add(PadDevice(id, d.descriptor, model, rawSony, !keys[trigger], !keys[trigger + 1]))
        }
        return refresh(devices)
    }

    fun refresh(devices: List<PadDevice>): Boolean {
        if (connected.size == devices.size && connected.all { it.device in devices }) return false
        val next = ArrayList<Pad>(devices.size)
        // Keep a survivor's preference slot even when its display number changes.
        for (pad in connected) if (pad.device in devices) {
            val number = next.size + 1
            next.add(if (pad.number == number) pad else pad.copy(number = number))
        }
        for (device in devices) {
            if (next.any { it.device == device }) continue
            var slot = 1
            while (next.any { it.device.descriptor == device.descriptor && it.occurrence == slot }) slot++
            val hash = sha().digest(device.descriptor.toByteArray()).hex()
            next.add(Pad(device, slot, next.size + 1, mapFor("pad.$hash.$slot")))
        }
        connected = next
        return true
    }
}
