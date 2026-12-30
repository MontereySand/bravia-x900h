package dev.tvworkbench.game

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.view.SurfaceHolder
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.locks.LockSupport
import kotlin.math.roundToLong

internal object Core {
    init { System.loadLibrary("handheld") }
    external fun open(rom: ByteBuffer, system: Int, ram: ByteArray?, clock: ByteArray?): Double
    external fun restore(bytes: ByteArray): Boolean
    external fun frame(buttons: Int, image: Bitmap?, samples: ByteBuffer): Int
    external fun read(kind: Int): ByteArray?
    external fun close()
}

internal val gameAudio: AudioAttributes = AudioAttributes.Builder()
    .setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()

private const val RATE = 32768
private const val STEREO = AudioFormat.CHANNEL_OUT_STEREO
private const val PCM = AudioFormat.ENCODING_PCM_16BIT

internal fun gameTrack(): AudioTrack {
    val minimum = AudioTrack.getMinBufferSize(RATE, STEREO, PCM)
    if (minimum <= 0) throw IOException("Unsupported audio format")
    // Stereo PCM16 must end on a complete four-byte frame, including the device minimum.
    val frames = maxOf((minimum + 3) / 4, RATE / 12)
    return try {
        AudioTrack.Builder().setAudioAttributes(gameAudio)
            .setAudioFormat(AudioFormat.Builder().setEncoding(PCM).setSampleRate(RATE).setChannelMask(STEREO).build())
            .setBufferSizeInBytes(frames * 4).build()
    } catch (error: UnsupportedOperationException) {
        throw IOException("Game audio unavailable", error)
    }
}

/** Except for surface handoff and cancellation, the entire session lives on one worker. */
internal class Session(private val holder: SurfaceHolder, private val controls: Controls) {
    class InvalidFrame : IOException()
    class BatteryError : IOException()
    class RestoreError : IOException()
    class FirstSlotError(val empty: Boolean) : IOException()
    private val destination = Rect()
    private val paint = Paint().apply { isFilterBitmap = false }
    private var surfaceReady = false
    private lateinit var image: Bitmap
    private val samples = ByteBuffer.allocateDirect(8192)
    private var frameNs = 0.0
    private var saves: Saves? = null
    private var reopen: (() -> Cartridge)? = null
    private var resumePending = false
    @Volatile var doubleSpeed = false
    private var opened = false
    private var dirty = false
    var committed = false
        private set
    @Volatile var generation = 0
    @Volatile var stats = ""
        private set

    fun load(context: Context, home: HomeStorage, slot: Int, id: String, fresh: Boolean, firstSlot: Boolean = false): String? {
        val cart = cartridge(context, home, slot, id)
        val storage = Saves(home, slot, cart.system, cart.digest)
        saves = storage
        if (home.shelf) reopen = { cartridge(context, home, slot, id) }
        if (home.shelf && firstSlot) {
            committed = false
            val restored = storage.restoreFirstSlot { point ->
                start(cart, point)
                Core.restore(point.state!!)
            }
            if (!restored) throw FirstSlotError(!storage.occupied(1))
            committed = true
            image = Bitmap.createBitmap(cart.width, cart.height, Bitmap.Config.RGB_565)
            return null
        }
        val saved = storage.load(fresh)
        var snapshot = saved?.state
        if (home.shelf && !fresh && saved != null && storage.warning == null) {
            snapshot = try { storage.point(0)?.state } catch (_: IOException) { null }
        }
        start(cart, saved)
        val rejected = snapshot != null && !Core.restore(snapshot)
        if (rejected) {
            if (!home.shelf) storage.rejectSnapshot()
            start(cart, saved)
        }
        image = Bitmap.createBitmap(cart.width, cart.height, Bitmap.Config.RGB_565)
        return storage.warning ?: if (rejected) "Resume unavailable · using in-game save" else null
    }

    private fun start(cart: Cartridge, save: Save?) {
        if (opened) Core.close()
        val model = when (cart.system) { "GBA" -> 2; "GBC" -> 1; else -> 0 }
        val fps = Core.open(cart.bytes, model, save?.ram, save?.clock)
        opened = fps > 0
        if (!opened) throw IOException("Cartridge not supported")
        frameNs = 1_000_000_000.0 / fps
    }

    @Synchronized fun detach() { surfaceReady = false }

    @Synchronized fun resize(w: Int, h: Int, fit: Boolean) {
        if (w <= 0 || h <= 0 || !::image.isInitialized) return
        val (width, height) = picture(w, h, image.width, image.height, fit)
        val x = (w - width) / 2
        val y = (h - height) / 2
        destination.set(x, y, x + width, y + height)
        surfaceReady = true
    }

    @Synchronized private fun draw(): Boolean {
        if (!surfaceReady || !holder.surface.isValid) return false
        val canvas = holder.lockHardwareCanvas() ?: return false
        try {
            canvas.drawColor(Color.BLACK)
            canvas.drawBitmap(image, null, destination, paint)
        } finally {
            holder.unlockCanvasAndPost(canvas)
        }
        return true
    }

    fun play(token: Int, onFirstFrame: () -> Unit) {
        var awaitingFrame = true
        if (generation != token) return
        val audio = gameTrack()
        val diagnostics = saves?.batteryOnly != true
        val start = System.nanoTime()
        var base = start
        var frames = 0L
        var ticks = 0L
        var missed = 0L
        var maxInput = 0L
        var presses = 0
        try {
            audio.play()
            while (generation == token) {
                // Each core frame samples its own input. Only the last frame draws at 2×.
                val fast = doubleSpeed
                val finished = controls.sampleFrames(fast, { generation == token }) { keys, drawFrame ->
                    if (diagnostics && controls.sampledAt != 0L) {
                        maxInput = maxOf(maxInput, System.nanoTime() - controls.sampledAt)
                        ++presses
                    }
                    val count = Core.frame(keys, if (drawFrame) image else null, samples)
                    if (count < 0) {
                        dirty = false
                        resumePending = false
                        committed = false
                        throw InvalidFrame()
                    }
                    if (diagnostics) ++frames
                    dirty = true
                    resumePending = true
                    if (generation != token) return
                    if (count > 0) {
                        val bytes = if (fast) halfRate(samples, count) else count
                        if (!audio.writeFrame(samples, bytes) { generation == token }) return
                    }
                }
                if (!finished) return
                if (draw() && awaitingFrame) {
                    awaitingFrame = false
                    onFirstFrame()
                }
                ++ticks
                if (!diagnostics && ticks % 300L == 0L) {
                    try {
                        checkpoint(resume = false)
                    } catch (_: IOException) {
                        // Stop before more progress accumulates; pause retries the battery write.
                        throw BatteryError()
                    }
                }
                val now = System.nanoTime()
                val remaining = base + (ticks * frameNs).roundToLong() - now
                if (remaining > 0) LockSupport.parkNanos(remaining)
                else if (remaining < -frameNs * 3) {
                    // Don't burst a long queue of old frames after a scheduling stall.
                    base -= remaining
                    if (diagnostics) ++missed
                }
            }
        } finally {
            val elapsed = if (diagnostics) (System.nanoTime() - start) / 1_000_000 else 0L
            val underruns = try {
                if (diagnostics) audio.underrunCount else 0
            } finally {
                try {
                    audio.pause()
                    audio.flush()
                } finally {
                    audio.release()
                }
            }
            if (diagnostics) {
                stats = "$frames frames · $elapsed ms · $underruns underruns · $missed stalls · ${destination.width()}×${destination.height()}" +
                    " · ${android.os.Debug.getPss() / 1024} MiB PSS" +
                    if (presses > 0) " · $presses presses to core, max ${maxInput / 1_000_000} ms" else ""
            }
        }
    }

    private fun bytes(kind: Int) = Core.read(kind) ?: throw IOException("Checkpoint unavailable")

    // False means only the optional resume failed. Battery failures still throw.
    fun checkpoint(resume: Boolean = true): Boolean {
        val target = saves ?: return true
        if (dirty) {
            committed = false
            val ram = bytes(0)
            val clock = bytes(1)
            if (target.batteryOnly) {
                val previous = target.committedBattery
                if (previous == null || !ram.contentEquals(previous.ram) || !clock.contentEquals(previous.clock)) {
                    target.store(Save(ram, clock, null))
                }
            } else target.store(Save(ram, clock, bytes(2)))
            committed = true
            dirty = false
        }
        if (resume && resumePending && target.batteryOnly) {
            try {
                savePoint(0)
                resumePending = false
            } catch (_: IOException) {
                return false
            }
        }
        return true
    }

    fun deletePoint(index: Int) = shelf().deletePoint(index)

    private fun shelf() = saves?.takeIf { it.batteryOnly } ?: throw IOException("No shelf")

    fun savePoint(index: Int, overwrite: Boolean = false) {
        if (index != 0) checkpoint(resume = false)
        val current = shelf().committedBattery ?: throw IOException("Resume play first")
        val png = ByteArrayOutputStream()
        if (!image.compress(Bitmap.CompressFormat.PNG, 100, png)) throw IOException("Preview failed")
        shelf().savePoint(index, current.copy(state = bytes(2)), png.toByteArray(), overwrite)
    }

    fun previews() = (1..3).map { index ->
        val storage = shelf()
        val image = storage.preview(index)?.let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }
        SlotPreview(image, image != null || storage.occupied(index))
    }

    // Validate before touching the running game.
    fun restart(source: Restart, index: Int = 0) {
        val storage = shelf()
        checkpoint(resume = false)
        val before = storage.committedBattery ?: throw IOException("No battery save")
        val next = when (source) {
            Restart.TITLE -> before
            Restart.SLOT -> storage.point(index)
            Restart.PREVIOUS -> storage.previous()
        } ?: throw IOException("Save unavailable")
        val cart = reopen?.invoke() ?: throw IOException("Missing cartridge")
        val rollback = bytes(2)
        try {
            start(cart, next)
            if (next.state != null && !Core.restore(next.state)) throw IOException("Invalid snapshot")
            try {
                storage.restore(next, index)
            } catch (_: IOException) {
                throw RestoreError()
            } catch (_: SecurityException) {
                throw RestoreError()
            }
        } catch (error: IOException) {
            try { start(cart, before) } catch (_: IOException) { throw InvalidFrame() }
            if (!Core.restore(rollback)) throw InvalidFrame()
            throw error
        }
        doubleSpeed = false
        resumePending = false
        committed = true
    }

    fun close() {
        if (opened) {
            Core.close()
            opened = false
        }
        if (::image.isInitialized) image.recycle()
    }
}

internal enum class Restart { TITLE, SLOT, PREVIOUS }

// Keep the worker available for pause, saving and exit even if the audio sink stalls.
internal inline fun AudioTrack.writeFrame(samples: ByteBuffer, bytes: Int, playing: () -> Boolean): Boolean {
    var left = bytes
    var stalledAt = 0L
    samples.rewind()
    while (left > 0) {
        if (!playing()) return false
        val n = write(samples, left, AudioTrack.WRITE_NON_BLOCKING)
        if (n < 0) throw IOException("Audio stopped")
        if (n > 0) {
            left -= n
            stalledAt = 0L
            continue
        }
        val now = System.nanoTime()
        if (stalledAt == 0L) stalledAt = now
        if (now - stalledAt >= 250_000_000L) throw IOException("Audio stalled")
        LockSupport.parkNanos(2_000_000L)
    }
    return true
}

// Interleaved PCM16, little endian. Average adjacent stereo frames in place.
internal fun halfRate(samples: ByteBuffer, bytes: Int): Int {
    samples.order(java.nio.ByteOrder.LITTLE_ENDIAN)
    val end = bytes / 8 * 4
    var out = 0
    while (out < end) {
        samples.putShort(out, ((samples.getShort(out * 2) + samples.getShort(out * 2 + 4)) / 2).toShort())
        samples.putShort(out + 2, ((samples.getShort(out * 2 + 2) + samples.getShort(out * 2 + 6)) / 2).toShort())
        out += 4
    }
    return end
}
