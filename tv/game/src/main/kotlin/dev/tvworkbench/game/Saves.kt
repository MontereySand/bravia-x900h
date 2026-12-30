package dev.tvworkbench.game

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest

internal const val CORE = "mgba-0756cfb071bf1031b60777cfa02efa360a015c32-1"
internal fun ByteArray.hex() = joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
internal fun sha() = MessageDigest.getInstance("SHA-256")

internal data class Save(val ram: ByteArray, val clock: ByteArray, val state: ByteArray?)

private const val BATTERY_LIMIT = 131072
private const val CLOCK_LIMIT = 128
private const val STATE_LIMIT = 2097152
private const val PNG_LIMIT = 262144
private const val POINT_V2 = 0x54565032 // TVP2

private fun validBattery(ram: Int, clock: Int) =
    clock in 0..CLOCK_LIMIT && ram in 0..(BATTERY_LIMIT - clock)

// The shelf stages outside both committed generations. A single marker swap
// publishes the battery, its resume point and the last distinct RAM together.
internal class Saves(private val home: HomeStorage, slot: Int, system: String, digest: String, private val core: String = CORE) {
    init {
        require(slot in 1..4 && system in setOf("GB", "GBC", "GBA") && digest.matches(Regex("[0-9a-f]{64}")))
    }
    val batteryOnly = home.shelf
    private val path = "$slot/$system-$digest"
    private val owner = "${home.caller}/$path"
    private val dir = File(home.root, path)
    private val pointer = File(dir, "current")
    private data class Marker(val index: Int, val previous: Int, val legacy: Boolean = false)
    private var active = Marker(-1, -1)
    private var loaded = false
    var committedBattery: Save? = null
        private set
    var warning: String? = null
        private set

    private fun file(index: Int, kind: String) = File(dir, "$index.$kind")
    private fun tag(kind: String) = when (kind) {
        "snapshot" -> "$owner/$core/$kind"
        else -> "$owner/$kind"
    }.toByteArray()

    private fun checksum(kind: String, data: ByteArray): ByteArray = sha().run {
        update(tag(kind))
        digest(data)
    }

    private fun write(file: File, bytes: ByteArray) = FileOutputStream(file).use {
        it.write(bytes)
        it.fd.sync()
    }

    private fun quarantine(file: File) {
        if (file.exists()) Files.move(file.toPath(), File(dir, "${file.name}.damaged").toPath(), REPLACE_EXISTING)
    }

    // Explicit restore may displace both banks. Inaccessibility is not evidence of damage.
    private fun present(file: File, strict: Boolean = true): Boolean {
        if (!strict) return file.exists()
        val attributes = try {
            Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) {
            return false
        }
        if (!attributes.isRegularFile) throw IOException("Invalid save component")
        return true
    }

    private fun read(index: Int, kind: String, max: Int, strict: Boolean = false): ByteArray? {
        val file = file(index, kind)
        if (!present(file, strict)) return null
        return RandomAccessFile(file, "r").use { input ->
            if (input.length() !in 32L..(max + 32L)) return null
            val digest = ByteArray(32).also { input.readFully(it) }
            val data = ByteArray(input.length().toInt() - 32).also { input.readFully(it) }
            if (checksum(kind, data).contentEquals(digest)) data else null
        }
    }

    private fun marker() = RandomAccessFile(pointer, "r").use {
        val index = it.readByte().toInt()
        if (it.readByte().toInt() != 1 - index) throw IOException("Invalid save marker")
        if (it.length() == 2L && index in 0..1) return@use Marker(index, 1 - index, legacy = true)
        if (!batteryOnly || it.length() != 4L || index !in 0..2) throw IOException("Invalid save marker")
        val previous = it.readByte().toInt()
        if (previous !in -1..2 || previous == index || it.readByte().toInt() != 1 - previous) {
            throw IOException("Invalid backup marker")
        }
        Marker(index, previous)
    }

    private fun battery(index: Int, strict: Boolean = false): Save? {
        val ram = read(index, "ram", BATTERY_LIMIT, strict)
        if (ram == null && !strict) return null
        val clock = read(index, "clock", CLOCK_LIMIT, strict) ?: return null
        return if (ram != null && validBattery(ram.size, clock.size)) Save(ram, clock, null) else null
    }

    private fun selectMarker(marked: Boolean, strict: Boolean): Marker {
        if (marked) return marker()
        if (!strict && dir.exists() && dir.list() == null) throw IOException("Save folder unavailable")
        // An interrupted first write is disposable; never guess between older saves.
        fun pending(index: Int) = present(file(index, "pending"), strict)
        val parts = (0..(if (batteryOnly) 2 else 1)).filter {
            present(file(it, "ram"), strict) || present(file(it, "clock"), strict) ||
                present(file(it, "snapshot"), strict) || strict && (present(file(it, "resume")) || pending(it))
        }
        if (parts.isEmpty() || parts.singleOrNull() == 0 && pending(0)) return Marker(-1, -1)
        val index = parts.singleOrNull { !pending(it) } ?: throw IOException("Ambiguous save marker")
        return Marker(index, -1, legacy = !batteryOnly)
    }

    fun load(fresh: Boolean): Save? {
        loaded = false
        warning = null
        committedBattery = null
        val marked = pointer.exists()
        active = selectMarker(marked, strict = false)
        if (active.index < 0) {
            if (home.hasLegacySave(path)) {
                warning = "Earlier save preserved · owner unknown. Continue starts a separate save for this Home."
            }
            loaded = true
            return null
        }
        if (!marked) warning = "Save marker missing · recovered the only committed save"
        for (index in intArrayOf(active.index, active.previous)) {
            // A failed replacement may have written only one of the three
            // files. Never promote that staging side if the active copy fails.
            if (index < 0 || index != active.index && file(index, "pending").exists()) continue
            val save = battery(index)
            if (save == null) {
                warning = "Battery error · using the previous save"
                continue
            }
            if (index != active.index) {
                quarantine(file(active.index, "ram"))
                quarantine(file(active.index, "clock"))
                // Repair the marker before a new transaction can reuse the damaged side.
                commit(Marker(index, -1, legacy = !batteryOnly))
            }
            if (!pointer.exists()) commit(active)
            // A kill after the atomic marker swap can leave the committed
            // generation tagged pending. It must remain usable as a backup.
            Files.deleteIfExists(file(index, "pending").toPath())
            val state = if (fresh || batteryOnly) null else read(index, "snapshot", STATE_LIMIT)?.takeIf { it.isNotEmpty() }
            if (!batteryOnly && !fresh && state == null) rejectSnapshot()
            if (batteryOnly) committedBattery = save
            loaded = true
            return if (state == null) save else save.copy(state = state)
        }
        throw IOException("No intact battery save")
    }

    fun rejectSnapshot() {
        quarantine(file(active.index, "snapshot"))
        warning = "Checkpoint unavailable · starting with battery save"
    }

    private fun commit(marker: Marker) {
        val next = File(dir, "new")
        val index = marker.index
        val previous = marker.previous
        val bytes = if (marker.legacy) byteArrayOf(index.toByte(), (1 - index).toByte())
            else byteArrayOf(index.toByte(), (1 - index).toByte(), previous.toByte(), (1 - previous).toByte())
        write(next, bytes)
        Files.move(next.toPath(), pointer.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        active = marker
    }

    fun store(save: Save) {
        if (batteryOnly != (save.state == null)) throw IOException("Wrong save type")
        stage(save, null)
    }

    fun restore(save: Save, slot: Int) {
        shelfOnly()
        val thumbnail = if (save.state == null) null else preview(slot) ?: throw IOException("Missing slot preview")
        stage(save, thumbnail)
    }

    fun restoreFirstSlot(accept: (Save) -> Boolean): Boolean {
        shelfOnly()
        val record = readPoint(1, false) ?: return false
        val save = record.save!!
        if (!accept(save)) return false

        val marked = present(pointer)
        val from = selectMarker(marked, strict = true)
        val pendingPrevious = from.previous >= 0 && present(file(from.previous, "pending"))
        var keep = -1
        val rejected = mutableListOf<Int>()
        for (index in intArrayOf(from.index, from.previous)) {
            if (index < 0) continue
            present(file(index, "resume"))
            if (index == from.index) present(file(index, "pending"))
            else if (pendingPrevious) continue
            val old = battery(index, strict = true)
            if (old == null) {
                if (!marked || index == from.index && pendingPrevious) throw IOException("Uncertain save generation")
                rejected.add(index)
            } else if (keep == -1 && !save.ram.contentEquals(old.ram)) {
                keep = index
            }
        }
        if (rejected.isNotEmpty()) {
            val archive = Files.createTempDirectory(dir.toPath(), "damaged-")
            fun preserve(part: File) = Files.copy(part.toPath(), archive.resolve(part.name), NOFOLLOW_LINKS)
            preserve(pointer)
            for (index in rejected) {
                for (kind in listOf("ram", "clock", "resume", "pending")) {
                    val part = file(index, kind)
                    if (present(part)) preserve(part)
                }
            }
        }
        stage(save, record.thumbnail, from, keep)
        return true
    }

    private fun stage(save: Save, thumbnail: ByteArray?, restoreFrom: Marker? = null, keep: Int = -1) {
        val state = save.state
        if ((state != null && state.size !in 1..STATE_LIMIT) || !validBattery(save.ram.size, save.clock.size)) {
            throw IOException("Save too large")
        }
        if (restoreFrom == null && !loaded) load(fresh = true)
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Can't create saves")
        val from = restoreFrom ?: active
        val index = if (batteryOnly) (0..2).first { it != from.index && it != from.previous }
            else if (from.index == 0) 1 else 0
        if (restoreFrom != null) {
            for (kind in listOf("pending", "ram", "clock", "resume")) present(file(index, kind))
        }
        fun part(kind: String, bytes: ByteArray) {
            FileOutputStream(file(index, kind)).use {
                it.write(checksum(kind, bytes))
                it.write(bytes)
                it.fd.sync()
            }
        }
        val pending = file(index, "pending")
        write(pending, byteArrayOf(index.toByte()))
        part("ram", save.ram)
        part("clock", save.clock)
        if (batteryOnly) {
            val resume = file(index, "resume")
            if (state == null) Files.deleteIfExists(resume.toPath()) else writeRecord(resume, 0, save, thumbnail)
            val previous = if (restoreFrom != null) {
                present(File(dir, "new"))
                if (keep >= 0 && keep == from.index) Files.deleteIfExists(file(keep, "pending").toPath())
                keep
            } else if (save.ram.contentEquals(committedBattery?.ram)) active.previous else active.index
            commit(Marker(index, previous))
            committedBattery = if (state == null) save else save.copy(state = null)
            loaded = true
        } else {
            part("snapshot", state!!)
            commit(Marker(index, 1 - index, legacy = true))
        }
        pending.delete()
    }

    private fun shelfOnly() {
        if (!batteryOnly) throw IOException("Only available on the game shelf")
    }

    // Inspection must not run load's recovery or change the next store's target.
    private fun current(): Save {
        if (!pointer.exists()) throw IOException("No battery save")
        return battery(marker().index) ?: throw IOException("Damaged battery save")
    }

    fun previous(): Save? {
        shelfOnly()
        if (!pointer.exists()) return null
        val marker = marker()
        val index = marker.previous
        if (index < 0 || file(index, "pending").exists()) return null
        val previous = battery(index) ?: return null
        // Old two-file generations may already contain two ticks of the same RAM.
        val current = if (active == marker) committedBattery else battery(marker.index)
        return previous.takeUnless { it.ram.contentEquals(current?.ram) }
    }

    private fun checkAutomatic(ram: ByteArray, clock: ByteArray) {
        val saved = current()
        if (!ram.contentEquals(saved.ram) || !clock.contentEquals(saved.clock)) {
            throw IOException("Battery save has changed")
        }
    }

    private fun pointFile(slot: Int): File {
        shelfOnly()
        require(slot in 0..3)
        if (slot == 0 && pointer.exists()) {
            val marker = marker()
            if (!marker.legacy) return file(marker.index, "resume")
        }
        return file(slot, "point")
    }

    fun occupied(slot: Int) = !Files.notExists(pointFile(slot).toPath(), NOFOLLOW_LINKS)

    fun savePoint(slot: Int, save: Save, thumbnail: ByteArray, overwrite: Boolean = false) {
        val target = pointFile(slot)
        if (slot != 0 && !overwrite && occupied(slot)) throw IOException("Slot already occupied")
        if (save.state == null || save.state.size !in 1..STATE_LIMIT || thumbnail.size !in 1..PNG_LIMIT ||
            !validBattery(save.ram.size, save.clock.size)) throw IOException("Invalid save point")
        if (slot == 0) checkAutomatic(save.ram, save.clock)
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Can't create saves")
        writeRecord(target, slot, save, thumbnail)
    }

    fun deletePoint(slot: Int) {
        require(slot in 1..3)
        val target = pointFile(slot)
        if (!Files.isDirectory(home.root.toPath(), NOFOLLOW_LINKS) ||
            !Files.isDirectory(dir.parentFile!!.toPath(), NOFOLLOW_LINKS) ||
            !Files.isDirectory(dir.toPath(), NOFOLLOW_LINKS) ||
            !present(target)) throw IOException("Save unavailable")
        Files.delete(target.toPath())
    }

    fun point(slot: Int): Save? = readPoint(slot, false)?.save

    fun preview(slot: Int): ByteArray? = readPoint(slot, true)?.thumbnail

    private fun readPoint(slot: Int, previewOnly: Boolean): Record? {
        val target = pointFile(slot)
        if (!target.exists()) return null
        return try {
            readRecord(target, slot, previewOnly)
        } catch (_: IOException) {
            // A stale or unreadable point is never a reason to repair or replace a battery.
            null
        }
    }

    private class Record(val save: Save?, val thumbnail: ByteArray?)

    private fun recordDigest(slot: Int) = sha().apply { update("$owner/$core/point/$slot".toByteArray()) }

    private fun writeRecord(target: File, slot: Int, save: Save, thumbnail: ByteArray?) {
        val path = target.toPath()
        val next = path.resolveSibling("${target.name}.new")
        if (Files.isRegularFile(next, NOFOLLOW_LINKS)) Files.delete(next)
        val channel = FileChannel.open(next, CREATE_NEW, WRITE)
        try {
            channel.use {
                val digest = recordDigest(slot)
                val out = DataOutputStream(DigestOutputStream(Channels.newOutputStream(it), digest))
                out.writeInt(POINT_V2)
                out.writeInt(save.ram.size)
                out.writeInt(save.clock.size)
                out.writeInt(save.state!!.size)
                out.writeInt(thumbnail!!.size)
                out.write(thumbnail)
                // This independently verifiable prefix also seeds the payload checksum.
                out.write(digest.digest())
                out.write(save.ram)
                out.write(save.clock)
                out.write(save.state)
                out.write(digest.digest())
                it.force(true)
            }
            Files.move(next, path, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(next)
        }
    }

    private fun readRecord(target: File, slot: Int, previewOnly: Boolean): Record {
        val path = target.toPath()
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) throw IOException("Save unavailable")
        return FileChannel.open(path, READ, NOFOLLOW_LINKS).use { channel ->
            val digest = recordDigest(slot)
            val input = DataInputStream(DigestInputStream(Channels.newInputStream(channel), digest))
            fun bytes(size: Int) = ByteArray(size).also { input.readFully(it) }
            fun verify() {
                if (!digest.digest().contentEquals(bytes(32))) throw IOException("Save checksum mismatch")
            }

            val magic = input.readInt()
            if (magic != POINT_V2) throw IOException("Wrong save version")
            val ramSize = input.readInt()
            val clockSize = input.readInt()
            if (!validBattery(ramSize, clockSize)) throw IOException("Invalid battery size")
            val stateSize = input.readInt()
            val pngSize = input.readInt()
            if (stateSize !in 1..STATE_LIMIT || pngSize !in 1..PNG_LIMIT) {
                throw IOException("Invalid save point size")
            }
            val overhead = 20L + 32 + 32
            if (channel.size() != overhead + ramSize + clockSize + stateSize + pngSize) {
                throw IOException("Invalid save length")
            }
            val thumbnail = bytes(pngSize).also { verify() }
            if (previewOnly && slot != 0) return Record(null, thumbnail)
            val ram = bytes(ramSize)
            val clock = bytes(clockSize)
            if (slot == 0) checkAutomatic(ram, clock)
            if (previewOnly) return Record(null, thumbnail)
            val state = bytes(stateSize)
            verify()
            Record(Save(ram, clock, state), thumbnail)
        }
    }
}
