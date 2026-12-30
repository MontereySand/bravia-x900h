package dev.tvworkbench.game

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.hardware.input.InputManager
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.os.ParcelFileDescriptor
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.window.OnBackInvokedDispatcher
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

private const val PICK = 1
internal const val PACKAGE = "dev.tvworkbench.game"
private const val REMOTE = "dev.tvworkbench.remote"
private const val SEND_APPS = "$REMOTE.SEND_APPS"
private val occupied = AtomicBoolean()
private val importing = AtomicBoolean()

class GameActivity : Activity(), SurfaceHolder.Callback, InputManager.InputDeviceListener {
    private val worker = Executors.newSingleThreadExecutor()
    private val controls = Controls()
    private val remote by lazy { RemoteMap(this) }
    private var popMenu: (() -> Unit)? = null
    private var saving = false
    private val speedBadge by lazy {
        TextView(this).apply {
            text = "2×"
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            textSize = 22f
            setTextColor(Color.WHITE)
            setBackgroundColor(0xdd111115.toInt())
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, pad / 2)
            root.addView(this, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
                topMargin = pad * 2
                rightMargin = pad * 2
            })
        }
    }
    private val audio by lazy { getSystemService(AudioManager::class.java)!! }
    private val inputs by lazy { getSystemService(InputManager::class.java)!! }
    private val focus by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(gameAudio)
            .setOnAudioFocusChangeListener({ change ->
                if (change != AudioManager.AUDIOFOCUS_GAIN) pause()
            }, Handler(Looper.getMainLooper())).build()
    }
    private lateinit var root: FrameLayout
    private lateinit var sheet: LinearLayout
    private var session: Session? = null
    private var slot = -1
    private var id = ""
    private var ready = false
    private var playing = false
    private var resumed = false
    private var fit = false
    private var model = ""
    private var width = 0
    private var height = 0
    private var ownership: AtomicBoolean? = null
    private lateinit var ownerPackage: String
    private val picker = CancellationSignal()
    private var guide: ControlsGuide? = null
    private val pads by lazy { Pads(this) }
    private val turn by lazy { PadTurn(intent.getIntExtra("controller", -1)) }
    private var paused = false
    private var closing = false
    private var failed = false
    private val backPress = BackPress()
    private val commandPresses = PressHistory()
    private val fastForwardPresses = RemoteCheck()
    private var inputSince = 0L

    private fun resetPresses() {
        backPress.clear()
        commandPresses.clear()
        fastForwardPresses.clear()
        updateSpeed()
        inputSince = SystemClock.uptimeMillis()
    }

    private fun updateSpeed() {
        val player = session ?: return
        val fast = fastForwardPresses.hasHeld
        if (player.doubleSpeed == fast) return
        player.doubleSpeed = fast
        speedBadge.visibility = if (fast) View.VISIBLE else View.GONE
    }
    private enum class SaveFailure(val message: String) {
        BATTERY("Save failed · check storage"),
        RESUME("In-game save safe · Resume not updated")
    }
    private var saveFailure: SaveFailure? = null
    private val appsKey = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!resumed || !hasWindowFocus() || intent.action != "$PACKAGE.APPS") return
            // A different signer could have installed a namesake helper before the real one.
            if (packageManager.checkSignatures(packageName, REMOTE) != PackageManager.SIGNATURE_MATCH) return
            try {
                if (packageManager.getPermissionInfo(SEND_APPS, 0).packageName != REMOTE) return
            } catch (_: PackageManager.NameNotFoundException) {
                return
            }
            @Suppress("DEPRECATION")
            val key = intent.getParcelableExtra<KeyEvent>("key") ?: return
            if (key.keyCode == KeyEvent.KEYCODE_ALL_APPS) dispatchKeyEvent(key)
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val caller = callingPackage
        slot = intent.getIntExtra("slot", -1)
        id = intent.getStringExtra("cart").orEmpty()
        val copy = intent.action == "$PACKAGE.COPY" && slot in 1..4
        val play = intent.action == "$PACKAGE.PLAY" && allowed(slot, id)
        val gate = if (copy) importing else occupied
        val shelf = caller == PACKAGE && play && slot == 1
        if (state != null || caller == null || (!shelf && !homePackage.matches(caller)) ||
            packageManager.checkSignatures(packageName, caller) != PackageManager.SIGNATURE_MATCH ||
            intent.getIntExtra("protocol", -1) != 1 || (!copy && !play) || !gate.compareAndSet(false, true)) {
            finish()
            return
        }
        ownership = gate
        ownerPackage = caller
        if (play) model = id.substringAfter('-').substringBefore('-').uppercase()
        if (shelf) fit = getSharedPreferences("shelf", MODE_PRIVATE).getBoolean("full", true)
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        setContentView(root)
        sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(if (shelf) Color.BLACK else 0xee05070a.toInt())
        }
        root.addView(sheet)
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { back() }
        }
        if (copy) {
            show("Choose your own .gb, .gbc or .gba file", "A private copy stays here. Your original is never changed.")
            val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*").putExtra(Intent.EXTRA_LOCAL_ONLY, true).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            try {
                startActivityForResult(pick, PICK)
            } catch (_: ActivityNotFoundException) {
                error("No document picker on this TV")
            } catch (_: SecurityException) {
                error("Document access was refused")
            }
            return
        }
        val screen = SurfaceView(this)
        root.addView(screen, 0)
        val player = Session(screen.holder, controls)
        session = player
        screen.holder.addCallback(this)
        if (!shelf) show("Opening cartridge")
        val fresh = intent.getBooleanExtra("fresh", false)
        val firstSlot = shelf && intent.getBooleanExtra("firstSlot", false)
        saving = firstSlot
        fun loaded(done: () -> Unit) = runOnUiThread {
            if (firstSlot) {
                saving = false
                resetPresses()
            }
            if (!closing) done()
        }
        worker.execute {
            try {
                val warning = player.load(applicationContext, HomeStorage(noBackupFilesDir, ownerPackage),
                    slot, id, fresh, firstSlot)
                loaded {
                    ready = true
                    if (warning != null) {
                        paused = true
                        menu(warning)
                    } else if (paused) menu() else begin()
                }
            } catch (e: Session.FirstSlotError) {
                loaded {
                    failed = true
                    val title = if (e.empty) "Slot 1 is empty" else "Slot 1 unavailable"
                    val panel = ConsoleMenu(this, title)
                    panel.mount(sheet)
                    panel.addAction("Return to shelf", Mark.EJECT) { finish() }.requestFocus()
                }
            } catch (_: LegacyCopy) {
                loaded { error("Earlier copy preserved · owner unknown. Import your own file again in this Home.") }
            } catch (_: IOException) {
                loaded { error("Cartridge or saves unavailable · check storage") }
            } catch (_: SecurityException) {
                loaded { error("Cartridge or saves unavailable · check storage") }
            } catch (_: LinkageError) {
                loaded { error("This player cannot run on this device") }
            }
        }
    }

    private fun result(action: String, cart: String) = Intent("$PACKAGE.$action").putExtra("protocol", 1)
        .putExtra("slot", slot).putExtra("cart", cart)

    @Deprecated("Framework document result")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        if (request != PICK || closing || ownership !== importing) return
        val uri = data?.data
        if (result != RESULT_OK || uri == null) return finish()
        if (uri.scheme != "content") return error("Choose a document from local storage")
        show("Copying cartridge", "Back cancels")
        worker.execute {
            try {
                val file = contentResolver.openFileDescriptor(uri, "r", picker) ?: throw IOException("No input")
                val (cart, title) = ParcelFileDescriptor.AutoCloseInputStream(file).use {
                    copyCartridge(HomeStorage(noBackupFilesDir, ownerPackage), slot, it) { picker.isCanceled }
                }
                release()
                runOnUiThread {
                    if (!closing) {
                        setResult(RESULT_OK, this.result("COPIED", cart).putExtra("title", title))
                        finish()
                    }
                }
            } catch (_: IOException) {
                runOnUiThread { error("Copy failed · check the file, drive and free space") }
            } catch (_: SecurityException) {
                runOnUiThread { error("Document access ended") }
            } catch (_: OperationCanceledException) {
                runOnUiThread { error("Copy cancelled") }
            } catch (_: IllegalArgumentException) {
                runOnUiThread { error("Choose a readable document") }
            }
        }
    }

    private fun show(title: String, details: String = "") {
        sheet.animate().cancel()
        sheet.alpha = 1f
        sheet.removeAllViews()
        sheet.visibility = View.VISIBLE
        fun text(value: String, size: Float) {
            sheet.addView(TextView(this).apply {
                text = value
                textSize = size
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                setPadding(20, 8, 20, 8)
            })
        }
        text(title, 25f)
        if (details.isNotEmpty()) text(details, 16f)
    }

    private fun choice(label: String, action: () -> Unit): Button = Button(this).also {
        it.text = label
        it.isAllCaps = false
        it.isFocusable = true
        it.setOnClickListener { button ->
            if (button.parent === sheet && button.isShown && resumed && hasWindowFocus() && !closing) action()
        }
        sheet.addView(it)
    }

    private fun error(reason: String) {
        if (closing) return
        resetPresses()
        failed = true
        stopPlaying()
        show(reason, "No new checkpoint confirmed")
        choice(if (ownerPackage == PACKAGE) "Return to shelf" else "Return to Home") { finish() }.requestFocus()
    }

    private fun toggleSize() {
        fit = !fit
        if (ownerPackage == PACKAGE) getSharedPreferences("shelf", MODE_PRIVATE).edit().putBoolean("full", fit).apply()
    }

    private fun showControls(panel: ConsoleMenu) {
        resetPresses()
        val active = turn.current(pads)
        val view = if (active == null) RemoteGuide(this, model == "GBA", remote)
            else PadGuide(this, model == "GBA", pads.connected, active.id)
        guide = view
        panel.guide(view)
    }

    private fun menu(status: String = "Paused", focus: Mark = Mark.PLAY) {
        if (closing || failed || !paused || guide != null || saving) return
        popMenu = null
        val title = if (status == "Paused") saveFailure?.message ?: status else status
        val panel = if (ownerPackage == PACKAGE) {
            sheet.setBackgroundColor(0xfa000000.toInt())
            ConsoleMenu(this, title).apply { mount(sheet) }
        } else {
            val keys = "D-pad · OK = A · Back or Red = B · Green = Start · Yellow = Select\nPause or Blue opens menu · Back here returns to Home"
            show(title, "$keys\n${session?.stats.orEmpty()}")
            null
        }
        fun option(label: String, mark: Mark, action: () -> Unit) =
            panel?.addAction(label, mark) {
                if (panel.parent === sheet && panel.isShown && resumed && hasWindowFocus() && !closing) action()
            } ?: choice(label, action)
        val play = option(if (panel == null) "Continue" else "Play", Mark.PLAY) { paused = false; begin() }
        val size = option(if (fit) "Size: Full" else "Size: Integer", Mark.SIZE) {
            toggleSize()
            menu(status, Mark.SIZE)
        }
        var target = if (focus == Mark.SIZE) size else play
        if (panel != null) {
            val active = turn.current(pads)
            if (active != null && pads.connected.size > 1) {
                val value = if (turn.shared) "Shared" else active.number.toString()
                fun change(step: Int) {
                    turn.advance(pads, step)
                    menu(status, Mark.CONTROLLER)
                }
                panel.previousController = { change(-1) }
                val controller = option("Controller: $value", Mark.CONTROLLER) { change(1) }
                if (focus == Mark.CONTROLLER) target = controller
            }
            val count = pads.connected.size
            val label = if (count > 1) "Controls: $count pads" else "Controls"
            val controls = option(label, Mark.PAD) { showControls(panel) }
            if (focus == Mark.PAD) target = controls
            val states = option("Save states", Mark.SAVES) { savesMenu() }
            if (focus == Mark.SAVES) target = states
        }
        val leave = when {
            saveFailure == SaveFailure.RESUME -> "Eject without resume"
            panel != null -> "Eject"
            else -> "Save and return"
        }
        option(leave, Mark.EJECT) { exit() }
        if (saveFailure == SaveFailure.BATTERY) option("Leave without saving", Mark.UNSAVED) { finish() }
        target.requestFocus()
    }

    private fun savePanel(title: String, parent: () -> Unit): ConsoleMenu {
        popMenu = parent
        return ConsoleMenu(this, title).apply { mount(sheet) }
    }

    private fun ConsoleMenu.action(label: String, click: () -> Unit) = addAction(label, Mark.SAVES) {
        if (parent === sheet && resumed && hasWindowFocus() && !closing && !saving) click()
    }

    private fun <T> onSaveWorker(
        failure: String,
        work: Session.() -> T,
        onFailure: (String) -> Unit = { menu(it) },
        done: (T) -> Unit
    ) {
        val player = session ?: return
        if (saving || !paused || closing) return
        fun complete(action: () -> Unit) = runOnUiThread {
            saving = false
            if (!closing && paused && !failed) action()
        }
        saving = true
        worker.execute {
            try {
                val result = player.work()
                complete { done(result) }
            } catch (_: Session.InvalidFrame) {
                complete { error("Restart failed · reopen the cartridge") }
            } catch (_: Session.RestoreError) {
                complete { menu("Restore failed · check storage · game unchanged") }
            } catch (_: IOException) {
                complete { onFailure(failure) }
            } catch (_: SecurityException) {
                complete { onFailure("Save access denied") }
            }
        }
    }

    private fun savesMenu(selected: Int = 1, status: String = "Save states", readFailure: String = "Cannot read saves") {
        onSaveWorker(readFailure, { previews() }) { images ->
            val panel = savePanel(status) { menu(focus = Mark.SAVES) }
            var slot = selected
            val cancel = { savesMenu(slot) }
            fun confirm(prompt: String, accept: String = "Confirm", operation: () -> Unit) {
                val dialog = savePanel(prompt, cancel)
                val safe = dialog.action("Cancel", cancel)
                dialog.action(accept, operation)
                safe.requestFocus()
            }
            fun load(source: Restart) {
                val failure = if (source == Restart.PREVIOUS) "No previous in-game save"
                    else "Save unavailable · game unchanged"
                onSaveWorker(failure, { restart(source, if (source == Restart.SLOT) slot else 0) }) {
                    popMenu = null
                    saveFailure = null
                    paused = false
                    begin()
                }
            }
            val read = panel.action("Load state") {
                confirm("Load slot $slot and replace current progress?") { load(Restart.SLOT) }
            }
            val write = panel.action("Write state") {
                val occupied = images[slot - 1].occupied
                val save = {
                    onSaveWorker("Cannot write state · check storage", { savePoint(slot, overwrite = occupied) }) {
                        savesMenu(slot, "Slot $slot written")
                    }
                }
                if (occupied) confirm("Overwrite slot $slot?", operation = save) else save()
            }
            val delete = panel.action("Delete state") {
                val index = slot
                confirm("Delete saved state in slot $index?", "Delete state") {
                    onSaveWorker("Cannot delete slot $index · check storage", { deletePoint(index) },
                        onFailure = { savesMenu(index, it, readFailure = it) }) {
                        savesMenu(index, "Slot $index deleted")
                    }
                }
            }
            fun select(index: Int) {
                slot = index
                val image = images[index - 1]
                read.isEnabled = image.image != null
                read.isFocusable = read.isEnabled
                delete.isEnabled = image.occupied
                delete.isFocusable = delete.isEnabled
            }
            select(selected)
            val row = panel.slots(images, ::select) {
                if (panel.parent === sheet && !saving) (if (read.isEnabled) read else write).requestFocus()
            }
            panel.action("In-game") {
                val game = savePanel("In-game", cancel)
                game.action("Title screen") {
                    confirm("Restart with your in-game save?") { load(Restart.TITLE) }
                }.requestFocus()
                game.action("Previous save") {
                    confirm("Restore previous in-game save?") { load(Restart.PREVIOUS) }
                }
            }
            row.getChildAt(selected - 1).requestFocus()
        }
    }

    private fun begin() {
        val player = session ?: return
        if (!ready || paused || playing || failed || closing || !resumed || !hasWindowFocus() || width == 0) return
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            paused = true
            return menu("Audio unavailable · try Continue")
        }
        playing = true
        val token = ++player.generation
        resetPresses()
        controls.reset(true, inputSince)
        val standalone = ownerPackage == PACKAGE
        if (!standalone) sheet.visibility = View.GONE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        player.resize(width, height, fit)
        worker.execute {
            try {
                player.play(token) {
                    if (standalone) runOnUiThread {
                        if (playing && player.generation == token) {
                            if (sheet.getChildAt(0) is ConsoleMenu) {
                                sheet.visibility = View.GONE
                            } else {
                                sheet.fadeTo(0f, REVEAL_MS) {
                                    if (playing && player.generation == token) sheet.visibility = View.GONE
                                }
                            }
                        }
                    }
                }
            } catch (_: Session.InvalidFrame) {
                runOnUiThread { error("The cartridge stopped producing valid frames") }
            } catch (_: Session.BatteryError) {
                runOnUiThread { if (player.generation == token) pause("Check game save storage") }
            } catch (_: IOException) {
                runOnUiThread { if (player.generation == token) pause("Picture or audio interrupted") }
            } catch (_: IllegalStateException) {
                runOnUiThread { if (player.generation == token) pause("Player unavailable") }
            } catch (_: IllegalArgumentException) {
                runOnUiThread { if (player.generation == token) pause("Picture or audio unavailable") }
            }
        }
    }

    private fun stopPlaying() {
        if (!playing) return
        playing = false
        session?.let { ++it.generation }
        controls.reset(false)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        audio.abandonAudioFocusRequest(focus)
    }

    private fun pause(status: String = "Paused") {
        val player = session ?: return
        if (closing || failed || paused) return
        resetPresses()
        paused = true
        stopPlaying()
        if (!ready) return
        val token = player.generation
        menu(status)
        worker.execute {
            val failure = try {
                if (player.checkpoint()) null else SaveFailure.RESUME
            } catch (_: IOException) {
                SaveFailure.BATTERY
            }
            runOnUiThread {
                if (paused && !closing && !failed && player.generation == token) {
                    if (saveFailure != failure) {
                        saveFailure = failure
                        menu(failure?.message ?: status)
                    } else if (guide == null && ownerPackage != PACKAGE) {
                        val text = sheet.getChildAt(1) as? TextView
                        text?.text = text.text.toString().substringBeforeLast('\n') + "\n" + player.stats
                    }
                }
            }
        }
    }

    private fun exit() {
        val player = session ?: return finish()
        if (closing) return
        closing = true
        val saveResume = saveFailure != SaveFailure.RESUME
        stopPlaying()
        if (ownerPackage == PACKAGE) {
            sheet.animate().cancel()
            sheet.setBackgroundColor(Color.BLACK)
            sheet.alpha = 1f
            sheet.removeAllViews()
        } else show("Returning to Home")
        worker.execute {
            try {
                if (!player.checkpoint(resume = saveResume)) {
                    runOnUiThread {
                        closing = false
                        saveFailure = SaveFailure.RESUME
                        menu()
                    }
                    return@execute
                }
                release()
                runOnUiThread {
                    if (player.committed) setResult(RESULT_OK, result("SAVED", id))
                    finish()
                    if (ownerPackage == PACKAGE) overridePendingTransition(0, 0)
                }
            } catch (_: IOException) {
                runOnUiThread {
                    closing = false
                    saveFailure = SaveFailure.BATTERY
                    menu()
                }
            }
        }
    }

    private fun back() {
        if (closing) return
        if (saving) return
        popMenu?.let { it(); return }
        if (guide != null) {
            guide = null
            resetPresses()
            menu(focus = Mark.PAD)
        } else if (session == null || failed || !ready) {
            closing = true
            picker.cancel()
            finish()
        } else if (!paused) {
            pause()
        } else if (ownerPackage == PACKAGE) {
            paused = false
            begin()
        } else exit()
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent) =
        (resumed && padMotion(event, pads, inputSince)) || super.dispatchGenericMotionEvent(event)

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (shortcut(event.keyCode, playing) == Shortcut.SYSTEM) return super.dispatchKeyEvent(event)
        if (saving || closing || !resumed || !hasWindowFocus() || event.downTime < inputSince) return true
        val pad = pads[event.deviceId]
        val code = pad?.device?.key(event) ?: event.keyCode
        val channel = event.pressChannel
        val down = event.action == KeyEvent.ACTION_DOWN
        val firstDown = down && event.repeatCount == 0 && !event.isCanceled
        val up = event.action == KeyEvent.ACTION_UP
        // Release the original physical hold even if the controller is no longer the active player.
        if (up && fastForwardPresses.key(event.deviceId, channel, event.downTime, down = false)) {
            updateSpeed()
            return true
        }
        guide?.let {
            if ((firstDown || up) && it.record(event.withCode(code), channel) && up && !event.isCanceled) back()
            return true
        }
        val standalone = ownerPackage == PACKAGE
        val physical = if (pad != null) padKey(code) else null
        val action = if (physical != null) pad?.map?.get(physical) else null
        val command = when {
            pad != null && !playing -> when (code) {
                KeyEvent.KEYCODE_BUTTON_A -> return super.dispatchKeyEvent(event.withCode(KeyEvent.KEYCODE_DPAD_CENTER))
                KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_START -> Shortcut.BACK
                else -> if (physical != null) return true else return super.dispatchKeyEvent(event.withCode(code))
            }
            physical != null && action == null -> return true
            action == PadAction.PAUSE -> Shortcut.MENU
            pad == null && playing && pads.connected.isNotEmpty() -> shortcut(code, false)
            else -> shortcut(code, playing)
        }
        if (playing && pads.connected.isNotEmpty() && command == Shortcut.NONE && !turn.accepts(pads, event.deviceId)) {
            return true
        }
        val bits = when {
            action != null -> action.bits(model == "GBA")
            pad != null -> button(code)
            standalone -> remote.button(code, model == "GBA")
            else -> button(code, advanceRemote = model == "GBA")
        }
        val speed = when {
            !playing -> 0
            action == PadAction.SPEED -> 2
            standalone && pad == null -> remote.speed(code)
            else -> 0
        }
        if (command == Shortcut.NONE && bits == 0 && speed == 0 ||
            command == Shortcut.MENU && !playing && !paused) {
            return if (action == null) super.dispatchKeyEvent(event.withCode(code)) else true
        }
        if (speed != 0) {
            if (firstDown) {
                if (speed == 2) {
                    fastForwardPresses.key(event.deviceId, channel, event.downTime, down = true)
                } else if (commandPresses.first(event.deviceId, channel, event.downTime)) {
                    fastForwardPresses.clearHeld()
                }
                updateSpeed()
            }
            return true
        }
        if (command != Shortcut.NONE) {
            if (firstDown && commandPresses.first(event.deviceId, channel, event.downTime)) {
                backPress.start(event.deviceId, channel, event.downTime)
            } else if (up && backPress.release(event.deviceId, channel, event.downTime) && !event.isCanceled) {
                if (playing || code != KeyEvent.KEYCODE_MEDIA_PAUSE) back()
            }
            return true
        }
        if (!playing) return super.dispatchKeyEvent(event)
        if (firstDown || up) controls.key(event.deviceId, channel, bits, event.downTime, down, event.isCanceled)
        return true
    }

    private fun updatePads(id: Int = -1) {
        val active = turn.current(pads)
        val changed = pads.refresh()
        val lost = active != null && pads[active.id] == null
        turn.reconcile(pads)
        if (id != -1) {
            backPress.clear(id)
            commandPresses.clear(id)
            fastForwardPresses.clear(id)
            updateSpeed()
            pads[id]?.clearMotion()
        }
        if (playing) {
            if (lost || (id != -1 && controls.used(id)) || (active == null && changed)) pause()
            return
        }
        if (!changed && id == -1) return
        resetPresses()
        guide?.clear()
        sheet.cancelPendingInputEvents()
        sheet.findFocus()?.isPressed = false
        if (changed && paused && ready && ownerPackage == PACKAGE && popMenu == null) {
            if (guide != null) showControls(sheet.getChildAt(0) as ConsoleMenu) else menu()
        }
    }

    override fun onInputDeviceRemoved(deviceId: Int) = updatePads(deviceId)
    override fun onInputDeviceChanged(deviceId: Int) = updatePads(deviceId)
    override fun onInputDeviceAdded(deviceId: Int) = updatePads()

    override fun surfaceCreated(holder: SurfaceHolder) = Unit
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
        width = w
        height = h
        if (playing) session?.resize(w, h, fit) else begin()
    }
    override fun surfaceDestroyed(holder: SurfaceHolder) {
        width = 0
        session?.detach()
        guide?.clear()
        pause()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (ownerPackage == PACKAGE) {
            val filter = IntentFilter("$PACKAGE.APPS")
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(appsKey, filter, SEND_APPS, null, RECEIVER_EXPORTED)
            else registerReceiver(appsKey, filter, SEND_APPS, null)
        }
        if (session != null) {
            inputs.registerInputDeviceListener(this, null)
            updatePads()
        }
        begin()
    }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        resetPresses()
        if (hasFocus) {
            begin()
        } else {
            guide?.clear()
            pads.connected.forEach { it.clearMotion() }
            pause()
        }
    }
    override fun onPause() {
        resumed = false
        if (ownerPackage == PACKAGE) unregisterReceiver(appsKey)
        resetPresses()
        guide?.clear()
        if (session != null) inputs.unregisterInputDeviceListener(this)
        pause()
        super.onPause()
    }
    // Serialized with load, copy and play. Release before reporting success so
    // an immediate relaunch cannot race the outgoing Activity's onDestroy.
    private fun release() {
        val gate = ownership ?: return
        ownership = null
        try {
            session?.close()
        } finally {
            gate.set(false)
        }
    }

    override fun onDestroy() {
        closing = true
        if (::root.isInitialized) sheet.animate().cancel()
        picker.cancel()
        stopPlaying()
        worker.execute { release() }
        worker.shutdown()
        super.onDestroy()
    }
}
