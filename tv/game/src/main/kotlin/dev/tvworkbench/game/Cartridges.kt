package dev.tvworkbench.game

import android.content.Context
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE

internal val homePackage = Regex("""dev\.tvworkbench\.home""")
internal class LegacyCopy : IOException()

// The package comes from Android's verified activity caller, never an Intent extra.
// Unscoped files predate caller identity; inspect existence only, never adopt them.
internal class HomeStorage(private val base: File, val caller: String) {
    val shelf = caller == PACKAGE
    init { require(shelf || homePackage.matches(caller)) }
    val root = File(base, caller)

    fun hasLegacySave(path: String) = File(base, path).isDirectory

    fun imported(slot: Int, id: String): File {
        require(slot in 1..4 && imports.matches(id))
        val path = "copies/$slot/$id"
        val scoped = File(root, path)
        if (!scoped.exists() && File(base, path).isFile) throw LegacyCopy()
        return scoped
    }
}

private const val ROM_LIMIT = 32 * 1024 * 1024
private val imports = Regex("own-(GBA|GBC|GB)-([0-9a-f]{64})")

internal data class Cartridge(val system: String, val digest: String, val bytes: ByteBuffer) {
    val advance get() = system == "GBA"
    val width get() = if (advance) 240 else 160
    val height get() = if (advance) 160 else 144
}

internal fun allowed(slot: Int, id: String) = slot in 1..4 && imports.matches(id)

internal fun cartridge(context: Context, home: HomeStorage, slot: Int, id: String): Cartridge {
    require(allowed(slot, id))
    val (_, system, digest) = imports.matchEntire(id)!!.groupValues
    if (home.shelf) return context.library().rom(system, digest)
    FileInputStream(home.imported(slot, id)).use {
        if (it.channel.size() !in 512L..ROM_LIMIT.toLong()) throw IOException("Missing copy")
        val bytes = it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.channel.size())
        if (sha().apply { update(bytes) }.digest().hex() != digest) throw IOException("Copy damaged")
        bytes.rewind()
        return Cartridge(system, digest, bytes)
    }
}

internal fun identify(header: ByteArray, size: Int): Pair<String, String> {
    fun byte(i: Int) = header[i].toInt() and 255
    fun valid(range: IntRange) = (range.sumOf { byte(it) } + 25) and 255 == 0
    val system = when {
        size >= 512 && byte(3) == 0xea && byte(0xb2) == 0x96 && valid(0xa0..0xbd) -> "GBA"
        size in 32768..8388608 && size % 16384 == 0 && byte(0x104) == 0xce && byte(0x105) == 0xed &&
            byte(0x106) == 0x66 && byte(0x107) == 0x66 && valid(0x134..0x14d) -> {
            val expected = when (val code = byte(0x148)) {
                in 0..8 -> 32768 shl code
                0x52 -> 72 * 16384
                0x53 -> 80 * 16384
                0x54 -> 96 * 16384
                else -> throw IOException("Unsupported ROM size")
            }
            if (size < expected) throw IOException("Incomplete cartridge")
            if (byte(0x143) and 128 != 0) "GBC" else "GB"
        }
        else -> throw IOException("Invalid cartridge header")
    }
    val titleRange = if (system == "GBA") 0xa0..0xab else 0x134..0x13e
    val title = buildString {
        for (i in titleRange) {
            if (byte(i) !in 32..126) break
            append(byte(i).toChar())
        }
    }.trim().ifEmpty { "$system cartridge" }
    return system to title
}

internal fun copyCartridge(home: HomeStorage, slot: Int, stream: InputStream, cancelled: () -> Boolean = { false }): Pair<String, String> {
    require(slot in 1..4)
    val dir = File(home.root, "copies/$slot")
    if (!dir.isDirectory && !dir.mkdirs()) throw IOException("No copy storage")
    val temp = File(dir, "incoming")
    val hash = sha()
    val header = ByteArray(512)
    val buffer = ByteArray(32768)
    var size = 0
    try {
        FileOutputStream(temp).use { output ->
            while (true) {
                if (cancelled()) throw IOException("Cancelled")
                val n = stream.read(buffer)
                if (n == -1) break
                if (n == 0 || size + n > ROM_LIMIT) throw IOException("Invalid copy")
                if (size < header.size) buffer.copyInto(header, size, 0, minOf(n, header.size - size))
                hash.update(buffer, 0, n)
                output.write(buffer, 0, n)
                size += n
            }
            output.fd.sync()
        }
        val (system, title) = identify(header, size)
        val id = "own-$system-${hash.digest().hex()}"
        if (cancelled()) throw IOException("Cancelled")
        Files.move(temp.toPath(), File(dir, id).toPath(), ATOMIC_MOVE)
        return id to title
    } finally {
        temp.delete()
    }
}
