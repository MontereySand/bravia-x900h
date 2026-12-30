package dev.tvworkbench.game

import android.app.Activity
import android.app.Application
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.SurfaceView
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.Button
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit.SECONDS
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.abs

/** Uses actual mGBA ARM code and generated diagnostics, not simulated core callbacks. */
class CartridgeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    @get:Rule val temp = TemporaryFolder(context.cacheDir)
    private val probes = object : ContextWrapper(context) {
        override fun getExternalFilesDir(type: String?): File = temp.root
    }
    private val ids by lazy {
        val ids = mutableMapOf<String, String>()
        ZipOutputStream(temp.newFile("library.zip").outputStream()).use { zip ->
            val catalog = StringBuilder()
            for (model in listOf("gb", "gbc", "gba")) {
                val rom = context.assets.open("orbit.$model").use { it.readBytes() }
                val digest = sha().digest(rom).hex()
                catalog.append("${model.uppercase()}\t$digest\tOrbit\n")
                zip.putNextEntry(ZipEntry("roms/$digest"))
                zip.write(rom)
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("catalog.tsv"))
            zip.write(catalog.toString().toByteArray())
        }
        for (cart in probes.library().entries()) ids[cart.system.lowercase()] = "own-${cart.system}-${cart.digest}"
        ids
    }

    private fun probe(model: String) = cartridge(probes, HomeStorage(temp.root, PACKAGE), 1, ids.getValue(model))
    private val samples = ByteBuffer.allocateDirect(8192)

    private fun <T> withGame(id: String, save: Save? = null, body: (Bitmap) -> T): T {
        val cart = probe(id)
        val frame = Bitmap.createBitmap(cart.width, cart.height, Bitmap.Config.RGB_565)
        val model = when (cart.system) { "GB" -> 0; "GBC" -> 1; else -> 2 }
        try {
            val rate = Core.open(cart.bytes, model, save?.ram, save?.clock)
            assertEquals(59.7275, rate, 0.001)
            save?.state?.let { assertTrue(Core.restore(it)) }
            return body(frame)
        } finally {
            Core.close()
            frame.recycle()
        }
    }

    private fun advance(frame: Bitmap, keys: Int = 0, count: Int = 4): Int {
        var total = 0
        repeat(count) {
            val bytes = Core.frame(keys, frame, samples)
            assertTrue("invalid frame $it", bytes in 0..samples.capacity() && bytes % 4 == 0)
            total += bytes / 4
        }
        return total
    }

    private fun image(frame: Bitmap) = IntArray(frame.width * frame.height).also {
        frame.getPixels(it, 0, frame.width, 0, 0, frame.width, frame.height)
    }

    @Test fun coverMixDoesNotDarkenOrJumpOnReversal() {
        fun solid(color: Int, w: Int) = Bitmap.createBitmap(w, 8, Bitmap.Config.ARGB_8888)
            .apply { eraseColor(color) }
        val first = solid(Color.RED, 8)
        val second = solid(Color.BLUE, 4)
        val frame = Bitmap.createBitmap(80, 60, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(frame).apply { translate(-440f, -464f) }
        val fade = CoverFade()
        fun pixel(time: Long): Int {
            canvas.drawColor(Color.BLACK)
            fade.draw(canvas, time, 1f)
            return frame.getPixel(40, 30)
        }
        fade.select(first, 0, false)
        fade.select(second, 100, true)
        assertEquals(Color.RED, pixel(100))
        val quarter = pixel(100 + REVEAL_MS / 4)
        assertTrue(Color.red(quarter) in 190..192)
        assertTrue(Color.blue(quarter) in 63..65)
        val mid = pixel(100 + REVEAL_MS / 2)
        assertTrue(Color.red(mid) in 127..128)
        assertTrue(Color.blue(mid) in 127..128)
        val reverse = 100 + 3 * REVEAL_MS / 4
        val partial = pixel(reverse)
        fade.select(first, reverse, true)
        assertTrue(abs(Color.red(partial) - Color.red(pixel(reverse))) <= 1)
        val redirect = reverse + REVEAL_MS / 4
        val mixed = pixel(redirect)
        val third = solid(Color.GREEN, 8)
        fade.select(third, redirect, true)
        assertEquals(mixed, pixel(redirect))
        val halfway = pixel(redirect + REVEAL_MS / 2)
        assertTrue(Color.green(halfway) in 127..128)
        assertTrue(Color.red(halfway) in 63..65)
        assertTrue(Color.blue(halfway) in 63..65)
        assertEquals(Color.GREEN, pixel(redirect + REVEAL_MS))
        fade.select(null, 500, true)
        assertTrue(Color.green(pixel(500 + REVEAL_MS / 2)) in 127..128)
        assertEquals(Color.BLACK, pixel(500 + REVEAL_MS))
        fade.select(first, 700, true)
        assertTrue(Color.red(pixel(700 + REVEAL_MS / 2)) in 127..128)
        fade.select(second, 700 + REVEAL_MS / 2, false)
        assertEquals(Color.BLUE, pixel(700 + REVEAL_MS / 2))
        assertEquals(Color.BLUE, pixel(2000))
    }

    @Test fun speedAudioFitsOneTickAndKeepsStereoSeparation() {
        val pcm = ByteBuffer.allocateDirect(20).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        for (sample in intArrayOf(32000, -32000, 30000, -30000, 4, 6, 8, 10, 500, 500)) {
            pcm.putShort(sample.toShort())
        }
        assertEquals(8, halfRate(pcm, 20))
        assertEquals(listOf(31000, -31000, 6, 8), (0..3).map { pcm.getShort(it * 2).toInt() })
    }

    @Test fun shelfResumesAndReloadsManualStateAfterChangingBattery() {
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "shelf").toFile()
        try {
            val id = "gba"
            val cart = probe(id)
            fun saves() = Saves(HomeStorage(root, PACKAGE), 1, cart.system, cart.digest)
            val stored = withGame(id) { frame ->
                advance(frame, count = 60)
                advance(frame, 256)
                advance(frame)
                val save = Save(Core.read(0)!!, Core.read(1)!!, Core.read(2)!!)
                val disk = saves()
                disk.store(save.copy(state = null))
                val png = java.io.ByteArrayOutputStream()
                assertTrue(frame.compress(Bitmap.CompressFormat.PNG, 100, png))
                for (slot in 0..3) disk.savePoint(slot, save, png.toByteArray())
                save
            }
            withGame(id, saves().point(0)!!) { frame ->
                advance(frame)
                assertEquals(1, Core.read(0)!![1].toInt())
                advance(frame, 256)
                advance(frame)
                saves().store(Save(Core.read(0)!!, Core.read(1)!!, null))
            }
            assertNull(saves().point(0))
            assertArrayEquals(stored.ram, saves().previous()!!.ram)
            for (slot in 1..3) withGame(id, saves().point(slot)!!) { frame ->
                advance(frame)
                assertEquals(1, Core.read(0)!![1].toInt())
            }
        } finally { root.deleteRecursively() }
    }

    private fun twoOrbitCounts(storage: Saves) = withGame("gba") { frame ->
        advance(frame, count = 60)
        for (count in 1..2) {
            advance(frame, 256)
            advance(frame)
            val save = Save(Core.read(0)!!, Core.read(1)!!, Core.read(2)!!)
            assertEquals(count, save.ram[1].toInt())
            val png = java.io.ByteArrayOutputStream()
            assertTrue(frame.compress(Bitmap.CompressFormat.PNG, 100, png))
            storage.store(save.copy(state = null))
            storage.savePoint(if (count == 1) 1 else 0, save, png.toByteArray())
        }
    }

    @Test fun firstSlotBypassesDamagedBanksOnlyAfterNativeAcceptance() {
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "damaged").toFile()
        val isolated = HomeStorage(root, PACKAGE)
        val context = probes
        val id = ids.getValue("gba")
        val cart = cartridge(context, isolated, 1, id)
        val dir = isolated.root.resolve("1/GBA-${cart.digest}")
        fun disk() = Saves(isolated, 1, cart.system, cart.digest)
        val session = ui { Session(SurfaceView(context).holder, Controls()) }
        try {
            twoOrbitCounts(disk())
            val manual = disk().point(1)!!
            val preview = disk().preview(1)!!
            dir.resolve("0.ram").writeBytes(byteArrayOf(0))
            dir.resolve("1.clock").writeBytes(byteArrayOf(0))
            val pointer = dir.resolve("current")
            val old = pointer.readBytes()
            assertThrows(IOException::class.java) { session.load(context, isolated, 1, id, fresh = false) }

            val invalid = manual.copy(state = ByteArray(manual.state!!.size))
            disk().savePoint(1, invalid, preview, overwrite = true)
            assertArrayEquals(invalid.state, disk().point(1)!!.state)
            val rejected = assertThrows(Session.FirstSlotError::class.java) {
                session.load(context, isolated, 1, id, fresh = false, firstSlot = true)
            }
            assertFalse(rejected.empty)
            assertFalse(session.committed)
            assertArrayEquals(old, pointer.readBytes())
            assertFalse(dir.listFiles()!!.any { it.isDirectory })
            session.close()

            disk().savePoint(1, manual, preview, overwrite = true)
            val blocker = dir.resolve("new")
            assertTrue(blocker.mkdir())
            assertThrows(IOException::class.java) {
                session.load(context, isolated, 1, id, fresh = false, firstSlot = true)
            }
            assertFalse(session.committed)
            assertArrayEquals(old, pointer.readBytes())
            assertTrue(blocker.delete())
            session.close()

            assertNull(session.load(context, isolated, 1, id, fresh = false, firstSlot = true))
            assertTrue(session.committed)
            assertEquals(1, Core.read(0)!![1].toInt())
            assertArrayEquals(manual.state, disk().point(0)!!.state)
            assertNull(disk().previous())
            session.close()
            assertNull(session.load(context, isolated, 1, id, fresh = false))
            assertEquals(1, Core.read(0)!![1].toInt())
        } finally {
            session.close()
            root.deleteRecursively()
        }
    }

    @Test fun restoreIsDurableBeforePlayAndWriteFailureRollsBackTheRunningCore() {
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "restore").toFile()
        val isolated = HomeStorage(root, PACKAGE)
        val context = probes
        val id = ids.getValue("gba")
        val cart = cartridge(context, isolated, 1, id)
        fun disk() = Saves(isolated, 1, cart.system, cart.digest)
        lateinit var session: Session
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            session = Session(SurfaceView(context).holder, Controls())
        }
        try {
            val storage = disk()
            val empty = assertThrows(Session.FirstSlotError::class.java) {
                session.load(context, isolated, 1, id, fresh = false, firstSlot = true)
            }
            assertTrue(empty.empty)
            assertNull(disk().load(false))
            twoOrbitCounts(storage)
            assertNull(session.load(context, isolated, 1, id, fresh = false))
            val blocker = isolated.root.resolve("1/GBA-${cart.digest}/new")
            assertTrue(blocker.mkdir())
            assertThrows(Session.RestoreError::class.java) { session.restart(Restart.SLOT, 1) }
            assertEquals(2, Core.read(0)!![1].toInt())
            assertEquals(2, disk().point(0)!!.ram[1].toInt())
            assertEquals(1, disk().previous()!!.ram[1].toInt())
            assertTrue(blocker.delete())

            session.restart(Restart.SLOT, 1)
            assertEquals(1, disk().load(false)!!.ram[1].toInt())
            assertArrayEquals(disk().point(1)!!.state, disk().point(0)!!.state)
            session.restart(Restart.PREVIOUS)
            assertEquals(2, disk().load(false)!!.ram[1].toInt())
            assertNull(disk().point(0))
            session.close()
            assertNull(session.load(context, isolated, 1, id, fresh = false, firstSlot = true))
            assertEquals(1, Core.read(0)!![1].toInt())
            assertEquals(1, disk().load(false)!!.ram[1].toInt())
            assertEquals(2, disk().previous()!!.ram[1].toInt())
            val before = disk().point(0)!!.state
            assertArrayEquals(disk().point(1)!!.state, before)
            session.close()
            isolated.root.resolve("1/GBA-${cart.digest}/1.point").writeBytes(byteArrayOf(0))
            val damaged = assertThrows(Session.FirstSlotError::class.java) {
                session.load(context, isolated, 1, id, fresh = false, firstSlot = true)
            }
            assertFalse(damaged.empty)
            assertArrayEquals(before, disk().point(0)!!.state)
        } finally {
            session.close()
            root.deleteRecursively()
        }
    }

    private fun <T> ui(block: () -> T): T {
        val task = FutureTask(Callable { block() })
        instrumentation.runOnMainSync(task)
        return task.get()
    }

    private fun awaitUi(message: String, ready: () -> Boolean) {
        val until = SystemClock.uptimeMillis() + 10_000
        do {
            if (ui(ready)) return
            instrumentation.waitForIdleSync()
        } while (SystemClock.uptimeMillis() < until)
        fail(message)
    }

    private var fixtureDown = Long.MIN_VALUE
    private fun nextPress(): Long {
        fixtureDown = maxOf(SystemClock.uptimeMillis(), fixtureDown + 1)
        return fixtureDown
    }

    private fun Activity.key(code: Int, hold: Boolean = false, down: Long = nextPress(), canceled: Boolean = false) {
        val up = if (hold) down + ViewConfiguration.getLongPressTimeout() else down
        dispatchKeyEvent(KeyEvent(down, down, KeyEvent.ACTION_DOWN, code, 0))
        val flags = if (canceled) KeyEvent.FLAG_CANCELED else 0
        dispatchKeyEvent(KeyEvent(down, up, KeyEvent.ACTION_UP, code, 0, 0, -1, 0, flags))
    }

    private fun capture(name: String, ready: (Bitmap) -> Boolean) {
        val until = SystemClock.uptimeMillis() + 5000
        do {
            val screen = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
            try {
                if (ready(screen)) {
                    context.cacheDir.resolve(name).outputStream().use {
                        assertTrue(screen.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                    return
                }
            } finally {
                screen.recycle()
            }
        } while (SystemClock.uptimeMillis() < until)
        fail("No matching frame for $name")
    }

    @Test fun absentAndBrokenLibrariesShowRecoveryAndBackExitsWithoutLaunching() {
        val library = requireNotNull(context.getExternalFilesDir(null)).resolve("library.zip")
        fun checkShelf(message: String) {
            val shelf = instrumentation.startActivitySync(
                Intent(context, ShelfActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ) as ShelfActivity
            try {
                awaitUi("Missing shelf recovery: $message") {
                    val view = shelf.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
                    val description = view.contentDescription.toString()
                    shelf.hasWindowFocus() && message in description && "library.zip" in description
                }
                ui {
                    shelf.key(KeyEvent.KEYCODE_DPAD_DOWN)
                    shelf.key(KeyEvent.KEYCODE_DPAD_CENTER)
                    shelf.key(KeyEvent.KEYCODE_BACK)
                }
                awaitUi("Back did not exit the empty shelf") { shelf.isDestroyed }
            } finally {
                ui { if (!shelf.isDestroyed) shelf.finish() }
            }
        }
        check(Files.notExists(library.toPath(), NOFOLLOW_LINKS))
        checkShelf("No games yet")
        Files.createFile(library.toPath())
        try {
            checkShelf("Invalid library")
        } finally {
            assertTrue(library.delete())
        }
    }

    @Test fun unavailableStorageIsNotAnEmptyShelf() {
        val unavailable = object : ContextWrapper(context) {
            override fun getExternalFilesDir(type: String?): File? = null
        }
        val error = assertThrows(IOException::class.java) { unavailable.library() }
        assertEquals("Storage unavailable", error.message)
    }

    @Test fun shelfReversalAndCancelledInsertKeepLatestCoverAndFixedSlot() {
        val library = requireNotNull(context.getExternalFilesDir(null)).resolve("library.zip")
        val names = listOf("Alpha", "Beta", "Gamma", "Delta")
        val colors = listOf(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW)
        var shelf: ShelfActivity? = null
        Files.createFile(library.toPath())
        try {
            ZipOutputStream(library.outputStream()).use { zip ->
                val catalog = StringBuilder()
                val art = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
                for (i in names.indices) {
                    // Only header bytes for the shelf worker. No playable data or save files.
                    val header = ByteArray(512) { i.toByte() }
                    val id = sha().digest(header).hex()
                    val system = if (i == 3) "GB" else "GBA"
                    catalog.append("$system\t$id\t${names[i]}\tauto 667788 solid\n")
                    zip.putNextEntry(ZipEntry("roms/$id"))
                    zip.write(header)
                    zip.closeEntry()
                    art.eraseColor(colors[i])
                    for (path in listOf("boxes/$id", "labels/$id.png")) {
                        zip.putNextEntry(ZipEntry(path))
                        assertTrue(art.compress(Bitmap.CompressFormat.PNG, 100, zip))
                        zip.closeEntry()
                    }
                }
                art.recycle()
                zip.putNextEntry(ZipEntry("catalog.tsv"))
                zip.write(catalog.toString().toByteArray())
                zip.closeEntry()
            }
            val activity = instrumentation.startActivitySync(
                Intent(context, ShelfActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ) as ShelfActivity
            shelf = activity
            val view = ui { activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) }
            fun selected(title: String) = view.contentDescription?.contains(", $title,") == true
            awaitUi("First shelf missing") { activity.hasWindowFocus() && selected("Alpha") }
            var slot: IntArray? = null
            fun visible(name: String, color: Int) = capture(name) { screen ->
                val w = screen.width
                val h = screen.height
                if (screen.getPixel(w / 4, h / 2) != color ||
                    screen.getPixel(3 * w / 4, h / 2) != color) return@capture false
                val line = IntArray(w)
                screen.getPixels(line, 0, w, 0, h * 15 / 16, w, 1)
                slot?.let { assertArrayEquals(it, line) }
                slot = line
                true
            }
            visible("game-shelf.png", Color.RED)
            ui {
                activity.key(KeyEvent.KEYCODE_DPAD_RIGHT)
                assertTrue(selected("Beta"))
                activity.key(KeyEvent.KEYCODE_DPAD_LEFT)
                assertTrue(selected("Alpha"))
                activity.key(KeyEvent.KEYCODE_DPAD_LEFT)
                assertTrue(selected("Gamma"))
                activity.key(KeyEvent.KEYCODE_DPAD_CENTER)
                activity.key(KeyEvent.KEYCODE_BACK)
            }
            visible("game-reversed.png", Color.BLUE)
            ui {
                activity.key(KeyEvent.KEYCODE_DPAD_DOWN)
                assertTrue(selected("Delta"))
                activity.key(KeyEvent.KEYCODE_DPAD_UP)
                assertTrue(selected("Gamma"))
                activity.key(KeyEvent.KEYCODE_DPAD_DOWN)
                assertTrue(selected("Delta"))
            }
            awaitUi("Latest shelf lost") { activity.hasWindowFocus() && selected("Delta") }
            visible("game-swapped.png", Color.YELLOW)
            ui { activity.key(KeyEvent.KEYCODE_BACK) }
            awaitUi("Shelf exit did not finish") { activity.isDestroyed }
        } finally {
            ui { shelf?.finish() }
            assertTrue(library.delete())
        }
    }

    private fun GameActivity.readField(name: String) =
        GameActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(this)
    private val GameActivity.workerThread get() = readField("worker") as ExecutorService
    private val GameActivity.hasFrame get() = (readField("sheet") as View).visibility == View.GONE
    private val GameActivity.playFocused get() = (currentFocus as? Button)?.text == "Play"

    private fun verifyMomentarySpeed(game: GameActivity) {
        val player = game.readField("session") as Session
        val pads = game.readField("pads\$delegate").let { (it as Lazy<*>).value as Pads }
        val forward = KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
        val xbox = PadDevice(1001, "test-xbox", PadModel.SERIES)
        val ps = PadDevice(1002, "test-ps", PadModel.PS5)
        fun edge(code: Int, press: Long, up: Boolean = false, repeat: Int = 0, cancel: Boolean = false, id: Int = -1) {
            val action = if (up) KeyEvent.ACTION_UP else KeyEvent.ACTION_DOWN
            val flags = if (cancel) KeyEvent.FLAG_CANCELED else 0
            game.dispatchKeyEvent(KeyEvent(press, maxOf(press, SystemClock.uptimeMillis()), action, code, repeat, 0, id, 0, flags))
        }
        ui {
            val held = nextPress()
            edge(forward, held, cancel = true)
            assertFalse(player.doubleSpeed)
            edge(forward, held)
            assertTrue(player.doubleSpeed)
            val root = game.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
            val badge = root.getChildAt(root.childCount - 1) as android.widget.TextView
            assertEquals("2×", badge.text)
            assertTrue(badge.isShown)
            edge(forward, held, up = true, id = 7)
            edge(forward, held - 1, up = true)
            edge(forward, held, repeat = 1)
            assertTrue(player.doubleSpeed)
            edge(forward, held, up = true)
            edge(forward, held, repeat = 2)
            edge(forward, held)
            assertFalse(player.doubleSpeed)
            assertFalse(badge.isShown)
            val canceled = nextPress()
            edge(forward, canceled)
            assertTrue(player.doubleSpeed)
            edge(forward, canceled, up = true, cancel = true)
            assertFalse(player.doubleSpeed)
            edge(forward, nextPress())
            game.key(KeyEvent.KEYCODE_MEDIA_REWIND)
            assertFalse(player.doubleSpeed)

            pads.refresh(listOf(xbox, ps))
            val xboxKey = KeyEvent.KEYCODE_BUTTON_THUMBR
            val psKey = KeyEvent.KEYCODE_BUTTON_THUMBL
            pads[xbox.id]!!.map.assign(PadAction.SPEED, PadKey.R3)
            pads[ps.id]!!.map.assign(PadAction.SPEED, PadKey.L3)
            val inactive = nextPress()
            edge(psKey, inactive, id = ps.id)
            assertFalse(player.doubleSpeed)
            val active = nextPress()
            edge(xboxKey, active, id = xbox.id)
            assertTrue(player.doubleSpeed)
            edge(psKey, inactive, up = true, id = ps.id)
            assertTrue(player.doubleSpeed)
            edge(xboxKey, active, up = true, id = xbox.id, cancel = true)
            assertFalse(player.doubleSpeed)

            val turn = (game.readField("turn\$delegate") as Lazy<*>).value as PadTurn
            turn.reconcile(pads)
            turn.advance(pads, 1)
            val sonyPad = nextPress()
            edge(psKey, sonyPad, id = ps.id)
            assertTrue(player.doubleSpeed)
            edge(psKey, sonyPad, up = true, id = ps.id)
            assertFalse(player.doubleSpeed)
            edge(psKey, nextPress(), id = ps.id)
            assertTrue(player.doubleSpeed)
            game.onInputDeviceRemoved(ps.id)
            assertFalse(player.doubleSpeed)
        }
        awaitUi("Disconnect did not pause play") { game.playFocused }
        val paused = ui {
            val press = nextPress()
            edge(forward, press)
            assertFalse(player.doubleSpeed)
            game.key(KeyEvent.KEYCODE_BACK)
            press
        }
        awaitUi("Game did not resume at 1×") { game.hasFrame }
        ui {
            edge(forward, paused, up = true)
            assertFalse(player.doubleSpeed)
            val press = nextPress()
            edge(forward, press)
            assertTrue(player.doubleSpeed)
            game.key(KeyEvent.KEYCODE_MEDIA_PAUSE)
            assertFalse(player.doubleSpeed)
        }
        awaitUi("Fast-forward did not cancel on pause") { game.playFocused }
        ui { game.key(KeyEvent.KEYCODE_BACK) }
        awaitUi("Fresh Back did not resume after pausing at 2×") { game.hasFrame }
    }

    private inner class GameLaunches : Application.ActivityLifecycleCallbacks {
        val games = mutableListOf<GameActivity>()
        val release = CountDownLatch(1)
        lateinit var hold: Future<Boolean>

        override fun onActivityPreCreated(activity: Activity, state: Bundle?) {
            if (activity !is GameActivity) return
            if (games.isEmpty()) {
                hold = activity.workerThread.submit(Callable { release.await(20, SECONDS) })
            }
            games.add(activity)
        }

        override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test fun shelfHoldIgnoresBackUntilRestoredAndAllowsPauseAndReinsert() {
        val app = context.applicationContext as Application
        val rom = context.assets.open("orbit.gba").use { it.readBytes() }
        val digest = sha().digest(rom).hex()
        val target = HomeStorage(context.noBackupFilesDir, PACKAGE)
        val dir = target.root.resolve("1/GBA-$digest")
        val library = requireNotNull(context.getExternalFilesDir(null)).resolve("library.zip")
        check(Files.notExists(dir.toPath(), NOFOLLOW_LINKS))
        val launches = GameLaunches()
        var shelf: ShelfActivity? = null
        Files.createFile(library.toPath())
        try {
            ZipOutputStream(library.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("catalog.tsv"))
                zip.write("GBA\t$digest\tOrbit\n".toByteArray())
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("roms/$digest"))
                zip.write(rom)
                zip.closeEntry()
            }
            fun disk() = Saves(target, 1, "GBA", digest)
            twoOrbitCounts(disk())
            disk().savePoint(2, disk().point(1)!!, disk().preview(1)!!)
            dir.resolve("0.ram").writeBytes(byteArrayOf(0))
            dir.resolve("1.clock").writeBytes(byteArrayOf(0))
            app.registerActivityLifecycleCallbacks(launches)
            val activity = instrumentation.startActivitySync(
                Intent(context, ShelfActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ) as ShelfActivity
            shelf = activity
            fun insert(hold: Boolean): GameActivity {
                awaitUi("Orbit did not appear on the shelf") {
                    val view = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
                    activity.hasWindowFocus() && view.contentDescription?.contains("Orbit") == true
                }
                val index = ui {
                    val next = launches.games.size
                    activity.key(KeyEvent.KEYCODE_DPAD_CENTER, hold)
                    next
                }
                awaitUi("Game did not receive focus") { launches.games.getOrNull(index)?.hasWindowFocus() == true }
                return ui { launches.games[index] }
            }
            fun eject(game: GameActivity) {
                ui { game.key(KeyEvent.KEYCODE_MEDIA_PAUSE) }
                awaitUi("Pause menu did not appear") { game.playFocused && game.currentFocus!!.isLaidOut }
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
                val pointer = ui {
                    val button = game.currentFocus as Button
                    assertTrue(button.text.startsWith("Size:"))
                    IntArray(2).also {
                        button.getLocationOnScreen(it)
                        it[0] += (16 * button.resources.displayMetrics.density).toInt()
                        it[1] += button.height / 2
                    }
                }
                capture("game-menu.png") { screen -> screen.getPixel(pointer[0], pointer[1]) == Color.WHITE }
                ui {
                    val menu = game.currentFocus!!.parent as ViewGroup
                    (0 until menu.childCount).map { menu.getChildAt(it) }.filterIsInstance<Button>()
                        .single { it.text == "Eject" }.performClick()
                }
                awaitUi("Game did not eject") { game.isDestroyed }
                assertTrue(game.workerThread.awaitTermination(5, SECONDS))
            }

            val game = insert(hold = true)
            val held = ui {
                assertTrue(game.intent.getBooleanExtra("firstSlot", false))
                game.key(KeyEvent.KEYCODE_BACK)
                assertFalse(game.isFinishing)
                val down = SystemClock.uptimeMillis()
                game.dispatchKeyEvent(KeyEvent(down, down, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK, 0))
                instrumentation.callActivityOnPause(game)
                down
            }
            try {
                assertFalse(launches.hold.isDone)
                launches.release.countDown()
                assertTrue(launches.hold.get(5, SECONDS))
                game.workerThread.submit {}.get(10, SECONDS)
                awaitUi("Restored game did not stay paused") { game.playFocused }
                assertEquals(1, disk().point(0)!!.ram[1].toInt())
            } finally {
                ui { instrumentation.callActivityOnResume(game) }
            }
            ui {
                game.dispatchKeyEvent(KeyEvent(held, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK, 0))
                assertTrue(game.playFocused)
            }
            fun panel() = (game.readField("sheet") as ViewGroup).getChildAt(0) as ViewGroup
            fun button(label: String) = panel().let { menu ->
                (0 until menu.childCount).map { menu.getChildAt(it) }.filterIsInstance<Button>()
                    .single { it.text == label }
            }
            fun awaitSlot(label: String) = awaitUi("Focus did not return to $label") {
                game.currentFocus?.let { it.isLaidOut && it.contentDescription == label } == true
            }
            ui { button("Save states").performClick() }
            awaitSlot("Slot 1")
            ui {
                val row = panel().getChildAt(1) as ViewGroup
                assertEquals(3, row.childCount)
                for (i in 0..2) {
                    val card = row.getChildAt(i) as ViewGroup
                    val number = card.getChildAt(1) as android.widget.TextView
                    assertEquals((i + 1).toString(), number.text.toString())
                    assertEquals(android.view.Gravity.LEFT,
                        number.gravity and android.view.Gravity.HORIZONTAL_GRAVITY_MASK)
                    if (i < 2) {
                        assertNotNull((card.getChildAt(0) as android.widget.ImageView).drawable)
                    } else {
                        val empty = card.getChildAt(0) as android.widget.TextView
                        assertEquals("EMPTY", empty.text.toString())
                        assertEquals(android.view.Gravity.CENTER, empty.gravity)
                        assertEquals(number.width, empty.width)
                        assertTrue("Empty fills the preview, not the footer", empty.height > number.height)
                    }
                }
                button("In-game").performClick()
                assertEquals("IN-GAME", (panel().getChildAt(0) as android.widget.TextView).text)
                game.key(KeyEvent.KEYCODE_BACK)
            }
            awaitSlot("Slot 1")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
            awaitSlot("Slot 2")
            ui {
                assertTrue(button("Delete state").isEnabled)
                button("Delete state").performClick()
                assertEquals("Cancel", (game.currentFocus as Button).text)
                assertTrue((panel().getChildAt(0) as android.widget.TextView).text.contains("SLOT 2"))
                button("Cancel").performClick()
            }
            awaitSlot("Slot 2")
            assertTrue(disk().occupied(2))
            ui {
                button("Delete state").performClick()
                assertEquals("Cancel", (game.currentFocus as Button).text)
                button("Delete state").performClick()
            }
            awaitSlot("Slot 2, Empty")
            assertFalse(disk().occupied(2))
            assertTrue(disk().occupied(1))
            assertEquals(1, disk().point(0)!!.ram[1].toInt())
            ui {
                assertFalse(button("Delete state").isEnabled)
                game.key(KeyEvent.KEYCODE_BACK)
                game.key(KeyEvent.KEYCODE_BACK)
            }
            awaitUi("Fresh Back did not resume play") { game.hasFrame }
            ui {
                val core = game.readField("controls") as Controls
                synchronized(core) {
                    val press = nextPress()
                    game.key(KeyEvent.KEYCODE_DPAD_LEFT, down = press)
                    assertEquals(64, core.sample())
                    assertEquals(0, core.sample())
                    game.key(KeyEvent.KEYCODE_DPAD_LEFT, down = press)
                    assertEquals(0, core.sample())
                    game.key(KeyEvent.KEYCODE_DPAD_LEFT)
                    assertEquals(64, core.sample())
                    assertEquals(0, core.sample())
                }
            }
            verifyMomentarySpeed(game)
            capture("game-manual-restore.png") { true }
            eject(game)
            assertEquals("", (game.readField("session") as Session).stats)
            val reopened = insert(hold = false)
            awaitUi("Automatic resume did not render") { reopened.hasFrame }
            eject(reopened)
            assertEquals(1, disk().point(0)!!.ram[1].toInt())

            val blocker = dir.resolve("new")
            assertTrue(blocker.mkdir())
            for (failure in listOf("storage", "damaged", "empty")) {
                if (failure == "damaged") {
                    assertTrue(blocker.delete())
                    dir.resolve("1.point").writeBytes(byteArrayOf(0))
                }
                if (failure == "empty") assertTrue(dir.resolve("1.point").delete())
                val failed = insert(hold = true)
                awaitUi("No $failure return action") { (failed.currentFocus as? Button)?.text == "Return to shelf" }
                ui { failed.key(KeyEvent.KEYCODE_BACK) }
                awaitUi("Back was stuck after $failure") { failed.isDestroyed }
                assertTrue(failed.workerThread.awaitTermination(5, SECONDS))
                assertEquals(1, disk().point(0)!!.ram[1].toInt())
            }
        } finally {
            launches.release.countDown()
            app.unregisterActivityLifecycleCallbacks(launches)
            val games = ui {
                launches.games.forEach { if (!it.isDestroyed) it.finish() }
                shelf?.finish()
                launches.games.toList()
            }
            for (game in games) assertTrue(game.workerThread.awaitTermination(10, SECONDS))
            assertTrue(library.delete())
            assertTrue(dir.deleteRecursively())
        }
    }

    @Test fun signedHomeKeepsFrameDiagnosticsAndReleasesAudioAcrossPauses() {
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "diagnostics").toFile()
        val isolated = HomeStorage(root, "dev.tvworkbench.home")
        val shelf = instrumentation.startActivitySync(
            Intent(context, ShelfActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as ShelfActivity
        val surface = ui {
            SurfaceView(shelf).also { shelf.addContentView(it, ViewGroup.LayoutParams(240, 160)) }
        }
        val controls = Controls()
        val session = Session(surface.holder, controls)
        try {
            awaitUi("Missing game surface") { surface.holder.surface.isValid }
            val id = context.assets.open("orbit.gba").use { copyCartridge(isolated, 1, it).first }
            assertNull(session.load(context, isolated, 1, id, fresh = false))
            session.resize(240, 160, true)
            repeat(2) {
                controls.reset(true)
                controls.key(1, 1, 1, 1, true)
                val token = ++session.generation
                var drew = false
                val timeout = Runnable { if (session.generation == token) ++session.generation }
                surface.postDelayed(timeout, 5_000)
                try {
                    session.play(token) {
                        drew = true
                        ++session.generation
                    }
                } finally { surface.removeCallbacks(timeout) }
                assertTrue(drew)
                assertTrue(session.stats.contains("frames"))
                assertTrue(session.stats.contains("underruns"))
                assertTrue(session.stats.contains("MiB PSS"))
                assertTrue(session.stats.contains("presses to core"))
                assertTrue(session.checkpoint())
                assertTrue(session.committed)
            }
            session.close()
            assertNull(session.load(context, isolated, 1, id, fresh = false))
        } finally {
            session.close()
            ui { shelf.finish() }
            root.deleteRecursively()
        }
    }

    @Test fun deviceBufferAcceptsCoreStereoFrames() = withGame("gba") { frame ->
        val audio = gameTrack()
        try {
            advance(frame, count = 30)
            val bytes = Core.frame(0, frame, samples)
            assertTrue(bytes > 0)
            assertEquals(bytes, audio.write(samples, bytes, android.media.AudioTrack.WRITE_NON_BLOCKING))
        } finally {
            audio.release()
        }
    }

    @Test fun probesRenderWithStereoTiming() {
        for (cart in listOf("gba", "gbc", "gb")) withGame(cart) { frame ->
            val samples = advance(frame, count = 120)
            assertTrue("$cart sample count $samples", samples in 64800..66600)
            val pixels = image(frame)
            assertTrue("$cart has no visible output", pixels.any { it != pixels.first() })
        }
    }

    @Test fun shoulderChordLightsBothGatesAndReleasingEitherClearsOnlyThatGate() = withGame("gba") { frame ->
        advance(frame, count = 45)
        val left = frame.getPixel(15, 56)
        val right = frame.getPixel(215, 56)
        advance(frame, 1024 or 2048)
        assertNotEquals(left, frame.getPixel(15, 56))
        assertNotEquals(right, frame.getPixel(215, 56))
        advance(frame, 1024)
        assertNotEquals(left, frame.getPixel(15, 56))
        assertEquals(right, frame.getPixel(215, 56))
        advance(frame, 2048)
        assertEquals(left, frame.getPixel(15, 56))
        assertNotEquals(right, frame.getPixel(215, 56))
        advance(frame)
        assertEquals(left, frame.getPixel(15, 56))
        assertEquals(right, frame.getPixel(215, 56))
    }

    @Test fun monochromeAndColorAndEveryEdgeAreDistinctFromInterior() {
        for (model in listOf("gb", "gbc", "gba")) withGame(model) { frame ->
            advance(frame, count = 60)
            val pixels = image(frame)
            val chromatic = pixels.any { abs(Color.red(it) - Color.blue(it)) > 24 }
            assertEquals(model, model != "gb", chromatic)
            val edge = frame.getPixel(0, 0)
            assertEquals(edge, frame.getPixel(frame.width - 1, frame.height - 1))
            assertEquals(edge, frame.getPixel(0, frame.height - 1))
            assertEquals(edge, frame.getPixel(frame.width - 1, 0))
            assertNotEquals(edge, frame.getPixel(12, 12))
        }
    }

    @Test fun corruptCheckpointRestartsAtTitleWithCommittedBatteryNotAnotherOwnersCount() {
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "battery").toFile()
        try {
            val id = "gb"
            val cart = probe(id)
            val isolated = HomeStorage(root, "dev.tvworkbench.home")
            fun storage(slot: Int) = Saves(isolated, slot, cart.system, cart.digest)
            withGame(id) { frame ->
                advance(frame, count = 60)
                advance(frame, 256)
                advance(frame)
                storage(2).store(Save(Core.read(0)!!, Core.read(1)!!, Core.read(2)!!))
            }
            isolated.root.resolve("2/GB-${cart.digest}/0.snapshot").writeBytes(byteArrayOf(0))
            assertNull(storage(1).load(false))
            val recovered = storage(2).load(false)!!
            assertNull(recovered.state)
            withGame(id, recovered) { frame ->
                advance(frame, count = 60)
                assertEquals(1, Core.read(0)!![1].toInt())
                advance(frame, 256)
                assertEquals(2, Core.read(0)!![1].toInt())
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun stateRestoresMotionButTitleStartKeepsOnlyBattery() {
        for (model in listOf("gb", "gbc", "gba")) {
            val id = model
            val saved = withGame(id) { frame ->
                advance(frame, count = 60)
                assertEquals(0, Core.read(0)!![1].toInt())
                advance(frame, 256)
                advance(frame)
                advance(frame, 128, 24)
                advance(frame, count = 24)
                val ram = Core.read(0)!!
                assertEquals(1, ram[1].toInt())
                val rtc = Core.read(1)!!
                if (model != "gba") assertTrue(rtc.isNotEmpty())
                Save(ram, rtc, Core.read(2)!!)
            }
            val resumed = withGame(id, saved) { frame ->
                advance(frame)
                val restored = image(frame)
                advance(frame, 256)
                assertEquals("Immediate save after Resume: $id", 2, Core.read(0)!![1].toInt())
                restored
            }
            withGame(id, saved.copy(state = null)) { frame ->
                advance(frame, count = 60)
                assertEquals(1, Core.read(0)!![1].toInt())
                val title = image(frame)
                val y = if (model == "gba") 80 else 68
                val x = if (model == "gba") 120 else 76
                assertNotEquals("Position wasn't restored: $id", title[y * frame.width + x], resumed[y * frame.width + x])
                advance(frame, 256)
                assertEquals(2, Core.read(0)!![1].toInt())
            }
        }
    }

    @Test fun artworkUsesMeasuredCapsAndKeepsOriginalSmallSources() {
        val file = Files.createTempFile(context.cacheDir.toPath(), "shelf-art", ".zip").toFile()
        val large = CartEntry("GBA", "a".repeat(64), "Lines")
        val small = CartEntry("GB", "b".repeat(64), "Badge", Shell(0x009966, false, false, false))
        val rounded = CartEntry("GBC", "c".repeat(64), "Round", Shell(0x997755, true, false, true))
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                fun entry(name: String, body: () -> Unit) {
                    zip.putNextEntry(ZipEntry(name))
                    body()
                    zip.closeEntry()
                }
                fun image(name: String, width: Int, height: Int) = entry(name) {
                    val texture = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    try {
                        texture.eraseColor(Color.BLACK)
                        for (x in 1 until width step 11) for (y in 0 until height step 2) {
                            texture.setPixel(x, y, Color.WHITE)
                        }
                        assertTrue(texture.compress(Bitmap.CompressFormat.PNG, 100, zip))
                    } finally {
                        texture.recycle()
                    }
                }
                for (cart in listOf(large, small, rounded)) entry("roms/${cart.digest}") { zip.write(ByteArray(512)) }
                image("labels/${large.digest}.png", 1024, 700)
                image("boxes/${large.digest}", 1600, 1200)
                image("labels/${small.digest}.png", 37, 29)
                image("boxes/${small.digest}", 47, 36)
                entry("labels/${rounded.digest}.png") { zip.write(byteArrayOf(1, 2, 3)) }
            }
            val library = Library(file)
            val art = CartridgeArt()
            fun dimensions(image: CartImage?, width: Int, height: Int) {
                val bitmap = requireNotNull(image).bitmap
                assertEquals(width, bitmap.width)
                assertEquals(height, bitmap.height)
                assertEquals(width * height * 4, bitmap.allocationByteCount)
            }
            val half = art.render(library, large, .5f)
            dimensions(half.label, 207, 156)
            dimensions(half.box, 388, 291)
            val base = art.render(library, large, 1f)
            dimensions(base.label, 414, 312)
            dimensions(base.box, 776, 582)
            val uhd = requireNotNull(art.detail(library, large, base, 2f, true, 12 * 1024 * 1024))
            dimensions(uhd.label, 828, 624)
            dimensions(uhd.box, 1552, 1164)
            val side = requireNotNull(art.detail(library, large, base, 2f, false, 3 * 1024 * 1024))
            dimensions(side.label, 828, 624)
            assertNull(side.box)
            val badge = art.render(library, small, 1f)
            dimensions(badge.label, 37, 29)
            dimensions(badge.box, 47, 36)
            assertNull(art.detail(library, small, badge, 2f, true, 12 * 1024 * 1024))
            val clear = art.render(library, rounded, 1f)
            assertNull(clear.label)
            assertNull(clear.box)
            assertEquals("ROUND", clear.title)
            assertNull(art.detail(library, large, base, 2f, true, 1024 * 1024))
        } finally {
            assertTrue(file.delete())
        }
    }
}
