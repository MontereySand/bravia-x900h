package dev.tvworkbench.game

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.hardware.input.InputManager
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.Executors

internal enum class LibraryProblem(val title: String, val detail: String) {
    MISSING("No games yet", "Put your library in Android/data/$PACKAGE/files/library.zip"),
    STORAGE("Storage unavailable", "Check access to the app’s storage and reopen Game Boy"),
    INVALID("Invalid library", "Check library.zip and reopen Game Boy")
}

private class LibraryError(val problem: LibraryProblem) : IOException(problem.title)

internal fun Context.library(): Library {
    val dir = getExternalFilesDir(null)
    if (dir == null || !dir.isDirectory || !dir.canRead()) throw LibraryError(LibraryProblem.STORAGE)
    val file = File(dir, "library.zip")
    if (Files.notExists(file.toPath())) throw LibraryError(LibraryProblem.MISSING)
    if (!file.canRead()) throw LibraryError(LibraryProblem.STORAGE)
    if (!file.isFile) throw LibraryError(LibraryProblem.INVALID)
    return Library(file)
}

private val CartEntry.id get() = "own-$system-$digest"

class ShelfActivity : Activity(), InputManager.InputDeviceListener {
    private val inputs by lazy { getSystemService(InputManager::class.java)!! }
    private val pads by lazy { Pads(this) }
    private val insertPress = BackPress()
    private val actionPresses = RemoteCheck()
    private var longPress = false
    private val showSlot = Runnable { view.slotHint(true) }

    private fun cancelInsertPress(device: Int? = null) {
        if (device == null) insertPress.clear() else if (!insertPress.clear(device)) return
        longPress = false
        view.removeCallbacks(showSlot)
        view.slotHint(false)
    }

    private fun updatePads(device: Int? = null) {
        if (device != null) {
            actionPresses.clear(device)
            cancelInsertPress(device)
        }
        if (pads.refresh()) view.controllers(pads.connected)
    }

    override fun onInputDeviceAdded(deviceId: Int) = updatePads()
    override fun onInputDeviceRemoved(deviceId: Int) = updatePads(deviceId)
    override fun onInputDeviceChanged(deviceId: Int) = updatePads(deviceId)
    private val io = Executors.newSingleThreadExecutor()
    // Six pinned visuals during a shelf change, each under 4 MiB after resizing.
    private val visuals = ShelfCache(24 * 1024 * 1024, CartVisual::bytes)
    // Leave room for the validated source decode and its resize, beyond both steady art budgets.
    private val allowDetail by lazy {
        getSystemService(ActivityManager::class.java)?.isLowRamDevice == false &&
            Runtime.getRuntime().maxMemory() >= 96L * 1024 * 1024
    }
    private val offsets = intArrayOf(0, 1, -1, 2, -2, 3)
    private val warmNeighbors = Runnable {
        if (!resumed || opening || exiting || !hasWindowFocus() || isDestroyed) return@Runnable
        val token = request
        val scale = minOf(1f, view.layoutScale)
        for (side in 1..2) {
            val other = Math.floorMod(shelf + offsets[side], shelves.size)
            val row = shelves[other]
            val index = positions[other]
            if (row.isEmpty()) continue
            io.execute {
                for (i in 0 until minOf(row.size, 3)) {
                    if (token != request) break
                    val cart = row[Math.floorMod(index + offsets[i], row.size)]
                    try {
                        load(cart, scale, token)
                    } catch (_: IOException) {
                        // Only report a broken cartridge if the user actually selects it.
                        break
                    }
                }
            }
        }
    }
    private lateinit var art: CartridgeArt
    private lateinit var carts: List<CartEntry>
    private var resumed = false
    private var returning = false
    private var lastMove = 0L
    private lateinit var view: ShelfView
    private lateinit var library: Library
    private val shelves = mutableListOf<List<CartEntry>>()
    private val favorites = mutableSetOf<String>()
    private lateinit var positions: IntArray
    private var shelf = 1 // Favorites, GBA, GBC, GB
    private var opening = false
    private var exiting = false
    private var acceptFrom = 0L
    @Volatile private var request = 0

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        view = ShelfView(this, visuals) { reportFullyDrawn() }
        setContentView(view)
        io.execute {
            try {
                library = library()
                carts = library.entries().shelfOrder()
                art = CartridgeArt()
                val bySystem = carts.groupBy { it.system }
                val loaded = listOfNotNull(bySystem["GBA"], bySystem["GBC"], bySystem["GB"])
                val saved = getSharedPreferences("shelf", MODE_PRIVATE).getStringSet("favorites", null)
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    favorites.addAll(saved.orEmpty())
                    shelves.add(emptyList())
                    shelves.addAll(loaded)
                    positions = IntArray(shelves.size)
                    updateFavorites()
                    select(0)
                }
            } catch (error: IOException) {
                val problem = (error as? LibraryError)?.problem ?: LibraryProblem.INVALID
                runOnUiThread { view.unavailable(problem) }
            } catch (_: SecurityException) {
                runOnUiThread { view.unavailable(LibraryProblem.STORAGE) }
            }
        }
    }

    private fun updateFavorites() {
        shelves[0] = carts.filter { it.digest in favorites }
        positions[0] = minOf(positions[0], shelves[0].lastIndex.coerceAtLeast(0))
    }

    private fun load(cart: CartEntry, scale: Float, token: Int): Boolean {
        if (visuals.get(cart.digest) != null) return false
        val image = art.render(library, cart, scale)
        if (token != request) return false
        visuals.put(cart.digest, image)
        return true
    }

    private fun requestDetail(token: Int, row: List<CartEntry>, index: Int, scale: Float) {
        if (token != request || !resumed || opening || exiting || !hasWindowFocus()) return
        val width = view.width
        val height = view.height
        io.execute {
            if (token != request) return@execute
            var budget = visuals.detailBudget()
            val details = LinkedHashMap<String, CartDetail>(3)
            var bytes = 0
            for (i in 0 until minOf(row.size, 3)) {
                if (token != request) return@execute
                if (budget <= 0) break
                val cart = row[Math.floorMod(index + offsets[i], row.size)]
                val base = visuals.get(cart.digest) ?: continue
                val detail = try {
                    art.detail(library, cart, base, scale, i == 0, budget)
                } catch (_: IOException) {
                    null
                } ?: continue
                if (detail.bytes > budget) continue
                details[cart.digest] = detail
                bytes += detail.bytes
                budget -= detail.bytes
            }
            if (details.isEmpty() || token != request) return@execute
            runOnUiThread {
                if (token == request && resumed && !opening && !exiting && hasWindowFocus() &&
                    width == view.width && height == view.height && visuals.reserveDetail(bytes)) {
                    view.showDetail(details)
                }
            }
        }
    }

    private fun select(direction: Int) {
        view.select(art, shelves[shelf], positions[shelf], direction, favorites, shelf == 0)
        requestArt(direction)
    }

    private fun requestArt(direction: Int, warm: Boolean = true) {
        val scale = view.layoutScale
        if (!resumed || shelves.isEmpty() || scale <= 0f) return
        val baseScale = minOf(1f, scale)
        val row = shelves[shelf]
        val index = positions[shelf]
        // Skip stale art requests during key repeat; never queue an entire shelf of decodes.
        val token = ++request
        view.removeCallbacks(warmNeighbors)
        fun reveal() {
            view.visibleCartsReady()
            if (!warm) return
            view.postDelayed(warmNeighbors, 260)
            if (row.isNotEmpty() && scale > 1f && allowDetail) {
                view.waitForSettlement { requestDetail(token, row, index, scale) }
            }
        }
        if (row.isEmpty()) return reveal()
        io.execute {
            val sign = if (direction < 0) -1 else 1
            // Reveal the visible three before warming either side. Bias the sixth slot toward motion.
            val count = minOf(row.size, when {
                !warm -> 3
                direction == 0 -> 5
                else -> offsets.size
            })
            val lastVisible = minOf(count, 3) - 1
            for (i in 0 until count) {
                if (token != request) break
                val cart = row[Math.floorMod(index + offsets[i] * sign, row.size)]
                try {
                    if (load(cart, baseScale, token) && direction != 0 && i < lastVisible) view.postInvalidateOnAnimation()
                } catch (_: IOException) {
                    if (i == 0) {
                        runOnUiThread {
                            if (token == request) {
                                opening = false
                                view.reset()
                                shelves.clear()
                                view.removeCallbacks(warmNeighbors)
                                view.unavailable(LibraryProblem.INVALID)
                            }
                        }
                        return@execute
                    }
                }
                if (i == lastVisible) runOnUiThread { if (token == request) reveal() }
            }
        }
    }

    private fun exitShelf() {
        if (exiting) return
        exiting = true
        cancelInsertPress()
        view.clearDetail()
        view.fadeToBlack {
            if (exiting && resumed && hasWindowFocus() && !isFinishing) {
                finish()
                overridePendingTransition(0, 0)
            } else updateExit(hasWindowFocus())
        }
    }

    private fun updateExit(focused: Boolean) {
        if (!exiting || isFinishing) return
        if (resumed && focused) {
            view.restoreShelf()
            exiting = false
        } else view.cancelExit()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        updateExit(hasFocus)
        if (hasFocus) {
            acceptFrom = SystemClock.uptimeMillis()
            requestArt(0)
        } else {
            ++request
            view.removeCallbacks(warmNeighbors)
            actionPresses.clear()
            cancelInsertPress()
            view.clearDetail()
            pads.connected.forEach { it.clearMotion() }
            if (!returning) view.reset()
        }
        opening = false
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        updateExit(hasWindowFocus())
        inputs.registerInputDeviceListener(this, null)
        updatePads()
        opening = false
        view.reset(eject = returning)
        returning = false
        requestArt(0)
    }

    private fun trimArt() {
        view.clearDetail()
        view.removeCallbacks(warmNeighbors)
        ++request
        if (shelves.isEmpty()) return
        // Run after any in-flight decode so it cannot refill the caches after trimming.
        io.execute {
            visuals.trim()
            art.trim()
        }
        requestArt(0, warm = false)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        trimArt()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        trimArt()
    }

    override fun onPause() {
        resumed = false
        updateExit(false)
        inputs.unregisterInputDeviceListener(this)
        actionPresses.clear()
        cancelInsertPress()
        trimArt()
        if (!returning) view.reset()
        super.onPause()
    }

    override fun onDestroy() {
        view.removeCallbacks(warmNeighbors)
        ++request
        view.clearDetail()
        io.shutdown()
        super.onDestroy()
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent) =
        (exiting && event.isFromSource(InputDevice.SOURCE_JOYSTICK)) ||
            (resumed && padMotion(event, pads, acceptFrom)) || super.dispatchGenericMotionEvent(event)

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val pad = pads[event.deviceId]
        val code = if (pad == null) event.keyCode else shelfKey(pad.device.key(event))
        val ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER ||
            code == KeyEvent.KEYCODE_NUMPAD_ENTER
        val horizontal = code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT
        val action = ok || horizontal || when (code) {
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_PROG_BLUE,
            KeyEvent.KEYCODE_PROG_RED, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_CHANNEL_DOWN -> true
            else -> false
        }
        if (!action) return super.dispatchKeyEvent(event.withCode(code))
        if (!resumed || !hasWindowFocus() || event.downTime < acceptFrom) return true
        val device = event.deviceId
        val channel = event.pressChannel
        val time = event.downTime
        val down = event.action == KeyEvent.ACTION_DOWN
        val repeat = down && event.repeatCount != 0
        val accepted = when {
            repeat -> !event.isCanceled && actionPresses.matches(device, channel, time)
            down || event.action == KeyEvent.ACTION_UP ->
                actionPresses.key(device, code, time, down, event.isCanceled, channel)
            else -> false
        }
        if (!accepted) return true
        if (!ok) {
            if (down && !repeat) cancelInsertPress()
            return if (down && (!repeat || horizontal)) onKeyDown(code, event) else true
        }
        if (opening || exiting || shelves.isEmpty() || shelves[shelf].isEmpty()) {
            if (!down) cancelInsertPress(device)
            return true
        }
        if (down && !repeat) {
            cancelInsertPress()
            insertPress.start(device, channel, time)
            view.postDelayed(showSlot, ViewConfiguration.getLongPressTimeout().toLong())
        } else if (repeat && event.isLongPress && insertPress.matches(device, channel, time)) {
            // Some senders mark the repeat but reuse the initial timestamp for UP.
            longPress = true
            view.slotHint(true)
        } else if (!down && insertPress.release(device, channel, time)) {
            val firstSlot = longPress || event.eventTime - event.downTime >= ViewConfiguration.getLongPressTimeout()
            cancelInsertPress()
            if (event.isCanceled) return true
            val cart = shelves[shelf][positions[shelf]]
            opening = true
            view.insert {
                if (hasWindowFocus() && !isFinishing) {
                    val play = Intent(this, GameActivity::class.java).setAction("$PACKAGE.PLAY")
                        .putExtra("protocol", 1).putExtra("slot", 1).putExtra("cart", cart.id)
                        .putExtra("controller", pad?.id ?: -1).putExtra("firstSlot", firstSlot)
                    returning = true
                    startActivityForResult(play, 1)
                    overridePendingTransition(0, 0)
                } else {
                    opening = false
                    view.reset()
                }
            }
        }
        return true
    }

    override fun onKeyDown(code: Int, event: KeyEvent): Boolean {
        if (!resumed || !hasWindowFocus() || event.downTime < acceptFrom) return true
        if (code == KeyEvent.KEYCODE_PROG_BLUE ||
            code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
            if (event.repeatCount == 0) {
                if (opening && !returning) {
                    opening = false
                    view.reset()
                    requestArt(0)
                } else if (!opening) exitShelf()
            }
            return true
        }
        if (shelves.isEmpty() || opening) return super.onKeyDown(code, event)
        val row = shelves[shelf]
        val index = positions[shelf]
        when (code) {
            KeyEvent.KEYCODE_PROG_RED -> {
                if (exiting || event.repeatCount != 0 || row.isEmpty()) return true
                val digest = row[index].digest
                if (!favorites.add(digest)) favorites.remove(digest)
                getSharedPreferences("shelf", MODE_PRIVATE).edit().putStringSet("favorites", favorites).apply()
                updateFavorites()
                select(0)
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (exiting || row.size < 2) return true
                val step = if (code == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
                if (event.repeatCount > 0 && (event.eventTime - lastMove < STEP_MS ||
                    SystemClock.uptimeMillis() - event.eventTime > STEP_MS)) return true
                lastMove = event.eventTime
                positions[shelf] = Math.floorMod(index + step, row.size)
                select(step)
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                if (exiting || event.repeatCount != 0) return true
                val step = if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_MEDIA_REWIND) -1 else 1
                shelf = (shelf + step + shelves.size) % shelves.size
                select(0)
            }
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                if (exiting || row.size < 2) return true
                val step = if (code == KeyEvent.KEYCODE_CHANNEL_DOWN) 1 else -1
                positions[shelf] = row.channelJump(index, step)
                select(0)
            }
            else -> return super.onKeyDown(code, event)
        }
        return true
    }
}
