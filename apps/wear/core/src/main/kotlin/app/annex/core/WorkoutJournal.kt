package app.annex.core

import kotlinx.serialization.Serializable
import java.time.Instant

/** Persist every checkpoint. Callback times are observations, not exact pause boundaries. */
@Serializable data class WorkoutEvent(val state: String, val observedAtUtc: String)
@Serializable data class WorkoutJournal(
    val lastObservedUtc: String,
    val activeDurationSeconds: Double? = null,
    val events: List<WorkoutEvent> = emptyList(),
    val omittedEvents: Int = 0,
    val totals: Map<String,Double> = emptyMap(),
    val sweatState: String = "disabled",
) {
    fun observe(state: String, at: String, duration: Double?, reportedTotals: Map<String,Double> = emptyMap()): WorkoutJournal {
        require(Instant.parse(at) >= Instant.parse(lastObservedUtc)) { "Out-of-order workout update" }
        require(duration == null || duration.isFinite() && duration >= 0) { "Invalid workout duration" }
        require(reportedTotals.size <= 12 && reportedTotals.values.all { it.isFinite() && it >= 0 })
        val next = if (events.lastOrNull()?.state == state) events else events + WorkoutEvent(state, at)
        return copy(lastObservedUtc = at,
            activeDurationSeconds = duration?.let { maxOf(it, activeDurationSeconds ?: 0.0) } ?: activeDurationSeconds,
            events = next.takeLast(20), omittedEvents = omittedEvents + (next.size - 20).coerceAtLeast(0),totals = totals + reportedTotals)
    }
}
