package dev.tvworkbench.remote

internal const val STANDBY_MINUTES = 15
internal const val WAKE_GUARD_MS = 3_000L

/** Keep only the latest window. A new destination cancels the whole sleep cycle. */
internal class WakePolicy {
    var foreground: String? = null
        private set
    var windowClass: String? = null
        private set
    var eligible = false
        private set
    private var asleepSince: Long? = null
    private var candidate = false
    private var wokeAt = 0L
    private var confirmed = false
    val waiting get() = candidate && asleepSince == null

    fun window(pkg: String?, source: String?, paneChange: Boolean = false, eligible: Boolean = false) {
        val valid = eligible && !paneChange && !source.isNullOrBlank() && !source.startsWith("android.") &&
            when (pkg) {
                null, "", "android", "com.android.systemui", "com.android.settings", "com.android.tv.settings",
                "com.google.android.tv.settings", "com.google.android.setupwizard", "com.android.provision",
                "com.sony.dtv.tvx", "com.sony.dtv.airplayapp", "com.google.android.apps.mediashell" -> false
                else -> true
            }
        if (!valid || pkg != foreground || source != windowClass) cancel()
        foreground = pkg
        windowClass = if (paneChange) null else source
        this.eligible = valid
        confirmed = waiting
    }

    fun screenOff(now: Long) {
        if (asleepSince != null) return
        asleepSince = now
        confirmed = false
        candidate = eligible
    }

    // Standby includes deep sleep; AccessibilityEvent timestamps use uptime instead.
    fun screenOn(now: Long, uptime: Long): Boolean {
        val start = asleepSince ?: return false
        asleepSince = null
        if (now - start < STANDBY_MINUTES * 60_000L) candidate = false
        wokeAt = uptime
        return candidate
    }

    fun checkEventTime(uptime: Long) {
        if (waiting && uptime - wokeAt !in 0L..WAKE_GUARD_MS) cancel()
    }

    fun cancel() {
        candidate = false
        confirmed = false
    }

    fun reset() {
        cancel()
        foreground = null
        windowClass = null
        eligible = false
        asleepSince = null
        wokeAt = 0L
    }

    fun takeHomeRequest(): Boolean {
        val pending = waiting && confirmed
        cancel()
        return pending
    }
}
