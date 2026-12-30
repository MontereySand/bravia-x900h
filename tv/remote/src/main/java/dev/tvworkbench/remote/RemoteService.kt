package dev.tvworkbench.remote

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.hardware.input.InputManager
import android.media.tv.TvInputService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.service.dreams.DreamService
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

internal const val OPTIONS = "options"
internal const val AFTER_STANDBY = "afterStandby"
internal const val GAME_APPS = "gameApps"

class RemoteService : AccessibilityService(), SharedPreferences.OnSharedPreferenceChangeListener {
    private val options by lazy { getSharedPreferences(OPTIONS, MODE_PRIVATE) }
    private var returnEnabled = false
    private var gameEnabled = false
    private val wake = WakePolicy()
    private val apps = AppsKeys()
    private val handler = Handler(Looper.getMainLooper())
    private val inputDevices = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = Unit
        override fun onInputDeviceChanged(deviceId: Int) = Unit
        override fun onInputDeviceRemoved(deviceId: Int) {
            if (apps.removeDevice(deviceId)) updateKeys()
        }
    }
    private var registered = false
    private var inPlayer = false

    private fun eligibleActivity(pkg: String?, source: String?): Boolean {
        if (pkg.isNullOrBlank() || pkg == packageName || source.isNullOrBlank() ||
            source.startsWith("android.")) return false
        val pm = packageManager
        return try {
            val launch = pm.getLeanbackLaunchIntentForPackage(pkg)?.component ?: return false
            val window = ComponentName(pkg, source)
            if (launch.packageName != pkg) return false
            if (window != launch) {
                val activity = pm.getActivityInfo(window, 0)
                if (activity.packageName != pkg || activity.name != source) return false
            }
            // Scope every query to this one app. A channel provider alone isn't a TV input.
            val main = Intent(Intent.ACTION_MAIN).setPackage(pkg)
            pm.queryIntentActivities(main.addCategory(Intent.CATEGORY_HOME), 0).isEmpty() &&
                pm.queryIntentActivities(Intent(Settings.ACTION_SETTINGS).setPackage(pkg), 0).isEmpty() &&
                pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).setPackage(pkg)
                    .addCategory("android.intent.category.SETUP_WIZARD"), 0).isEmpty() &&
                pm.queryIntentServices(Intent(TvInputService.SERVICE_INTERFACE).setPackage(pkg), 0).isEmpty() &&
                pm.queryIntentServices(Intent(DreamService.SERVICE_INTERFACE).setPackage(pkg), 0).isEmpty()
        } catch (_: PackageManager.NameNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    private val goHome = Runnable {
        val confirmed = wake.takeHomeRequest()
        updateKeys()
        if (!confirmed || !returnEnabled || !getSystemService(PowerManager::class.java).isInteractive ||
            getSystemService(KeyguardManager::class.java).isKeyguardLocked ||
            !eligibleActivity(wake.foreground, wake.windowClass)) return@Runnable
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val target = try {
            packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)
        } catch (_: SecurityException) {
            return@Runnable
        }
        if (target?.activityInfo?.packageName == "dev.tvworkbench.home") performGlobalAction(GLOBAL_ACTION_HOME)
    }

    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val now = SystemClock.elapsedRealtime()
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    inPlayer = false
                    handler.removeCallbacks(goHome)
                    if (returnEnabled) wake.screenOff(now)
                    updateKeys()
                }
                Intent.ACTION_SCREEN_ON -> if (returnEnabled && wake.screenOn(now, SystemClock.uptimeMillis())) {
                    // Give a dedicated app key, CEC or a receiver window priority over Home.
                    updateKeys()
                    handler.postDelayed(goHome, WAKE_GUARD_MS)
                }
            }
        }
    }

    override fun onServiceConnected() {
        if (registered) return
        options.registerOnSharedPreferenceChangeListener(this)
        onSharedPreferenceChanged(options, null)
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_SCREEN_ON) }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screen, filter, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(screen, filter)
        getSystemService(InputManager::class.java).registerInputDeviceListener(inputDevices, handler)
        registered = true
    }

    override fun onSharedPreferenceChanged(prefs: SharedPreferences, key: String?) {
        val wasEnabled = returnEnabled
        returnEnabled = prefs.getBoolean(AFTER_STANDBY, true)
        gameEnabled = prefs.getBoolean(GAME_APPS, false)
        if (wasEnabled && !returnEnabled) reset() else updateKeys()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString()
            val source = event.className?.toString()
            val wasWaiting = wake.waiting
            if (returnEnabled) {
                val paneChange = event.contentChangeTypes and (
                    AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_APPEARED or
                        AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_DISAPPEARED
                ) != 0
                wake.checkEventTime(event.eventTime)
                val activity = if (event.isFullScreen || paneChange) source else null
                val eligible = !paneChange && if (wake.foreground == pkg && wake.windowClass == activity) {
                    wake.eligible
                } else {
                    eligibleActivity(pkg, activity)
                }
                wake.window(pkg, activity, paneChange = paneChange, eligible = eligible)
                if (wasWaiting && !wake.waiting) handler.removeCallbacks(goHome)
            }
            val player = pkg == "dev.tvworkbench.game" && source == "dev.tvworkbench.game.GameActivity" &&
                packageManager.checkSignatures(packageName, pkg) == PackageManager.SIGNATURE_MATCH
            if (player != inPlayer || wasWaiting != wake.waiting) {
                inPlayer = player
                updateKeys()
            }
        }
    }

    private fun updateKeys() {
        val relay = inPlayer && gameEnabled
        if (!relay) apps.cancelRelay()
        val enabled = wake.waiting || relay || apps.pending
        val info = serviceInfo ?: return
        if (enabled == (info.flags and FLAG_REQUEST_FILTER_KEY_EVENTS != 0)) return
        info.flags = if (enabled) info.flags or FLAG_REQUEST_FILTER_KEY_EVENTS
                     else info.flags and FLAG_REQUEST_FILTER_KEY_EVENTS.inv()
        serviceInfo = info
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val wasWaiting = wake.waiting
        wake.cancel()
        if (wasWaiting) handler.removeCallbacks(goHome)
        val pending = apps.pending
        // Android consumes ALL_APPS before dispatch to the foreground activity.
        val route = if (event.keyCode != KeyEvent.KEYCODE_ALL_APPS) AppsKeys.Route.PASS else when (event.action) {
            KeyEvent.ACTION_DOWN -> apps.down(event.deviceId, event.downTime,
                initial = event.repeatCount == 0 && !event.isCanceled, eligible = inPlayer && gameEnabled)
            KeyEvent.ACTION_UP -> apps.up(event.deviceId, event.downTime)
            else -> AppsKeys.Route.PASS
        }
        if (wasWaiting || pending != apps.pending) updateKeys()
        val relay = when (route) {
            AppsKeys.Route.RELAY -> event
            AppsKeys.Route.CANCELED_RELEASE -> KeyEvent.changeFlags(event, event.flags or KeyEvent.FLAG_CANCELED)
            else -> null
        }
        if (relay != null) {
            sendBroadcast(Intent("dev.tvworkbench.game.APPS").setPackage("dev.tvworkbench.game").putExtra("key", relay))
        }
        return route != AppsKeys.Route.PASS
    }

    private fun reset() {
        handler.removeCallbacks(goHome)
        wake.reset()
        inPlayer = false
        updateKeys()
    }

    override fun onInterrupt() = reset()

    private fun disconnect() {
        if (!registered) return
        apps.clear()
        reset()
        getSystemService(InputManager::class.java).unregisterInputDeviceListener(inputDevices)
        options.unregisterOnSharedPreferenceChangeListener(this)
        unregisterReceiver(screen)
        registered = false
    }

    override fun onUnbind(intent: Intent): Boolean {
        disconnect()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        disconnect()
        super.onDestroy()
    }
}
