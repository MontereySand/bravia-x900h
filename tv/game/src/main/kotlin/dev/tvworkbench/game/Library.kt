package dev.tvworkbench.game

import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

internal data class CartEntry(val system: String, val digest: String, val title: String, val shell: Shell? = null)

private val CartEntry.initial get() = Character.toUpperCase(title.codePointAt(0))

// Older archives used the filename's initial before moving trailing articles.
// A stable grouping also keeps the packer's natural number order within each letter.
internal fun List<CartEntry>.shelfOrder() = sortedBy { it.initial }

internal fun List<CartEntry>.channelJump(index: Int, step: Int): Int {
    val initial = this[index].initial
    var next = index
    do {
        next = Math.floorMod(next + step, size)
    } while (next != index && this[next].initial == initial)
    return next
}

// Strip only known dump suffixes, not parenthesized words that belong to a title.
private val releaseTags = Regex(
    """(?: +\((?:USA|USA, Europe|USA, Australia|Europe|World|Japan|En(?:,[A-Z][a-z])+|Rev \d+|[vV]?\d+(?:\.\d+)+|(?:C?GB\+)?SGB Enhanced|GB Compatible)\))+$"""
)

internal fun shortTitle(raw: String): String {
    val name = raw.replace(releaseTags, "")
    return name.replaceFirst(" - ", ": ").ifBlank { raw }
}

private const val MAX_CARTS = 512
private val digestPattern = Regex("[0-9a-f]{64}")
private val systems = setOf("GBA", "GBC", "GB")
private val choice = Regex("""(auto|notched|rounded) ([0-9a-fA-F]{6}) (solid|clear|glitter)""")

private fun shellChoice(value: String): Shell {
    val (shape, rgb, finish) = choice.matchEntire(value)?.destructured ?: invalid()
    val rounded = when (shape) { "rounded" -> true; "notched" -> false; else -> null }
    return Shell(rgb.toInt(16), finish != "solid", finish == "glitter", rounded)
}

private fun invalid(): Nothing = throw IOException("Invalid cartridge library")

private fun ZipFile.payload(name: String, limit: Int): ByteArray? {
    val entry = getEntry(name) ?: return null
    if (entry.name != name || entry.size !in 1L..limit.toLong()) invalid()
    val bytes = ByteArray(entry.size.toInt())
    DataInputStream(getInputStream(entry)).use {
        it.readFully(bytes)
        if (it.read() != -1) invalid()
    }
    return bytes
}

private fun ZipFile.cartridgeEntry(digest: String): ZipEntry {
    val name = "roms/$digest"
    val entry = getEntry(name) ?: invalid()
    if (entry.name != name || entry.size !in 512L..(32L * 1024 * 1024)) invalid()
    return entry
}

internal class Artwork(val label: ByteArray?, val box: ByteArray?)

internal class Library(private val file: File) {
    fun entries(): List<CartEntry> = ZipFile(file).use { zip ->
        if (zip.size() > 1 + 3 * MAX_CARTS) invalid()
        val bytes = zip.payload("catalog.tsv", MAX_CARTS * 720) ?: invalid()
        if (bytes.last() != '\n'.code.toByte()) invalid()
        val catalog = bytes.decodeToString(endIndex = bytes.lastIndex, throwOnInvalidSequence = true)
        val allowed = hashSetOf("catalog.tsv")
        val carts = mutableListOf<CartEntry>()
        for (line in catalog.splitToSequence('\n')) {
            val fields = line.split('\t', limit = 4)
            if (fields.size < 3 || carts.size == MAX_CARTS) invalid()
            val (system, digest, title) = fields
            if (system !in systems || !digestPattern.matches(digest) || !allowed.add("roms/$digest")) invalid()
            if (title.isBlank() || title.codePointCount(0, title.length) > 160 ||
                title.any { it.isISOControl() || it == '/' || it == '\\' }) invalid()
            zip.cartridgeEntry(digest)
            allowed.add("labels/$digest.png")
            allowed.add("boxes/$digest")
            carts.add(CartEntry(system, digest, title, fields.getOrNull(3)?.let(::shellChoice)))
        }
        for (entry in zip.entries()) if (!allowed.remove(entry.name)) invalid()
        val names = carts.map { it.system to shortTitle(it.title) }
        val counts = names.groupingBy { it }.eachCount()
        carts.mapIndexed { i, cart ->
            if (counts[names[i]] == 1) cart.copy(title = names[i].second) else cart
        }
    }

    fun rom(system: String, digest: String): Cartridge {
        if (system !in systems || !digestPattern.matches(digest)) invalid()
        return ZipFile(file).use { zip ->
            val entry = zip.cartridgeEntry(digest)
            val size = entry.size.toInt()
            DataInputStream(zip.getInputStream(entry)).use { input ->
                val header = ByteArray(512)
                input.readFully(header)
                val model = identify(header, size).first
                val dual = system == "GB" && model == "GBC" && header[0x143] == 0x80.toByte()
                if (system != model && !dual) invalid()
                val hash = sha()
                hash.update(header)
                val bytes = ByteBuffer.allocateDirect(size)
                bytes.put(header)
                val chunk = ByteArray(minOf(32768, bytes.remaining()))
                while (bytes.hasRemaining()) {
                    val count = minOf(chunk.size, bytes.remaining())
                    input.readFully(chunk, 0, count)
                    hash.update(chunk, 0, count)
                    bytes.put(chunk, 0, count)
                }
                if (input.read() != -1 || hash.digest().hex() != digest) invalid()
                bytes.rewind()
                Cartridge(system, digest, bytes)
            }
        }
    }

    fun artwork(digest: String, header: ByteArray? = null, includeBox: Boolean = true,
                includeLabel: Boolean = true): Artwork {
        if (!digestPattern.matches(digest)) invalid()
        return ZipFile(file).use { zip ->
            if (header != null) {
                DataInputStream(zip.getInputStream(zip.cartridgeEntry(digest))).use { it.readFully(header) }
            }
            fun image(path: String): ByteArray? = try {
                zip.payload(path, 4 * 1024 * 1024)
            } catch (_: IOException) {
                // A broken picture does not invalidate the cartridge or the other image.
                null
            }
            Artwork(if (includeLabel) image("labels/$digest.png") else null,
                if (includeBox) image("boxes/$digest") else null)
        }
    }
}
