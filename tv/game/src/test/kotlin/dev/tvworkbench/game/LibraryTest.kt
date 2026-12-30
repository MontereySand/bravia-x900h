package dev.tvworkbench.game

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LibraryTest {
    @get:Rule val temp = TemporaryFolder()
    private val file get() = File(temp.root, "library.zip")
    private val library get() = Library(file)

    private fun cart(flag: Int) = ByteArray(65536).apply {
        byteArrayOf(0xce.toByte(), 0xed.toByte(), 0x66, 0x66).copyInto(this, 0x104)
        this[0x143] = flag.toByte()
        this[0x148] = 1
        this[0x14d] = (-25 - flag - 1).toByte()
        this[lastIndex] = 42
    }

    private fun pack(vararg files: Pair<String, ByteArray>) {
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((name, bytes) in files) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }

    @Test fun dualModeKeepsShelfAndReturnsCompleteDirectBuffer() {
        val bytes = cart(0x80)
        val id = sha().digest(bytes).hex()
        val art = byteArrayOf(1, 2, 3)
        val cover = byteArrayOf(9, 8, 7)
        pack("catalog.tsv" to "GB\t$id\tÉpreuve\n".toByteArray(), "roms/$id" to bytes,
            "labels/$id.png" to art, "boxes/$id" to cover)
        val shelf = library
        assertEquals(listOf(CartEntry("GB", id, "Épreuve")), shelf.entries())
        val images = shelf.artwork(id)
        assertArrayEquals(art, images.label)
        assertArrayEquals(cover, images.box)
        val loaded = shelf.rom("GB", id)
        assertEquals("GB", loaded.system)
        assertEquals(id, loaded.digest)
        assertTrue(loaded.bytes.isDirect)
        assertEquals(0, loaded.bytes.position())
        assertEquals(bytes.size, loaded.bytes.remaining())
        assertArrayEquals(bytes, ByteArray(bytes.size).also { loaded.bytes.get(it) })
        bytes[bytes.lastIndex] = 0
        pack("roms/$id" to bytes)
        assertNull(shelf.artwork(id).label)
        assertNull(shelf.artwork(id).box)
        assertThrows(IOException::class.java) { shelf.rom("GB", id) }
    }

    @Test fun matchingDigestCannotBypassHeaderOrShelfChecks() {
        val color = cart(0xc0)
        val id = sha().digest(color).hex()
        pack("roms/$id" to color)
        assertEquals("GBC", library.rom("GBC", id).system)
        assertThrows(IOException::class.java) { library.rom("GB", id) }
        assertThrows(IOException::class.java) { library.rom("GBA", id) }
        color[0x14d] = 0
        val broken = sha().digest(color).hex()
        pack("roms/$broken" to color)
        assertThrows(IOException::class.java) { library.rom("GBC", broken) }
    }

    @Test fun rejectsMalformedCatalogAndUnexpectedPayloads() {
        val id = "a".repeat(64)
        val row = "GB\t$id\tA\n"
        val rom = "roms/$id" to ByteArray(512)
        assertThrows(IOException::class.java) { library.entries() }
        for (text in listOf(row + row, row + "\n", row.uppercase(), row.replace("GB", "X"),
            "GB\t$id\tA\tB\n", "GB\t$id\t../A\n", "GB\t$id\tA\r\n", "GB\t$id\t${"A".repeat(161)}\n")) {
            pack("catalog.tsv" to text.toByteArray(), rom)
            assertThrows(IOException::class.java) { library.entries() }
        }
        val malformed = row.toByteArray().apply { this[lastIndex - 1] = -1 }
        pack("catalog.tsv" to malformed, rom)
        assertThrows(IOException::class.java) { library.entries() }
        pack("catalog.tsv" to row.toByteArray(), rom, "extra/file" to byteArrayOf(1))
        assertThrows(IOException::class.java) { library.entries() }
    }

    @Test fun displayNamesDropDumpTagsWithoutMergingEditions() {
        val a = "a".repeat(64)
        val b = "b".repeat(64)
        val c = "c".repeat(64)
        val catalog = "GB\t$a\tOrbit (USA)\nGB\t$b\tOrbit (Europe)\nGBA\t$c\tOrbit (Night) - Dock (USA, Europe) (En,Fr) (Rev 2)\n"
        pack("catalog.tsv" to catalog.toByteArray(), "roms/$a" to ByteArray(512),
            "roms/$b" to ByteArray(512), "roms/$c" to ByteArray(512))
        assertEquals(listOf("Orbit (USA)", "Orbit (Europe)", "Orbit (Night): Dock"), library.entries().map { it.title })
        assertEquals("Dock", shortTitle("Dock (v1.3.0) (SGB Enhanced)"))
        assertEquals("Orbit", shortTitle("Orbit (USA, Europe) (CGB+SGB Enhanced)"))
        assertEquals("Orbit: Solar Version", shortTitle("Orbit - Solar Version (USA, Europe) (CGB+SGB Enhanced)"))
        assertEquals("Épreuve Lunar Version", shortTitle("Épreuve Lunar Version (World)"))
        assertEquals("Orbit: Special Dawn Edition", shortTitle("Orbit - Special Dawn Edition (Rev 2)"))
    }

    @Test fun channelJumpsUseDisplayInitialEvenInOlderFilenameOrderedPacks() {
        val titles = listOf("Series 1", "The Series 2 - A", "Series 10", "tower", "Zone")
        val ids = titles.indices.map { it.toString().repeat(64) }
        val catalog = ids.indices.joinToString("") { "GB\t${ids[it]}\t${titles[it]}\n" }
        pack("catalog.tsv" to catalog.toByteArray(), *ids.map { "roms/$it" to ByteArray(512) }.toTypedArray())
        val row = library.entries().shelfOrder()
        assertEquals(listOf("Series 1", "Series 10", "The Series 2: A", "tower", "Zone"), row.map { it.title })
        assertEquals(ids[1], row[row.channelJump(0, 1)].digest)
        assertEquals("Zone", row[row.channelJump(2, 1)].title)
        assertEquals("Series 10", row[row.channelJump(3, -1)].title)
        assertEquals("Zone", row[row.channelJump(0, -1)].title)
        assertEquals("Series 1", row[row.channelJump(4, 1)].title)
        assertEquals(1, row.take(2).channelJump(1, 1))
    }

    @Test fun customizedPlasticSurvivesTitleCleanupAndRejectsUnknownFinishes() {
        val id = "b".repeat(64)
        val rom = "roms/$id" to ByteArray(512)
        val row = "GBA\t$id\tOrbit (USA)\tauto 511a84 "
        pack("catalog.tsv" to "${row}glitter\n".toByteArray(), rom)
        assertEquals(CartEntry("GBA", id, "Orbit", Shell(0x511a84, true, true)), library.entries().single())
        pack("catalog.tsv" to "${row}unknown\n".toByteArray(), rom)
        assertThrows(IOException::class.java) { library.entries() }
    }

    @Test fun onlySelectedPayloadIsReadAndBounded() {
        val id = "a".repeat(64)
        val oversize = ByteArray(4 * 1024 * 1024 + 1)
        val image = byteArrayOf(1, 2, 3)
        pack("catalog.tsv" to "GB\t$id\tA\n".toByteArray(), "roms/$id" to ByteArray(512),
            "labels/$id.png" to oversize, "boxes/$id" to image)
        assertEquals(id, library.entries().single().digest)
        val badLabel = library.artwork(id)
        assertNull(badLabel.label)
        assertArrayEquals(image, badLabel.box)
        assertThrows(IOException::class.java) { library.artwork("../$id") }
        pack("labels/$id.png" to image, "boxes/$id" to oversize)
        val badCover = library.artwork(id)
        assertArrayEquals(image, badCover.label)
        assertNull(badCover.box)
        assertThrows(IOException::class.java) { library.artwork(id, ByteArray(512)) }
        assertThrows(IOException::class.java) { library.rom("GB", id) }
    }
}
