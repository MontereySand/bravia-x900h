package dev.tvworkbench.game

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

private val linear = LinearInterpolator()

internal fun View.fadeTo(opacity: Float, ms: Long, done: Runnable? = null) {
    animate().cancel()
    if (!ValueAnimator.areAnimatorsEnabled() || alpha == opacity) {
        alpha = opacity
        done?.run()
    } else {
        animate().alpha(opacity).setInterpolator(linear).setDuration(ms).withEndAction(done).start()
    }
}

internal enum class Mark { PLAY, SIZE, CONTROLLER, PAD, EJECT, UNSAVED, SAVES }
internal class SlotPreview(val image: Bitmap?, val occupied: Boolean)

/** Slot's open menu: dim the game, move a pixel pointer, leave the picture visible. */
internal class ConsoleMenu(context: Context, title: String) : LinearLayout(context) {
    private val unit = resources.displayMetrics.density
    private val font = android.graphics.Typeface.DEFAULT_BOLD
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = font }
    private val pointer = Path().apply {
        for (i in 0..10) {
            val n = minOf(i + 1, 11 - i)
            addRect(0f, 3f * i, n * 3f, 3f * (i + 1), Path.Direction.CW)
        }
    }
    private val pointerY = ShelfMotion()
    private var pointing = false
    private fun dp(value: Int) = (value * unit + .5f).toInt()
    var previousController: (() -> Unit)? = null

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(38), 0, dp(38))
        if (title != "Paused") addView(line(title, 17))
    }

    private fun line(value: String, size: Int) = TextView(context).apply {
        text = value.uppercase()
        textSize = size.toFloat()
        typeface = font
        gravity = Gravity.CENTER
        letterSpacing = .07f
        setTextColor(Color.WHITE)
        setPadding(0, dp(5), 0, dp(5))
    }

    fun mount(sheet: LinearLayout) {
        sheet.removeAllViews()
        if (sheet.visibility == GONE) sheet.alpha = .25f
        sheet.visibility = VISIBLE
        sheet.addView(this, LayoutParams(dp(725).coerceAtMost(resources.displayMetrics.widthPixels), LayoutParams.MATCH_PARENT))
        sheet.fadeTo(1f, 67)
    }

    fun guide(guide: ControlsGuide) {
        removeAllViews()
        layoutParams.width = LayoutParams.MATCH_PARENT
        if (guide is PadGuide) setPadding(dp(16), dp(16), dp(16), dp(16))
        addView(guide, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        guide.requestFocus()
        if ((parent as View).alpha == 1f) {
            guide.alpha = 0f
            guide.fadeTo(1f, REVEAL_MS)
        }
    }

    fun slots(images: List<SlotPreview>, select: (Int) -> Unit, open: () -> Unit): LinearLayout {
        val row = LinearLayout(context)
        addView(row, 1, LayoutParams(LayoutParams.MATCH_PARENT, dp(166)))
        var current: View? = null
        images.forEachIndexed { i, preview ->
            val slot = i + 1
            val placeholder = when {
                !preview.occupied -> "Empty"
                preview.image == null -> "Unavailable"
                else -> null
            }
            val card = LinearLayout(context).apply {
                orientation = VERTICAL
                setPadding(dp(6), dp(6), dp(6), 0)
                val face = if (placeholder != null) line(placeholder, 17) else ImageView(context).apply {
                    setImageBitmap(preview.image)
                    drawable?.isFilterBitmap = false
                }
                face.setBackgroundColor(0xff141419.toInt())
                face.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                addView(face, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
                addView(line(slot.toString(), 16).apply {
                    gravity = Gravity.LEFT or Gravity.CENTER_VERTICAL
                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                })
                contentDescription = if (placeholder == null) "Slot $slot" else "Slot $slot, $placeholder"
                isFocusable = true
                setBackgroundColor(0xff222229.toInt())
                setOnClickListener { open() }
                setOnFocusChangeListener { card, focused ->
                    if (focused) {
                        current?.setBackgroundColor(0xff222229.toInt())
                        current = card
                        select(slot)
                    }
                    card.setBackgroundColor(if (focused) 0xff594ca0.toInt() else 0xff463d72.toInt())
                }
            }
            row.addView(card, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { setMargins(dp(5), dp(8), dp(5), dp(8)) })
        }
        return row
    }

    override fun dispatchDraw(c: Canvas) {
        super.dispatchDraw(c)
        val action = focusedChild as? Button
        if (action == null) {
            pointing = false
            return
        }
        val center = action.top + action.height * .5f
        val now = SystemClock.uptimeMillis()
        if (!pointing || !ValueAnimator.areAnimatorsEnabled()) pointerY.snap(center)
        else if (center != pointerY.target) pointerY.move(center, now, 75)
        pointing = true
        val y = pointerY.value(now)
        c.save()
        c.translate(13f * unit, y - 16.5f * unit)
        c.scale(unit, unit)
        ink.color = if (action.isPressed) 0xffc5b9ff.toInt() else Color.WHITE
        c.drawPath(pointer, ink)
        c.restore()
        if (y != center) postInvalidateOnAnimation()
    }

    fun addAction(label: String, mark: Mark, action: () -> Unit): Button {
        val caption = label.substringBefore(':').uppercase()
        val value = label.substringAfter(": ", "").uppercase()
        val button = object : Button(context) {
            override fun onKeyDown(code: Int, event: KeyEvent): Boolean {
                if ((mark == Mark.SIZE || mark == Mark.CONTROLLER) &&
                    (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT)) {
                    if (event.repeatCount == 0) {
                        if (mark == Mark.CONTROLLER && code == KeyEvent.KEYCODE_DPAD_LEFT) previousController?.invoke()
                        else performClick()
                    }
                    return true
                }
                return super.onKeyDown(code, event)
            }

            override fun onDraw(c: Canvas) {
                c.save()
                c.scale(unit, unit)
                val w = width / unit
                val y = height / unit / 2f
                ink.color = when {
                    !isEnabled -> 0xff55545f.toInt()
                    isPressed -> 0xffc5b9ff.toInt()
                    isFocused -> Color.WHITE
                    mark == Mark.UNSAVED -> 0xffff9e96.toInt()
                    else -> 0xff9a9aa4.toInt()
                }
                ink.textAlign = Paint.Align.LEFT
                ink.textSize = 28f
                ink.letterSpacing = .07f
                c.drawText(caption, 52f, y + 10, ink)
                if (value.isNotEmpty()) {
                    ink.textAlign = Paint.Align.RIGHT
                    c.drawText(value, w - 50, y + 10, ink)
                    if (isFocused && (mark == Mark.SIZE || mark == Mark.CONTROLLER)) {
                        c.save()
                        c.translate(w - 39, y - 8)
                        c.scale(.5f, .5f)
                        c.drawPath(pointer, ink)
                        c.restore()
                        c.save()
                        c.translate(w - 61 - ink.measureText(value), y - 8)
                        c.scale(-.5f, .5f)
                        c.drawPath(pointer, ink)
                        c.restore()
                    }
                }
                c.restore()
            }
        }
        button.text = label
        button.isAllCaps = false
        button.background = null
        button.stateListAnimator = null
        button.isFocusable = true
        button.setOnFocusChangeListener { _, _ -> invalidate() }
        button.setOnClickListener { action() }
        addView(button, LayoutParams(LayoutParams.MATCH_PARENT, dp(54)))
        return button
    }
}
