package dev.tvworkbench.remote

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView

class Setup : Activity() {
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (24 * resources.displayMetrics.density).toInt()
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(0xff000000.toInt())
            setPadding(2 * pad, pad, 2 * pad, pad)
        }
        status = TextView(this).apply {
            textSize = 24f
            setPadding(0, 0, 0, pad)
        }
        panel.addView(status)
        val options = getSharedPreferences(OPTIONS, MODE_PRIVATE)
        fun option(key: String, label: String) {
            panel.addView(Switch(this).apply {
                text = label
                textSize = 19f
                isFocusable = true
                minHeight = 3 * pad
                setPadding(pad, 0, pad, 0)
                isChecked = options.getBoolean(key, key == AFTER_STANDBY)
                setOnCheckedChangeListener { _, checked -> options.edit().putBoolean(key, checked).apply() }
            }, 24 * pad, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        option(AFTER_STANDBY, "Return Home after $STANDBY_MINUTES minutes in standby")
        option(GAME_APPS, "Use Apps in Game Boy")
        panel.addView(TextView(this).apply {
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(0, pad, 0, pad)
            text = "Return applies when the same TV app screen resumes. A detected key cancels it.\nGame Boy also accepts 4 and 6. Both options require TV Remote in Accessibility."
        })
        panel.addView(Button(this).apply {
            text = "Accessibility settings"
            isAllCaps = false
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        })
        setContentView(panel)
    }

    override fun onResume() {
        super.onResume()
        val services = getSystemService(AccessibilityManager::class.java)
            .getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        val enabled = services.any { it.resolveInfo.serviceInfo.packageName == packageName }
        status.text = if (enabled) "TV Remote" else "TV Remote is off in Accessibility"
    }
}
