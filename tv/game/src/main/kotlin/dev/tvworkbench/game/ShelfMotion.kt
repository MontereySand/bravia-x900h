package dev.tvworkbench.game

internal const val STEP_MS = 100L
internal const val SLIDE_MS = 200L
internal const val REVEAL_MS = 100L
internal const val EXIT_MS = 120L

internal fun progress(elapsed: Long, duration: Long) =
    if (elapsed >= duration) 1f else elapsed.coerceAtLeast(0).toFloat() / duration

// One destination, sampled by uptime. Retargeting never replays missed frames.
internal class ShelfMotion {
    private var start = 0L
    private var duration = 0L
    private var from = 0f
    var target = 0f
        private set

    fun value(now: Long): Float {
        if (duration == 0L || now - start >= duration) return target
        return from + (target - from) * progress(now - start, duration)
    }

    fun snap(to: Float = 0f) {
        target = to
        duration = 0L
    }

    fun move(to: Float, now: Long, ms: Long) {
        from = value(now)
        target = to
        start = now
        duration = ms
    }

    // The carousel's coordinate origin moves with the selected cartridge, including at wrap.
    fun step(direction: Int, now: Long) {
        move(0f, now, STEP_MS)
        from += direction
    }
}

internal fun insertShade(elapsed: Long) = progress(elapsed - SLIDE_MS, REVEAL_MS)
