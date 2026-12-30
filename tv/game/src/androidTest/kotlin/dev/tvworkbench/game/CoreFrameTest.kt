package dev.tvworkbench.game

import android.graphics.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CoreFrameTest {
    // Original ARM diagnostic: alternate the backdrop each frame. Run at 262144 Hz
    // on lines 0..119, then 32768 Hz through VBlank (where retro_run returns).
    private fun rateSwitchingGame() = ByteBuffer.allocateDirect(32768).order(ByteOrder.LITTLE_ENDIAN).apply {
        putInt(0, 0xea00002e.toInt()) // b 0xc0
        put(0xb2, 0x96.toByte())
        position(0xc0)
        putInt(0xe3a00301.toInt()) // mov r0, #0x04000000 (I/O)
        putInt(0xe3a01c02.toInt()) // mov r1, #0x0200
        putInt(0xe3812903.toInt()) // orr r2, r1, #0xc000
        putInt(0xe3a04405.toInt()) // mov r4, #0x05000000 (palette)
        putInt(0xe3a05000.toInt()) // mov r5, #0
        putInt(0xe1c050b0.toInt()) // strh r5, [r0] (display on)
        putInt(0xe1d030b6.toInt()) // ldrh r3, [r0, #6] (VCOUNT)
        putInt(0xe3530000.toInt()) // cmp r3, #0
        putInt(0x1afffffc)         // bne back to VCOUNT
        putInt(0xe1c028b8.toInt()) // strh r2, [r0, #0x88] (SOUNDBIAS)
        putInt(0xe225501f.toInt()) // eor r5, r5, #31
        putInt(0xe1c450b0.toInt()) // strh r5, [r4]
        putInt(0xe1d030b6.toInt()) // ldrh r3, [r0, #6]
        putInt(0xe3530078.toInt()) // cmp r3, #120
        putInt(0x1afffffc)         // bne back to VCOUNT
        putInt(0xe1c018b8.toInt()) // strh r1, [r0, #0x88]
        putInt(0xeafffff4.toInt()) // b back to first VCOUNT
        rewind()
    }

    @Test fun midFrameRateSwitchKeepsStereoTimingWithOrWithoutBitmap() {
        val frame = Bitmap.createBitmap(240, 160, Bitmap.Config.RGB_565)
        val samples = ByteBuffer.allocateDirect(8192)
        fun advance(image: Bitmap?) {
            val bytes = Core.frame(0, image, samples)
            // 280896 cycles / 512 cycles per stereo pair, in two-pair audio events.
            assertTrue("unexpected PCM byte count: $bytes", bytes == 548 * 4 || bytes == 550 * 4)
        }
        try {
            assertTrue(Core.open(rateSwitchingGame(), 2, null, null) > 0)
            assertTrue(Core.frame(0, null, samples) >= 0) // partial boot frame
            advance(frame)
            val color = frame.getPixel(120, 80)
            advance(null)
            advance(frame)
            assertEquals(color, frame.getPixel(120, 80))
            advance(frame)
            assertNotEquals(color, frame.getPixel(120, 80))
            assertEquals(-1, Core.frame(0, null, ByteBuffer.allocateDirect(4)))
        } finally {
            Core.close()
            frame.recycle()
        }
    }
}
