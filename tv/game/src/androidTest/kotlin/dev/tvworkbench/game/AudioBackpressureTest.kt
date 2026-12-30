package dev.tvworkbench.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.nio.ByteBuffer

class AudioBackpressureTest {
    @Test(timeout = 4_000) fun fullStoppedTrackYieldsToPauseAndDoesNotHangOnDisconnect() {
        val track = gameTrack()
        try {
            // A stopped streaming track never drains. Supply more PCM than it can accept.
            val pcm = ByteBuffer.allocateDirect(track.bufferCapacityInFrames * 8)
            var polls = 0
            assertFalse(track.writeFrame(pcm, pcm.capacity()) { ++polls < 3 })
            assertTrue(pcm.position() in 1 until pcm.capacity())
            try {
                track.writeFrame(pcm, pcm.capacity()) { true }
                fail("An unresponsive audio device should cause a recoverable pause")
            } catch (e: IOException) {
                assertEquals("Audio stalled", e.message)
            }
        } finally {
            track.release()
        }
    }
}
