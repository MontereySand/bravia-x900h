package dev.tvworkbench.game

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/** Blend on the black gallery without a full-screen layer or a snapshot of the old mix. */
internal class CoverFade {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val add = PorterDuffXfermode(PorterDuff.Mode.ADD)
    private val rect = RectF()
    // A third cover can arrive before the previous two finish blending.
    private val boxes = arrayOfNulls<Bitmap>(3)
    private val weights = floatArrayOf(1f, 0f, 0f)
    private var target = 0
    private var start = 0L
    private var duration = 0L

    private fun snap(box: Bitmap?) {
        boxes.fill(null)
        weights.fill(0f)
        target = 0
        boxes[0] = box
        weights[0] = 1f
        duration = 0L
    }

    fun select(box: Bitmap?, now: Long, animate: Boolean) {
        if (!animate) {
            if (duration != 0L || box !== boxes[target]) snap(box)
            return
        }
        if (box === boxes[target]) return
        val fraction = progress(now - start, duration)
        var least = 0
        var match = -1
        for (i in boxes.indices) {
            weights[i] *= 1f - fraction
            if (i == target) weights[i] += fraction
            if (weights[i] < weights[least]) least = i
            if (boxes[i] === box && weights[i] > 0f) match = i
        }
        if (match == -1) {
            // Bound rapid retargets to three textures. Discard only the faintest contributor.
            val remaining = 1f - weights[least]
            weights[least] = 0f
            if (remaining < 1f) for (i in weights.indices) weights[i] /= remaining
            boxes[least] = box
            match = least
        }
        target = match
        start = now
        duration = (REVEAL_MS * (1f - weights[target])).roundToInt().toLong()
        if (duration == 0L) snap(box)
    }

    fun draw(canvas: Canvas, now: Long, opacity: Float, detail: Bitmap? = null): Boolean {
        val fraction = progress(now - start, duration)
        if (fraction == 1f && duration != 0L) snap(boxes[target])
        val total = opacity * 255
        var sum = 0f
        var drawn = 0
        for (i in boxes.indices) {
            val box = (if (i == target && fraction == 1f) detail else null) ?: boxes[i] ?: continue
            sum += weights[i] * (1f - fraction) + if (i == target) fraction else 0f
            val next = (total * sum).roundToInt()
            if (next > drawn) cover(canvas, box, next - drawn, drawn > 0)
            drawn = next
        }
        return fraction < 1f
    }

    private fun cover(canvas: Canvas, box: Bitmap, alpha: Int, blend: Boolean) {
        if (alpha == 0) return
        val scale = min(776f / box.width, 600f / box.height) * .5f
        val w = box.width * scale
        val h = box.height * scale
        rect.set(480f - w, 494f - h, 480f + w, 494f + h)
        paint.alpha = alpha
        paint.xfermode = if (blend) add else null
        canvas.drawBitmap(box, null, rect, paint)
    }
}

/** 1920 × 1080 TV artwork. The game label and the plastic always come from the same entry. */
internal class ShelfView(context: Context, private val cache: ShelfCache<CartVisual>,
                         private val onReady: () -> Unit) : View(context) {
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
    }
    private val dest = RectF()
    private val covers = CoverFade()
    private val sides = Paint().apply {
        shader = LinearGradient(960f, 0f, 1920f, 0f,
            intArrayOf(Color.BLACK, Color.TRANSPARENT, Color.TRANSPARENT, Color.BLACK),
            floatArrayOf(0f, .14f, .86f, 1f), Shader.TileMode.CLAMP)
    }
    private var firstFrame = true
    private var nextShelf: (() -> Unit)? = null
    private val curtain = ShelfMotion()
    private val carousel = ShelfMotion()
    private val red = Paint().apply { color = 0xffe83a3f.toInt() }
    private val heart = Path().apply {
        for ((y, line) in listOf("0110110", "1111111", "1111111", "0111110", "0011100", "0001000").withIndex()) {
            for (x in line.indices) if (line[x] == '1') {
                addRect(x * 5f, y * 5f, x * 5f + 5, y * 5f + 5, Path.Direction.CW)
            }
        }
    }
    private var controllerCount = ""
    private var controllerIcons = emptyList<android.graphics.drawable.Drawable>()
    private var favoriteHint = "PRESS RED ON A CARTRIDGE TO ADD IT"
    private var showSlot = false

    fun slotHint(show: Boolean) {
        if (showSlot != show) {
            showSlot = show
            invalidate()
        }
    }

    fun controllers(pads: List<Pad>) {
        controllerCount = pads.size.toString()
        controllerIcons = pads.take(2).mapIndexed { i, pad ->
            context.getDrawable(padDrawing(pad.family))!!.apply {
                val left = 72 + 92 * i
                setBounds(left, 50, left + 100, 150)
            }
        }
        favoriteHint = when (pads.firstOrNull()?.family) {
            null -> "PRESS RED ON A CARTRIDGE TO ADD IT"
            PadFamily.PLAYSTATION -> "PRESS SQUARE ON A CARTRIDGE TO ADD IT"
            else -> "PRESS X ON A CARTRIDGE TO ADD IT"
        }
        invalidate()
    }

    private var favorites = emptySet<String>()
    private var row = emptyList<CartEntry>()
    private var index = 0
    private var started = 0L
    private var afterInsert: (() -> Unit)? = null
    private var exitAt = 0L
    private var afterExit: Runnable? = null
    private var ejecting = false
    private var black = false
    private var art: CartridgeArt? = null
    private val openSeated = Runnable {
        val launch = afterInsert
        afterInsert = null
        if (black && hasWindowFocus()) launch?.invoke()
    }

    init {
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    val layoutScale get() = min(width / 1920f, height / 1080f)
    private var whenSettled: (() -> Unit)? = null
    private var detail = emptyMap<String, CartDetail>()

    fun waitForSettlement(action: () -> Unit) {
        whenSettled = action
        invalidate()
    }

    fun showDetail(carts: Map<String, CartDetail>) {
        detail = carts
        invalidate()
    }

    fun clearDetail() {
        whenSettled = null
        if (detail.isEmpty()) return
        detail = emptyMap()
        cache.releaseDetail()
        invalidate()
    }

    fun visibleCartsReady() {
        if (nextShelf != null && curtain.target != 1f) {
            val now = SystemClock.uptimeMillis()
            if (firstFrame || !ValueAnimator.areAnimatorsEnabled()) swapShelf(now)
            else curtain.move(1f, now, 75)
        }
        invalidate()
    }

    private fun swapShelf(now: Long) {
        nextShelf?.invoke()
        nextShelf = null
        curtain.snap(1f)
        if (ValueAnimator.areAnimatorsEnabled()) curtain.move(0f, now, REVEAL_MS)
        else curtain.snap()
    }

    private var problem: LibraryProblem? = null

    fun unavailable(reason: LibraryProblem) {
        clearDetail()
        problem = reason
        nextShelf = null
        curtain.snap()
        art = null
        contentDescription = "${reason.title}. ${reason.detail}. Back to exit"
        invalidate()
    }

    fun select(artwork: CartridgeArt, shelf: List<CartEntry>, item: Int, direction: Int,
               hearts: Set<String>, starred: Boolean) {
        clearDetail()
        cache.selecting(shelf, item)
        val cart = shelf.getOrNull(item)
        val system = if (starred) "Favorites" else cart?.system.orEmpty()
        val description = if (cart == null) "Favorites, empty" else
            "$system, ${cart.title}, ${item + 1} of ${shelf.size}" + if (cart.digest in hearts) ", favorite" else ""
        contentDescription = description
        val now = SystemClock.uptimeMillis()
        favorites = hearts
        if (ejecting) reset()
        if (curtain.target == 1f) {
            curtain.move(0f, now, REVEAL_MS)
            invalidate()
        }
        nextShelf = null
        if (art == null || row !== shelf || (direction == 0 && index != item)) {
            // Keep drawing the previous row until the incoming center and both neighbors are ready.
            nextShelf = {
                art = artwork
                row = shelf
                index = item
                carousel.snap()
            }
            return
        }
        index = item
        if (!ValueAnimator.areAnimatorsEnabled()) carousel.snap()
        else if (direction != 0) carousel.step(direction, now)
        invalidate()
    }

    fun insert(launch: () -> Unit) {
        clearDetail()
        afterInsert = launch
        started = 0L
        ejecting = false
        invalidate()
    }

    fun reset(eject: Boolean = false) {
        removeCallbacks(openSeated)
        afterInsert = null
        black = false
        carousel.snap()
        ejecting = eject && ValueAnimator.areAnimatorsEnabled()
        started = 0L
        invalidate()
    }

    private fun Canvas.label(text: String, x: Float, y: Float, size: Float, limit: Float, opacity: Float = 1f) {
        pen.textSize = size
        pen.alpha = (255 * opacity).roundToInt().coerceIn(0, 255)
        pen.textSize *= min(1f, limit / pen.measureText(text))
        drawText(text, x, y, pen)
    }

    private fun Canvas.cart(i: Int, distance: Float, seat: Float, part: Float, settled: Boolean) {
        val item = row[Math.floorMod(index + i, row.size)]
        val visual = cache.get(item.digest) ?: return
        val gba = item.system == "GBA"
        val width = if (gba) 564f else 486f
        val scale = 1f - .22f * min(1f, abs(distance))
        val foot = if (gba) 654f else 748f
        var w = width * scale
        var x = 1440f + distance * width
        var bottom = foot
        if (seat > 0f && i == 0) {
            val seatedHeight = 424f * visual.face.height / visual.face.width
            val range = 960f + seatedHeight - foot
            val lip = (954f - foot) / range
            val k = min(1f, seat / lip)
            w += (424f - w) * k
            x += (1440f - x) * k
            bottom += range * seat
        } else if (i != 0) x += i.compareTo(0) * part * 300f
        if (x - w / 2 >= 1920f || x + w / 2 <= 960f) return
        val ratio = w / visual.face.width
        save()
        translate(x - w / 2, bottom - visual.face.height * ratio)
        scale(ratio, ratio)
        val opacity = (1f - .4f * min(1f, abs(distance))) * if (i == 0) 1f else 1f - part
        pen.alpha = (255 * opacity).roundToInt()
        drawBitmap(visual.face, 0f, 0f, pen)
        val image = ((if (settled) detail[item.digest]?.label else null) ?: visual.label)?.bitmap
        val well = visual.well
        if (image != null) drawBitmap(image, null, well, pen)
        else label(visual.title, well.exactCenterX(), well.exactCenterY(), 34f, well.width() - 20f, opacity)
        if (item.digest in favorites) {
            translate(well.right - 45f, well.top + 10f)
            red.alpha = pen.alpha
            drawPath(heart, red)
        }
        restore()
    }

    fun fadeToBlack(finish: () -> Unit) {
        afterExit = Runnable { finish() }
        exitAt = SystemClock.uptimeMillis()
        invalidate()
    }

    fun cancelExit() {
        afterExit?.let { removeCallbacks(it) }
        // Don't relight the shelf while Android is still covering this window.
        exitAt = 0L
        invalidate()
    }

    fun restoreShelf() {
        afterExit = null
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val finish = afterExit
        if (finish == null) return drawShelf(c)
        // Once posted, keep even focus-loss and pause redraws black until the window closes.
        if (exitAt == 0L) return c.drawColor(Color.BLACK)
        val shade = if (ValueAnimator.areAnimatorsEnabled())
            progress(SystemClock.uptimeMillis() - exitAt, EXIT_MS) else 1f
        if (shade < 1f) {
            drawShelf(c)
            c.drawColor((255 * shade).roundToInt() shl 24)
            postInvalidateOnAnimation()
        } else {
            c.drawColor(Color.BLACK)
            exitAt = 0L
            postOnAnimation(finish)
        }
    }

    private fun drawShelf(c: Canvas) {
        c.drawColor(Color.BLACK)
        // A focus change and onPause can happen before Android has covered this window.
        // Never restore the outside cartridge in that interval.
        if (black) return
        val now = SystemClock.uptimeMillis()
        val animated = ValueAnimator.areAnimatorsEnabled()
        if (curtain.target == 1f && (!animated || curtain.value(now) == 1f)) swapShelf(now)
        if (!animated) {
            carousel.snap()
            curtain.snap()
            ejecting = false
        }
        val scale = layoutScale
        c.translate((width - 1920f * scale) / 2, (height - 1080f * scale) / 2)
        c.scale(scale, scale)
        val texture = art
        if (texture == null) {
            problem?.let {
                c.label(it.title, 960f, 445f, 58f, 1640f)
                c.label(it.detail, 960f, 548f, 34f, 1640f)
                c.label("Back to exit", 960f, 655f, 32f, 1640f)
                if (firstFrame) {
                    firstFrame = false
                    onReady()
                }
            }
            return
        }
        val offset = carousel.value(now)
        val inserting = afterInsert != null && nextShelf == null && offset == 0f &&
            row.isNotEmpty() && cache.get(row[index].digest) != null
        if ((inserting || ejecting) && started == 0L) started = now
        val elapsed = if (started == 0L) 0L else now - started
        val seat = when {
            ejecting -> 1f - progress(elapsed - REVEAL_MS, SLIDE_MS)
            inserting -> if (animated) progress(elapsed, SLIDE_MS) else 1f
            else -> 0f
        }
        val part = min(1f, seat * 2.5f)
        val settled = offset == 0f && !inserting && !ejecting && nextShelf == null
        var coverDetail: Bitmap? = null
        c.drawBitmap(texture.back, 1200f, 954f, null)
        if (row.isEmpty()) {
            cache.showing(row, 0)
            covers.select(null, now, false)
            c.label("FAVORITES", 960f, 450f, 47f, 900f)
            c.label(favoriteHint, 960f, 526f, 30f, 1200f)
        } else {
            val center = -offset.roundToInt()
            val visibleIndex = Math.floorMod(index + center, row.size)
            cache.showing(row, visibleIndex)
            val selected = cache.get(row[visibleIndex].digest)
            val gap = center + offset
            val blend = ((abs(gap) - .22f) / .56f).coerceIn(0f, .5f)
            // Hold the last cover while a fast scroll outruns decoding.
            selected?.let { covers.select(it.box?.bitmap, now, animated && !firstFrame) }
            if (settled) coverDetail = detail[row[visibleIndex].digest]?.box?.bitmap
            c.save()
            c.clipRect(960f, 0f, 1920f, 1080f)
            for (i in center - 2..center + 2) {
                if (row.size == 1 && i != 0) continue
                c.cart(i, offset + i, seat, part, settled)
            }
            c.drawRect(960f, 0f, 1920f, 954f, sides)
            c.restore()
            if (selected != null) {
                val maxTitle = if (controllerIcons.isEmpty()) 1664f else 1232f
                c.label(selected.title, 960f, 119f, 49f, maxTitle, (1f - seat) * (1f - 2f * blend))
            }
            if (showSlot) c.label("LOAD SLOT 1", 1440f, 860f, 34f, 600f)
        }
        if (controllerIcons.isNotEmpty()) {
            for (i in controllerIcons.indices) controllerIcons[i].draw(c)
            c.label(controllerCount, 108f + controllerIcons.size * 92f, 115f, 40f, 62f)
        }
        c.drawBitmap(texture.lip, 0f, 954f, null)
        val reveal = curtain.value(now)
        val shade = when {
            inserting -> if (animated) maxOf(reveal, insertShade(elapsed)) else 1f
            ejecting -> 1f - progress(elapsed, REVEAL_MS)
            else -> reveal
        }
        val coverShade = if (firstFrame || inserting || ejecting) shade else 0f
        if (firstFrame && reveal == 0f) {
            firstFrame = false
            onReady()
        }
        if (shade > 0f) {
            c.save()
            if (!firstFrame && !inserting && !ejecting) c.clipRect(0f, 0f, 1920f, 954f)
            c.drawColor((255 * shade).roundToInt() shl 24)
            c.restore()
        }
        val blending = covers.draw(c, now, (1f - seat) * (1f - coverShade), coverDetail)
        if (settled && !blending && reveal == 0f) {
            val action = whenSettled
            whenSettled = null
            action?.invoke()
        }
        if (inserting && shade == 1f && seat == 1f) {
            black = true
            postOnAnimation(openSeated)
        } else if (ejecting && seat == 0f) {
            reset()
        } else if (offset != 0f || blending || inserting || ejecting || reveal != curtain.target) {
            postInvalidateOnAnimation()
        }
    }
}
