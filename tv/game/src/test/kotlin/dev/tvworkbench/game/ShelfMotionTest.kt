package dev.tvworkbench.game

import org.junit.Assert.*
import org.junit.Test

class ShelfMotionTest {
    @Test fun warmingAndTrimmingKeepBothSidesOfShelfFadeUntilSwap() {
        val cache = ShelfCache<Int>(24) { it }
        val row = List(8) { CartEntry("GB", "$it", "Title $it") }
        cache.showing(row, 0)
        for (i in listOf(7, 0, 1)) cache.put("$i", 4)
        cache.selecting(row, 4)
        for (i in 3..5) cache.put("$i", 4)
        cache.put("2", 1)
        cache.put("6", 3)
        cache.trim()
        for (i in listOf(7, 0, 1, 3, 4, 5)) assertEquals(4, cache.get("$i"))
        assertNull(cache.get("2"))
        assertNull(cache.get("6"))
        cache.showing(row, 4)
        cache.trim()
        for (i in listOf(7, 0, 1)) assertNull(cache.get("$i"))
        for (i in 3..5) assertEquals(4, cache.get("$i"))
    }

    @Test fun largeCoverEvictsEnoughColdArtWithoutDiscardingRecentlyViewedCart() {
        val cache = ShelfCache<Int>(8) { it }
        cache.put("recent", 2)
        cache.put("small", 1)
        cache.put("older", 3)
        cache.get("recent")
        cache.put("large", 6)
        assertEquals(2, cache.get("recent"))
        assertEquals(6, cache.get("large"))
        assertNull(cache.get("small"))
        assertNull(cache.get("older"))
    }

    @Test fun wrapAndReverseKeepPositionButNotOldMomentum() {
        val motion = ShelfMotion()
        motion.step(1, 1000)
        assertEquals(1f, motion.value(1000), 0f)
        val quarter = STEP_MS / 4
        assertEquals(.75f, motion.value(1000 + quarter), .00001f)
        motion.step(-1, 1000 + quarter)
        assertEquals(-.25f, motion.value(1000 + quarter), .00001f)
        assertEquals(-.1875f, motion.value(1000 + 2 * quarter), .00001f)
        assertEquals(0f, motion.value(1000 + quarter + STEP_MS), 0f)
    }

    @Test fun missedFramesAndBurstInputsNeverQueueAnotherScroll() {
        val motion = ShelfMotion()
        motion.step(1, 0)
        motion.step(1, STEP_MS / 2)
        motion.step(1, STEP_MS / 2)
        assertEquals(2.5f, motion.value(STEP_MS / 2), 0f)
        assertEquals(1.25f, motion.value(STEP_MS), .00001f)
        assertEquals(0f, motion.value(STEP_MS * 3 / 2), 0f)
        repeat(20) {
            val now = 5000L + it * STEP_MS
            motion.step(-1, now)
            assertEquals(-.25f, motion.value(now + STEP_MS * 3 / 4), .00001f)
        }
        assertEquals(0f, motion.value(10000), 0f)
    }

    @Test fun menuRetargetsFromVisiblePointerAndSnapStopsRemainingTravel() {
        val pointer = ShelfMotion()
        pointer.snap(12f)
        pointer.move(112f, 1000, 80)
        assertEquals(37f, pointer.value(1020), 0f)
        pointer.move(12f, 1020, 80)
        assertEquals(37f, pointer.value(1020), 0f)
        assertEquals(24.5f, pointer.value(1060), 0f)
        pointer.snap(42f)
        assertEquals(42f, pointer.value(1060), 0f)
        assertEquals(42f, pointer.value(2000), 0f)
    }

    @Test fun seatingAndExitAreLinearWithNoPauseBeforeBlack() {
        for (duration in listOf(SLIDE_MS, EXIT_MS)) {
            assertEquals(0f, progress(-1, duration), 0f)
            for (n in 0..4) assertEquals(n / 4f, progress(duration * n / 4, duration), .00001f)
            assertEquals(1f, progress(2500, duration), 0f)
        }
        assertEquals(0f, insertShade(SLIDE_MS - 1), 0f)
        assertEquals(0f, insertShade(SLIDE_MS), 0f)
        assertEquals(.25f, insertShade(SLIDE_MS + REVEAL_MS / 4), .00001f)
        assertEquals(1f, insertShade(SLIDE_MS + REVEAL_MS), 0f)
        assertEquals(1f, insertShade(2500), 0f)
    }

    @Test fun artDetailUsesSpareSpaceOnlyAfterTheIncomingShelfIsVisible() {
        val cache = ShelfCache<Int>(100) { it }
        val first = CartEntry("GB", "a".repeat(64), "First")
        val second = CartEntry("GB", "b".repeat(64), "Second")
        val prev = listOf(first)
        val next = listOf(second)
        cache.showing(prev, 0)
        cache.selecting(prev, 0)
        cache.put(first.digest, 40)
        cache.selecting(next, 0)
        cache.put(second.digest, 40)
        assertFalse(cache.reserveDetail(10))
        assertEquals(40, cache.get(first.digest))
        assertEquals(40, cache.get(second.digest))
        cache.showing(next, 0)
        assertFalse(cache.reserveDetail(61))
        assertTrue(cache.reserveDetail(60))
        assertNull(cache.get(first.digest))
        assertEquals(40, cache.get(second.digest))
        cache.releaseDetail()
        cache.put(first.digest, 40)
        assertEquals(40, cache.get(first.digest))
    }
}
