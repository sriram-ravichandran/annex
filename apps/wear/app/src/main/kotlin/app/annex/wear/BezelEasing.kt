package app.annex.wear

import kotlin.math.abs
import kotlin.math.exp

// Work in dp so screen density doesn't change the perceived turn speed.
internal class BezelEasing {
    private var remaining = 0f
    private var velocity = 0f
    val moving get() = remaining != 0f

    fun turn(deltaDp: Float) {
        if (deltaDp * remaining < 0f) stop()
        // Bound both a single large encoder event and the queue during a fast spin.
        val distance = (deltaDp * 1.344286f).coerceIn(-62.72857f, 62.72857f)
        remaining = (remaining + distance).coerceIn(-143.37143f, 143.37143f)
    }

    fun advance(elapsedMs: Float): Float {
        // Critically damped motion carries velocity across clicks. Never catch up
        // a dropped frame by moving the whole remaining distance in one frame.
        val dt = elapsedMs.coerceIn(0f, 22f) / 1000f
        val rate = 30f
        val decay = exp(-rate * dt)
        val slope = rate * remaining - velocity
        val next = (remaining + slope * dt) * decay
        velocity = ((velocity + rate * slope * dt) * decay).coerceIn(-415.7143f, 415.7143f)
        val limit = 415.7143f * dt
        val step = (remaining - next).coerceIn(-limit, limit)
        if (abs(remaining - step) < 0.1f && abs(remaining) <= limit) {
            val tail = remaining
            stop()
            return tail
        }
        remaining -= step
        return step
    }

    fun stop() {
        remaining = 0f
        velocity = 0f
    }
}
