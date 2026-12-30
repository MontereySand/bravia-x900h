package dev.tvworkbench.remote

internal class AppsKeys {
    enum class Route { PASS, CONSUME, RELAY, CANCELED_RELEASE }

    private class Press(val downTime: Long, var relay: Boolean = true)
    private val owned = mutableMapOf<Int, Press>()
    val pending get() = owned.isNotEmpty()

    fun down(device: Int, time: Long, initial: Boolean, eligible: Boolean): Route {
        val press = owned[device]
        if (press?.downTime == time) return Route.CONSUME
        if (!initial || (press != null && time < press.downTime)) return Route.PASS
        if (!eligible) {
            owned.remove(device)
            return Route.PASS
        }
        owned[device] = Press(time)
        return Route.RELAY
    }

    fun up(device: Int, time: Long): Route {
        val press = owned[device] ?: return Route.PASS
        if (press.downTime != time) return Route.PASS
        owned.remove(device)
        return if (press.relay) Route.RELAY else Route.CANCELED_RELEASE
    }

    // A lost window invalidates the action, not ownership of the physical release.
    fun cancelRelay() = owned.values.forEach { it.relay = false }

    fun removeDevice(device: Int) = owned.remove(device) != null

    fun clear() = owned.clear()
}
