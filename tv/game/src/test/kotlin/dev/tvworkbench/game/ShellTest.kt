package dev.tvworkbench.game

import org.junit.Assert.assertEquals
import org.junit.Test

class ShellTest {
    @Test fun advanceRegionOverridesPrefixAndFamily() {
        fun read(code: String) = shellFor(code.toByteArray().copyInto(ByteArray(512), 0xac), true)
        assertEquals(Shell(0xeceee8), read("RZWJ"))
        assertEquals(Shell(0x5f6264, true), read("RZWE"))
        assertEquals(Shell(0x2f8f4e), read("KYGP"))
        assertEquals(Shell(0x35353a), read("KYGJ"))
        assertEquals(Shell(0xc6c6c9), read("MXXE"))
    }

    @Test fun colorOnlyAndDualModeUseDifferentShellsUnlessOverridden() {
        val bytes = ByteArray(512)
        bytes[0x143] = 0xc0.toByte()
        assertEquals(Shell(0x7c7a8a, true), shellFor(bytes, false))
        bytes[0x143] = 0x80.toByte()
        assertEquals(Shell(0x333031), shellFor(bytes, false))
        "BXTJ".toByteArray().copyInto(bytes, 0x13f)
        assertEquals(Shell(0x86b9bf, true, true), shellFor(bytes, false))
        "AAUE".toByteArray().copyInto(bytes, 0x13f)
        assertEquals(Shell(0xb38b3a), shellFor(bytes, false))
        bytes[0x142] = 'J'.code.toByte()
        assertEquals(Shell(0x333031), shellFor(bytes, false))
    }
}
