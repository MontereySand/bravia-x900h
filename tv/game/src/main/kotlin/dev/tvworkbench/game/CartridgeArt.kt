package dev.tvworkbench.game

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.util.LruCache
import kotlin.math.roundToInt

internal class CartImage(val bitmap: Bitmap, private val sourceWidth: Int, private val sourceHeight: Int) {
    val bytes get() = bitmap.allocationByteCount

    fun upgradeBytes(box: Boolean, targetWidth: Int, targetHeight: Int): Int {
        val scale = if (box) minOf(1f, targetWidth.toFloat() / sourceWidth, targetHeight.toFloat() / sourceHeight) else 1f
        val width = if (box) (sourceWidth * scale).roundToInt().coerceAtLeast(1) else minOf(sourceWidth, targetWidth)
        val height = if (box) (sourceHeight * scale).roundToInt().coerceAtLeast(1) else minOf(sourceHeight, targetHeight)
        return if (bitmap.width < width || bitmap.height < height) width * height * 4 else 0
    }
}

internal class CartVisual(val face: Bitmap, val label: CartImage?, val box: CartImage?, val well: Rect, val title: String) {
    // Charge even shared faces so evicting a mold never undercounts the retained plastic.
    val bytes = face.allocationByteCount + (label?.bytes ?: 0) + (box?.bytes ?: 0)
}

internal class CartDetail(val label: CartImage?, val box: CartImage?) {
    val bytes get() = (label?.bytes ?: 0) + (box?.bytes ?: 0)
}

// The outgoing shelf stays on screen until the incoming three are ready and the fade completes.
internal class ShelfCache<T : Any>(private val budget: Int, private val sizeOf: (T) -> Int) {
    private val items = LinkedHashMap<String, T>(12, .75f, true)
    private val visible = arrayOfNulls<String>(3)
    private val target = arrayOfNulls<String>(3)
    private var bytes = 0
    private var reserved = 0

    private fun pin(keys: Array<String?>, row: List<CartEntry>, index: Int) {
        for (i in keys.indices) {
            keys[i] = if (row.isEmpty()) null else row[Math.floorMod(index + i - 1, row.size)].digest
        }
    }

    @Synchronized fun showing(row: List<CartEntry>, index: Int) = pin(visible, row, index)
    @Synchronized fun selecting(row: List<CartEntry>, index: Int) = pin(target, row, index)
    @Synchronized fun get(key: String): T? = items[key]

    @Synchronized fun put(key: String, value: T) {
        items.put(key, value)?.let { bytes -= sizeOf(it) }
        bytes += sizeOf(value)
        if (bytes > budget - reserved) trimTo(budget - reserved)
    }

    @Synchronized fun detailBudget(): Int {
        if (!visible.contentEquals(target)) return 0
        var pinned = 0
        for ((key, value) in items) {
            if (key in visible) pinned += sizeOf(value)
        }
        return (budget - pinned).coerceAtLeast(0)
    }

    @Synchronized fun reserveDetail(size: Int): Boolean {
        if (size > detailBudget()) return false
        reserved = size
        trimTo(budget - reserved)
        return true
    }

    @Synchronized fun releaseDetail() { reserved = 0 }

    @Synchronized fun trim() = trimTo(0)

    private fun trimTo(limit: Int) {
        val max = limit.coerceAtLeast(0)
        if (bytes <= max) return
        val iterator = items.entries.iterator()
        while (bytes > max && iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key in visible || entry.key in target) continue
            bytes -= sizeOf(entry.value)
            iterator.remove()
        }
    }
}

/** All decoding and texture preparation stays on the single shelf worker. */
internal class CartridgeArt {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    val back = Bitmap.createBitmap(480, 126, Bitmap.Config.ARGB_8888).also {
        val c = Canvas(it)
        paint.color = 0xff697784.toInt()
        c.drawRoundRect(0f, 0f, 480f, 80f, 20f, 20f, paint)
        paint.color = 0xff090f14.toInt()
        c.drawRoundRect(16f, 10f, 464f, 70f, 12f, 12f, paint)
    }
    val lip = Bitmap.createBitmap(1920, 126, Bitmap.Config.ARGB_8888).also {
        val c = Canvas(it)
        paint.color = 0xff344551.toInt()
        c.drawRect(0f, 25f, 1920f, 126f, paint)
        paint.color = 0xff19232c.toInt()
        c.drawRect(0f, 32f, 1920f, 126f, paint)
        paint.color = 0xff74dcc8.toInt()
        c.drawRoundRect(1404f, 64f, 1476f, 72f, 4f, 4f, paint)
    }
    private val faces = object : LruCache<Pair<Int, Shell>, Bitmap>(6 * 1024 * 1024) {
        override fun sizeOf(key: Pair<Int, Shell>, value: Bitmap) = value.allocationByteCount
    }
    private val header = ByteArray(0x150)
    private val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    private val sample = BitmapFactory.Options()

    fun trim() = faces.evictAll()

    private fun decode(bytes: ByteArray?, box: Boolean, targetWidth: Int, targetHeight: Int, budget: Int = Int.MAX_VALUE): CartImage? {
        if (bytes == null) return null
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width !in 1..2048 || height !in 1..2048) return null
        if (bounds.outMimeType != "image/png" && !(box && bounds.outMimeType == "image/jpeg")) return null
        if (!box && (width > 1280 || height > 1024)) return null
        val scale = if (box) minOf(1f, targetWidth.toFloat() / width, targetHeight.toFloat() / height) else 1f
        val w = if (box) (width * scale).roundToInt().coerceAtLeast(1) else minOf(width, targetWidth)
        val h = if (box) (height * scale).roundToInt().coerceAtLeast(1) else minOf(height, targetHeight)
        if (w * h * 4 > budget) return null
        sample.inSampleSize = Integer.highestOneBit(minOf(width / w, height / h))
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, sample) ?: return null
        val image = if (decoded.width == w && decoded.height == h && decoded.allocationByteCount <= w * h * 4) {
            decoded
        } else {
            val resized = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            Canvas(resized).drawBitmap(decoded, null, Rect(0, 0, w, h), paint)
            decoded.recycle()
            resized
        }
        image.prepareToDraw()
        return CartImage(image, width, height)
    }

    private fun cap(pixels: Float) = pixels.roundToInt().coerceAtLeast(1)

    fun detail(library: Library, cart: CartEntry, base: CartVisual, scale: Float, center: Boolean,
               budget: Int): CartDetail? {
        val w = cap(414 * scale)
        val h = cap(312 * scale)
        val bw = cap(776 * scale)
        val bh = cap(600 * scale)
        val labelBytes = base.label?.upgradeBytes(false, w, h) ?: 0
        val boxBytes = if (center) base.box?.upgradeBytes(true, bw, bh) ?: 0 else 0
        val label = labelBytes in 1..budget
        val box = boxBytes in 1..(budget - if (label) labelBytes else 0)
        if (!label && !box) return null
        val images = library.artwork(cart.digest, includeBox = box, includeLabel = label)
        val detailLabel = decode(images.label, false, w, h, budget)
        val detailBox = decode(images.box, true, bw, bh, budget - (detailLabel?.bytes ?: 0))
        return if (detailLabel == null && detailBox == null) null else CartDetail(detailLabel, detailBox)
    }

    fun render(library: Library, cart: CartEntry, scale: Float): CartVisual {
        val data = library.artwork(cart.digest, header)
        val gba = cart.system == "GBA"
        val shell = cart.shell ?: shellFor(header, gba)
        val rounded = !gba && (shell.rounded ?: (header[0x143] == 0xc0.toByte()))
        val well = when {
            gba -> Rect(96, 100, 624, 372)
            rounded -> Rect(90, 220, 536, 618)
            else -> Rect(88, 190, 534, 588)
        }
        val key = well.top to shell
        val face = faces.get(key) ?: run {
            val w = if (gba) 720 else 624
            val h = if (gba) 440 else 674
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val radius = if (rounded) 72f else 24f
            paint.color = 0xff000000.toInt() or shell.rgb
            paint.alpha = if (shell.clear) 170 else 255
            canvas.drawRoundRect(0f, 0f, w.toFloat(), h.toFloat(), radius, radius, paint)
            paint.color = 0x60ffffff
            for (i in -2..2) {
                val x = w / 2f + i * 38f
                canvas.drawRoundRect(x - 12, 44f, x + 12, 54f, 5f, 5f, paint)
            }
            if (shell.glitter) {
                for (y in 24 until h - 24 step 10) for (x in 24 until w - 24 step 10) {
                    val offset = (x * 137 + y * 71) % 23
                    if (offset < 5) canvas.drawCircle(x + offset.toFloat(), y.toFloat(), 2f, paint)
                }
            }
            paint.color = 0xff111a22.toInt()
            canvas.drawRoundRect(well.left - 8f, well.top - 8f, well.right + 8f, well.bottom + 8f, 10f, 10f, paint)
            bitmap
        }.also { it.prepareToDraw(); faces.put(key, it) }
        val label = decode(data.label, false, cap(414 * scale), cap(312 * scale))
        val box = decode(data.box, true, cap(776 * scale), cap(600 * scale))
        return CartVisual(face, label, box, well, cart.title.uppercase())
    }
}
