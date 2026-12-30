package dev.tvworkbench.game

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.KeyEvent
import android.view.KeyEvent.*
import dev.tvworkbench.game.PadKey.*

internal fun padDrawing(family: PadFamily): Int = when (family) {
    PadFamily.PLAYSTATION -> R.drawable.pad_playstation
    PadFamily.XBOX -> R.drawable.pad_xbox
    PadFamily.GENERIC -> R.drawable.pad_generic
}

// Route leaders in the artwork's 24-unit viewport. A null key is a fixed movement control.
private class Pin(val key: PadKey?, val name: String, val x: Float, val y: Float,
                  val endX: Float, val endY: Float, val bendX: Float = x, val bendY: Float = y)

private fun face(key: PadKey, name: String, x: Float, y: Float, row: Float, bend: Float = 20.7f) =
    Pin(key, name, x, y, 22.65f, row, bend, row)

private fun top(key: PadKey, name: String, x: Float, y: Float, column: Float) =
    Pin(key, name, x, y, column, 4.7f)

private fun move(name: String, x: Float, y: Float) = Pin(null, name, x, y, 1.35f, y)

private val playstation = arrayOf(
    face(NORTH, "Triangle", 18.65f, 7.44f, 6.3f), face(EAST, "Circle", 20.33f, 9.5f, 9.5f),
    face(SOUTH, "Cross", 18.7f, 11.47f, 12.65f), face(WEST, "Square", 16.67f, 10.26f, 15.8f, 18.15f),
    top(L1, "L1", 6.45f, 6.08f, 5.9f), top(R1, "R1", 17.55f, 6.08f, 18.1f),
    top(L2, "L2", 5.12f, 6.06f, 1.9f), top(R2, "R2", 18.88f, 6.06f, 22.1f),
    top(SELECT, "Share or Create", 7.57f, 7.48f, 9.95f), top(START, "Options", 16.43f, 7.48f, 14.05f),
    move("D-pad", 4.4f, 9.5f), move("Left stick", 8.12f, 12.44f),
    Pin(L3, "Left stick click", 8.88f, 13.2f, 8.88f, 17.8f), Pin(R3, "Right stick click", 15.12f, 13.2f, 15.12f, 17.8f)
)
private val xbox = arrayOf(
    face(NORTH, "Y", 17.69f, 7.66f, 6.4f), face(EAST, "B", 19.34f, 9.6f, 9.6f),
    face(SOUTH, "A", 17.72f, 11.5f, 12.8f), face(WEST, "X", 15.75f, 10.29f, 16f, 18.35f),
    top(L1, "LB", 7.4f, 5.77f, 5.9f), top(R1, "RB", 16.6f, 5.77f, 18.1f),
    top(L2, "LT", 6.08f, 5.92f, 1.9f), top(R2, "RT", 17.92f, 5.92f, 22.1f),
    top(SELECT, "View", 10.51f, 9.13f, 9.95f), top(START, "Menu", 13.49f, 9.13f, 14.05f),
    move("Left stick", 6.12f, 9.5f), move("D-pad", 7.75f, 12.85f),
    Pin(L3, "Left stick click", 6.87f, 10.25f, 7.4f, 17.8f), Pin(R3, "Right stick click", 14.68f, 13.52f, 15f, 17.8f)
)
private val generic = arrayOf(
    face(NORTH, "Y", 17.87f, 9.63f, 8f), face(EAST, "B", 19.8f, 11.9f, 11.9f),
    face(SOUTH, "A", 17.9f, 14.13f, 14.95f), face(WEST, "X", 15.6f, 12.7f, 17.5f, 17.1f),
    top(L1, "L1", 7f, 6.45f, 5.9f), top(R1, "R1", 17f, 6.45f, 18.1f),
    top(L2, "L2", 5.4f, 6.2f, 1.9f), top(R2, "R2", 18.6f, 6.2f, 22.1f),
    top(SELECT, "Select", 10.6f, 11.75f, 9.95f), top(START, "Start", 13.4f, 11.75f, 14.05f),
    move("D-pad", 4.2f, 11.9f), move("Left stick", 9.3f, 14.25f),
    Pin(L3, "Left stick click", 9.8f, 14.75f, 9f, 17.8f), Pin(R3, "Right stick click", 14.2f, 14.75f, 15f, 17.8f)
)

private fun label(action: PadAction) = if (action == PadAction.SPEED) "Hold 2×" else action.name

private fun direction(code: Int) = when (code) {
    KEYCODE_DPAD_LEFT -> "Left"
    KEYCODE_DPAD_RIGHT -> "Right"
    KEYCODE_DPAD_UP -> "Up"
    KEYCODE_DPAD_DOWN -> "Down"
    else -> ""
}

internal class PadGuide(context: Context, private val advance: Boolean, pads: List<Pad>, initialId: Int) : ControlsGuide(context) {
    private val active = 0xff57ffb0.toInt()
    private val recent = 0xffc5b9ff.toInt()
    private val muted = 0xffb0afba.toInt()
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
        letterSpacing = .04f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val leader = Path()
    private val remote = RemoteCheck()
    private val single = pads.size == 1
    private val unit = if (single) 22 else 14
    private val centerY = if (single) 228 else 232
    private fun x(value: Float) = (value - 12) * unit
    private fun y(value: Float) = centerY + (value - 12) * unit
    private val panels = pads.map { Panel(it) }
    private var selected = panels.indexOfFirst { it.pad.id == initialId }.coerceAtLeast(0)
    private var page = selected / 2
    private val pages = (panels.size + 1) / 2
    private val heading = if (single) "1 CONTROLLER" else "${panels.size} CONTROLLERS"

    private inner class Panel(val pad: Pad) {
        val drawing = context.getDrawable(padDrawing(pad.family))!!.apply {
            setBounds(-12 * unit, centerY - 12 * unit, 12 * unit, centerY + 12 * unit)
        }
        val pins = when (pad.family) {
            PadFamily.PLAYSTATION -> playstation
            PadFamily.XBOX -> xbox
            PadFamily.GENERIC -> generic
        }
        val editor = PadEditor(pad, advance)
        val number = "#${pad.number}"
        val south = pins.first { it.key == SOUTH }.name
        val east = pins.first { it.key == EAST }.name
        val options = pins.first { it.key == START }.name

        fun binding(key: PadKey) = pad.map[key]?.takeIf { it in editor.actions }
    }

    init {
        isFocusable = true
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        describe()
    }

    private fun describe() {
        contentDescription = buildString {
            append(heading)
            if (pages > 1) append(". Remote left or right, page ${page + 1} of $pages")
            for (i in page * 2 until minOf(page * 2 + 2, panels.size)) with(panels[i]) {
                append(". Controller ${pad.number}, ${pad.name}. ")
                val action = editor.action
                val idle = editor.held.isEmpty() && editor.released == KEYCODE_UNKNOWN
                if (!editor.editing) {
                    if (editor.restored) append("Defaults restored. ")
                    for (pin in pins) {
                        val key = pin.key ?: continue
                        if (idle || key.code in editor.held || key.code == editor.released) {
                            val bound = binding(key)
                            if (!idle || bound != null) append("${pin.name}: ${bound?.name ?: "not assigned"}. ")
                        }
                    }
                    if (idle) append("D-pad and left stick: Move. ")
                    else {
                        for (code in editor.held) append(direction(code)).append(' ')
                        append(direction(editor.released)).append(' ')
                    }
                    append("$south to edit. $east or $options to return")
                } else if (editor.capturing) {
                    append("Press a button for ${action!!.name}. Remote Back or Blue to cancel")
                } else if (editor.confirming) {
                    append("Restore defaults? $south to reset. $east to cancel")
                } else {
                    if (action == null) append("Defaults. ")
                    else append("${action.name}: ${pins.first { it.key == pad.map.keyFor(action) }.name}. ")
                    append("D-pad to choose. $south to confirm. $east to cancel")
                }
            }
        }
        invalidate()
    }

    override fun record(event: KeyEvent, channel: Int): Boolean {
        if (event.action != ACTION_DOWN && event.action != ACTION_UP) return false
        val down = event.action == ACTION_DOWN
        if (down && (event.isCanceled || event.repeatCount != 0)) return false
        val code = event.keyCode
        val index = panels.indexOfFirst { it.pad.id == event.deviceId }
        if (index < 0) {
            val exit = code == KEYCODE_BACK || code == KEYCODE_PROG_BLUE || code == KEYCODE_ESCAPE
            if (!exit && (pages < 2 || (code != KEYCODE_DPAD_LEFT && code != KEYCODE_DPAD_RIGHT))) return false
            if (!remote.key(event.deviceId, code, event.downTime, down, event.isCanceled, channel) || down || event.isCanceled) return false
            if (exit) {
                val editing = if (panels[selected].editor.editing) selected else panels.indexOfFirst { it.editor.editing }
                if (editing < 0) return true
                panels[editing].editor.clear()
                selected = editing
                page = editing / 2
            } else {
                page = (page + if (code == KEYCODE_DPAD_LEFT) pages - 1 else 1) % pages
                selected = page * 2
            }
        } else {
            if (padKey(code) == null && direction(code).isEmpty()) return false
            if (down) {
                selected = index
                page = index / 2
            }
            if (panels[index].editor.key(code, event.downTime, down, event.isCanceled, channel)) return true
        }
        describe()
        return false
    }

    override fun clear() {
        remote.clear()
        panels.forEach { it.editor.clear() }
        describe()
    }

    private fun Canvas.text(value: String, cx: Float, cy: Float, size: Float, color: Int, width: Float = Float.MAX_VALUE) {
        ink.textSize = size
        ink.color = color
        if (width < Float.MAX_VALUE) {
            val length = ink.measureText(value)
            if (length > width) ink.textSize = size * width / length
        }
        drawText(value, cx, cy + ink.textSize * .36f, ink)
    }

    private fun Canvas.pin(pin: Pin, value: String?, tint: Int?) = with(pin) {
        if (value == null && tint == null) return@with
        val px = x(pin.x)
        val py = y(pin.y)
        val ex = x(endX)
        val ey = y(endY)
        val radius = if (single) 3f else 2.4f
        if (value != null) {
            leader.rewind()
            leader.moveTo(px, py)
            if (bendX != pin.x || bendY != pin.y) leader.lineTo(x(bendX), y(bendY))
            leader.lineTo(ex, ey)
            ink.style = Paint.Style.STROKE
            ink.strokeWidth = if (tint == null) 1.25f else 2f
            ink.color = tint ?: 0xff979cad.toInt()
            drawPath(leader, ink)
            ink.style = Paint.Style.FILL
            val size = if (single) 18f else 15f
            val color = tint ?: Color.WHITE
            when {
                endX < 1.5f || endX > 22.5f -> {
                    val side = if (endX < 12f) -1 else 1
                    ink.textAlign = if (side < 0) Paint.Align.RIGHT else Paint.Align.LEFT
                    text(value, ex + 9f * side, ey, size, color, if (single) 100f else 69f)
                    ink.textAlign = Paint.Align.CENTER
                }
                else -> text(value, ex, ey + if (endY < 12f) -16f else 16f, size, color, unit * 3.7f)
            }
        }
        ink.color = Color.BLACK
        drawCircle(px, py, radius + 1.25f, ink)
        ink.color = tint ?: Color.WHITE
        drawCircle(px, py, radius, ink)
        if (tint != null) {
            ink.style = Paint.Style.STROKE
            ink.strokeWidth = 1.5f
            drawCircle(px, py, radius + 3.5f, ink)
            ink.style = Paint.Style.FILL
        }
    }

    private fun Canvas.command(ps: Boolean, confirm: Boolean, title: String, cx: Float, cy: Float) {
        val color = if (confirm) active else muted
        ink.strokeWidth = 2f
        ink.color = when {
            !confirm -> 0xffff6269.toInt()
            ps -> 0xff55acff.toInt()
            else -> active
        }
        if (ps) {
            if (confirm) {
                drawLine(cx - 6, cy - 6, cx + 6, cy + 6, ink)
                drawLine(cx + 6, cy - 6, cx - 6, cy + 6, ink)
            } else {
                ink.style = Paint.Style.STROKE
                drawCircle(cx, cy, 7f, ink)
                ink.style = Paint.Style.FILL
            }
        } else {
            drawCircle(cx, cy, 10f, ink)
            text(if (confirm) "A" else "B", cx, cy, 14f, Color.BLACK)
        }
        ink.textAlign = Paint.Align.LEFT
        text(title, cx + 19, cy, 16f, color)
        ink.textAlign = Paint.Align.CENTER
    }

    private fun Canvas.menu(panel: Panel) = with(panel.editor) {
        val cy = if (single) 420f else 390f
        when {
            capturing -> {
                text("PRESS A BUTTON FOR ${label(action!!)}", 0f, cy, 18f, active)
                text("BACK ON REMOTE TO CANCEL", 0f, cy + 39, 15f, muted)
                return@with
            }
            confirming -> text("RESTORE DEFAULTS?", 0f, cy, 18f, active)
            editing -> {
                val size = if (single) 17f else 14f
                ink.textSize = size
                val gap = if (single) 24f else 12f
                var width = ink.measureText("DEFAULTS")
                for (a in actions) width += ink.measureText(label(a)) + gap
                var left = -width / 2
                for (i in 0..actions.size) {
                    val title = if (i == actions.size) "DEFAULTS" else label(actions[i])
                    val w = ink.measureText(title)
                    text(title, left + w / 2, cy, size, if (i == cursor) active else muted)
                    if (i == cursor) {
                        ink.strokeWidth = 2f
                        drawLine(left, cy + 14, left + w, cy + 14, ink)
                    }
                    left += w + gap
                }
            }
            restored -> text("DEFAULTS RESTORED", 0f, cy, 16f, recent)
        }
        val ps = panel.pad.family == PadFamily.PLAYSTATION
        val row = cy + if (editing || restored) 43f else 23f
        command(ps, true, if (confirming) "RESET" else if (editing) "CHOOSE" else "EDIT", if (editing) -111f else -89f, row)
        command(ps, false, if (editing) "CANCEL" else "BACK", 28f, row)
    }

    private fun Canvas.panel(panel: Panel, current: Boolean) = with(panel) {
        if (!single) text(number, 0f, 69f, 17f, if (current) active else muted)
        drawing.draw(this@panel)
        // The generic silhouette has no sticks; the supplied PlayStation and Xbox art already does.
        if (pad.family == PadFamily.GENERIC) {
            ink.color = Color.WHITE
            ink.style = Paint.Style.STROKE
            ink.strokeWidth = .1f * unit
            for (side in -1..1 step 2) {
                drawCircle(x(12 + side * 2.2f), y(14.25f), .95f * unit, ink)
                drawCircle(x(12 + side * 2.2f), y(14.25f), .5f * unit, ink)
            }
            ink.style = Paint.Style.FILL
        }
        val moving = editor.held.any { direction(it).isNotEmpty() }
        for (pin in pins) {
            val key = pin.key
            val action = key?.let { binding(it) }
            val value = if (key == null) "MOVE" else action?.let { label(it) }
            val pressed = if (key == null) moving else key.code in editor.held
            val last = if (key == null) direction(editor.released).isNotEmpty() else editor.released == key.code
            val tint = when {
                pressed || action != null && editor.action == action -> active
                last -> recent
                else -> null
            }
            pin(pin, value, tint)
        }
        menu(panel)
    }

    override fun onDraw(c: Canvas) {
        val scale = minOf(width / 960f, height / 500f)
        c.translate(width / 2f, height / 2f - 250f * scale)
        c.scale(scale, scale)
        c.text(heading, 0f, 19f, 18f, Color.WHITE)
        val start = page * 2
        val pair = start + 1 < panels.size
        if (pair) c.translate(-240f, 0f)
        if (start < panels.size) c.panel(panels[start], selected == start)
        if (pair) {
            c.translate(480f, 0f)
            c.panel(panels[start + 1], selected == start + 1)
            c.translate(-240f, 0f)
        }
        if (pages > 1) c.text("REMOTE LEFT / RIGHT     ${page + 1} / $pages", 0f, 482f, 15f, muted)
    }
}
