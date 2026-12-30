package dev.tvworkbench.game

/** slot-ui/shell.rs v1.16.0. The header, not the shelf name, selects the plastic. */
internal data class Shell(val rgb: Int, val clear: Boolean = false, val glitter: Boolean = false, val rounded: Boolean? = null)

internal fun shellFor(header: ByteArray, advance: Boolean): Shell {
    if (advance) {
        val code = String(header, 0xac, 4, Charsets.US_ASCII)
        return when (code) {
            "KYGE", "KYGP" -> Shell(0x2f8f4e)
            "RZWJ" -> Shell(0xeceee8)
            else -> when (code.take(3)) {
                "AXV" -> Shell(0xc2332e, true)
                "AXP" -> Shell(0x2f5cc0, true)
                "BPE" -> Shell(0x399c3c, true)
                "BPR" -> Shell(0xd85224)
                "BPG" -> Shell(0x63b044)
                "U3I", "U32", "U33" -> Shell(0xd9dbd8, true)
                "V49" -> Shell(0xa9513b)
                "RZW" -> Shell(0x5f6264, true)
                else -> Shell(if (code[0] == 'M') 0xc6c6c9 else 0x35353a)
            }
        }
    }
    val code = String(header, 0x13f, 4, Charsets.US_ASCII)
    if (code.all { it in 'A'..'Z' || it in '0'..'9' }) {
        when (code) {
            "AAUJ", "AAXJ" -> return Shell(0x333031)
            "VPHJ" -> return Shell(0xe2b413)
        }
        when (code.take(3)) {
            "AAU" -> return Shell(0xb38b3a)
            "AAX" -> return Shell(0xa9aaa7)
            "BYT", "BXT" -> return Shell(0x86b9bf, true, true)
            "KTN", "KKK" -> return Shell(0xec94b4, true)
            "KCE" -> return Shell(0x1f9fb6, true)
            "VCA" -> return Shell(0xf0a95e, true)
            "BMG" -> return Shell(0x333031)
        }
    }
    if (header[0x14a].toInt() != 0) {
        when (String(header, 0x134, 11, Charsets.US_ASCII).substringBefore('\u0000').trim()) {
            "POKEMON RED" -> return Shell(0xc0282c)
            "POKEMON BLU" -> return Shell(0x2b3a88)
            "POKEMON YEL" -> return Shell(0xe9a826)
        }
    }
    return when (header[0x143].toInt() and 255) {
        0x80 -> Shell(0x333031)
        0xc0 -> Shell(0x7c7a8a, true)
        else -> Shell(0x9a978f)
    }
}
