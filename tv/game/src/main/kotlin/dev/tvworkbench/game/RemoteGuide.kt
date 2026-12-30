package dev.tvworkbench.game

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.KeyEvent
import android.view.KeyEvent.*
import android.view.View
import android.view.ViewConfiguration

/** Only mounted while paused. Test presses never operate the game. */
internal abstract class ControlsGuide(context: Context) : View(context) {
    abstract fun record(event: KeyEvent, channel: Int = event.pressChannel): Boolean
    abstract fun clear()
}

internal class RemoteGuide(context: Context, private val advance: Boolean, private val remoteMap: RemoteMap) : ControlsGuide(context) {
    private val check = RemoteCheck()
    private val editor = RemoteEditor(remoteMap)
    private var held = emptySet<Int>()
    private var released = KEYCODE_UNKNOWN
    private var receipt = ""
    private val yellow = 0xffffd60a.toInt()
    private val blue = 0xff2288fa.toInt()
    private val red = 0xffff404c.toInt()
    private val green = 0xff34a156.toInt()
    private val muted = 0xffb0afba.toInt()
    private val active = 0xff57ffb0.toInt()
    private val recent = 0xffc5b9ff.toInt()
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
        letterSpacing = .05f
    }
    private val colors = intArrayOf(yellow, blue, red, green)
    private val hint get() = when {
        editor.cursor < 0 -> "HOLD OK TO REMAP     BACK TO RETURN"
        editor.first == editor.resetRow -> "OK TO RESET ALL     BACK TO CANCEL"
        editor.first < 0 -> "UP / DOWN     OK TO CHOOSE     BACK TO CANCEL"
        else -> "UP / DOWN     OK TO SWAP     BACK TO CANCEL"
    }

    init {
        isFocusable = true
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        describe()
    }

    private fun name(code: Int) = when (code) {
        KEYCODE_DPAD_CENTER -> "OK"
        KEYCODE_PERIOD, KEYCODE_NUMPAD_DOT -> "DOT"
        KEYCODE_ALL_APPS -> "APPS"
        else -> KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_").removePrefix("PROG_")
            .removePrefix("DPAD_").removePrefix("MEDIA_").replace('_', ' ')
    }

    private fun label(action: RemoteAction) = when (action) {
        RemoteAction.DOUBLE -> "HOLD 2×"
        RemoteAction.NORMAL -> "1× SPEED"
        RemoteAction.L, RemoteAction.R -> if (advance) action.name else "${action.name} (GBA)"
        else -> action.name
    }

    private fun action(code: Int): String {
        val key = remoteKey(code)
        for (row in RemoteAction.entries) if (row.key == key) return label(remoteMap[row])
        return when (remoteMap.button(code, advance)) {
            1 -> "B"
            4 -> "SELECT"
            8 -> "START"
            16, 32, 64, 128 -> "MOVE"
            256 -> "A"
            1024 -> "L"
            2048 -> "R"
            else -> when (shortcut(code, playing = true)) {
                Shortcut.MENU, Shortcut.BACK -> "MENU"
                else -> "UNMAPPED"
            }
        }
    }

    private fun describe() {
        val selection = when (editor.cursor) {
            -1 -> if (receipt.isNotEmpty()) receipt else "D-pad moves, OK A, Back B, Blue or Pause menu. " +
                RemoteAction.entries.joinToString { "${it.keyName} ${label(remoteMap[it])}" }
            editor.resetRow -> "Reset defaults"
            else -> RemoteAction.entries[editor.cursor].let { "${it.keyName}: ${label(remoteMap[it])}" }
        }
        contentDescription = "$selection. $hint"
        invalidate()
    }

    override fun record(event: KeyEvent, channel: Int): Boolean {
        val down = event.action == ACTION_DOWN
        if (down && event.repeatCount != 0 || !down && event.action != ACTION_UP) return false
        val code = event.keyCode
        if (!check.key(event.deviceId, code, event.downTime, down, event.isCanceled, channel)) return false
        held = check.held
        released = if (down || event.isCanceled) KEYCODE_UNKNOWN else remoteKey(code)
        receipt = when {
            held.isNotEmpty() -> held.joinToString(" + ") { "${name(it)}   ${action(it)}" }
            event.isCanceled -> ""
            else -> "${name(code)}   ${action(code)}"
        }
        if (!down && !event.isCanceled) {
            val first = editor.first
            val cursor = editor.cursor
            val longPress = event.eventTime - event.downTime >= ViewConfiguration.getLongPressTimeout()
            if (editor.release(code, longPress)) return true
            if (cursor >= 0 && editor.cursor < 0) receipt = when {
                code == KEYCODE_BACK || code == KEYCODE_ESCAPE -> ""
                first == editor.resetRow -> "DEFAULTS RESTORED"
                first == cursor -> "NO CHANGE"
                else -> "SWAPPED   ${RemoteAction.entries[first].keyName}   +   ${RemoteAction.entries[cursor].keyName}"
            }
        }
        describe()
        return false
    }

    override fun clear() {
        check.clear()
        editor.clear()
        held = emptySet()
        released = KEYCODE_UNKNOWN
        receipt = ""
        describe()
    }

    private fun Canvas.text(value: String, x: Float, y: Float, size: Float, color: Int, maxWidth: Float) {
        ink.color = color
        ink.textSize = size
        val length = ink.measureText(value)
        if (length > maxWidth) ink.textSize = size * maxWidth / length
        drawText(value, x, y, ink)
    }

    private fun Canvas.lead(x: Float, y: Float, endY: Float, key: Int, title: String,
                            tint: Int = Color.WHITE, row: Int = -2) {
        val focused = editor.cursor == row
        val color = when {
            focused -> active
            editor.first == row -> recent
            editor.cursor >= 0 -> muted
            held.any { remoteKey(it) == key } -> active
            released == key -> recent
            else -> tint
        }
        val side = if (x < 360f) -1f else 1f
        val elbow = 360f + side * 103f
        ink.color = color
        ink.strokeWidth = if (focused) 2.5f else 1.4f
        drawLine(x, y, elbow, endY, ink)
        drawLine(elbow, endY, 360f + side * 145f, endY, ink)
        drawCircle(x, y, 2.3f, ink)
        val center = 360f + side * 216f
        if (focused || editor.first == row) drawRoundRect(center - 65, endY - 15, center + 65, endY + 15, 4f, 4f, ink)
        text(title, center, endY + 7, 21f, if (focused || editor.first == row) Color.BLACK else color, 119f)
    }

    private fun Canvas.binding(row: RemoteAction, x: Float, y: Float, endY: Float, tint: Int = Color.WHITE) {
        lead(x, y, endY, row.key, label(remoteMap[row]), tint, row.ordinal)
    }

    override fun onDraw(c: Canvas) {
        val scale = minOf(width / 720f, height / 460f)
        c.translate(width / 2f - 360f * scale, height / 2f - 230f * scale)
        c.scale(scale, scale)
        ink.color = 0xff17202a.toInt()
        c.drawRoundRect(292f, 10f, 428f, 411f, 22f, 22f, ink)
        for (i in colors.indices) {
            ink.color = colors[i]
            val x = 315f + i * 30
            c.drawRoundRect(x - 12, 70f, x + 12, 84f, 6f, 6f, ink)
        }
        ink.color = 0xff475665.toInt()
        c.drawCircle(360f, 178f, 38f, ink)
        ink.color = 0xff17202a.toInt()
        c.drawCircle(360f, 178f, 16f, ink)
        c.text("▲", 360f, 155f, 12f, Color.WHITE, 14f)
        c.text("▼", 360f, 209f, 12f, Color.WHITE, 14f)
        c.text("‹", 333f, 183f, 16f, Color.WHITE, 14f)
        c.text("›", 387f, 183f, 16f, Color.WHITE, 14f)
        c.text("BACK", 329f, 228f, 12f, Color.WHITE, 34f)
        c.text("REW", 325f, 360f, 12f, Color.WHITE, 24f)
        c.text("FF", 395f, 360f, 12f, Color.WHITE, 22f)
        c.text("II", 360f, 388f, 15f, Color.WHITE, 16f)
        ink.style = Paint.Style.STROKE
        ink.strokeWidth = 1.7f
        for (i in -1..1) {
            ink.color = if (i == 0) 0xff474851.toInt() else Color.WHITE
            c.drawCircle(360f + i * 40f, 35f, 16f, ink)
        }
        ink.style = Paint.Style.FILL
        c.drawCircle(320f, 35f, 2.8f, ink)
        c.text("0", 360f, 41f, 17f, muted, 18f)
        c.text("APPS", 400f, 39f, 11f, Color.WHITE, 25f)
        c.text("OK", 360f, 183f, 13f, Color.WHITE, 23f)
        c.binding(RemoteAction.L, 304f, 35f, 27f)
        c.binding(RemoteAction.R, 416f, 35f, 27f)
        c.binding(RemoteAction.SELECT, 302f, 77f, 72f, yellow)
        c.binding(RemoteAction.START, 418f, 77f, 72f, green)
        c.lead(345f, 83f, 117f, KEYCODE_PROG_BLUE, "MENU", blue)
        c.binding(RemoteAction.B, 375f, 83f, 117f, red)
        c.lead(323f, 178f, 168f, KEYCODE_DPAD_LEFT, "MOVE")
        c.lead(376f, 178f, 168f, KEYCODE_DPAD_CENTER, "A")
        c.lead(310f, 223f, 223f, KEYCODE_BACK, "B")
        c.binding(RemoteAction.NORMAL, 312f, 356f, 345f)
        c.binding(RemoteAction.DOUBLE, 408f, 356f, 345f)
        c.lead(369f, 383f, 389f, KEYCODE_MEDIA_PAUSE, "MENU")
        if (editor.cursor >= 0) {
            if (editor.first < 0 || editor.first == editor.resetRow) {
                val selected = editor.cursor == editor.resetRow
                c.text("RESET ALL", 576f, 275f, 19f, if (selected) active else muted, 160f)
            }
        } else if (receipt.isNotEmpty()) {
            c.text(receipt, 144f, 287f, 18f, if (held.isEmpty()) recent else active, 248f)
        }
        c.text(hint, 360f, 450f, 17f, if (editor.cursor < 0) muted else active, 690f)
    }
}
