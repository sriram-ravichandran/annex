package app.annex.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.time.Instant
import java.util.UUID

val WireJson = Json { encodeDefaults = true; explicitNulls = true; ignoreUnknownKeys = false; allowSpecialFloatingPointValues = false }

@Serializable
data class Measurement(
    val schemaVersion: Int = 1, val recordId: String = UUID.randomUUID().toString(), val revision: Int = 1,
    val sourceDeviceId: String, val sourceProvider: String = "wear_health_services", val metric: String,
    val startUtc: String, val endUtc: String, val value: Double? = null, val unit: String,
    val quality: String = "valid", val origin: String = "measured", val timezoneId: String,
    val sourceBootId: String, val sourceMonotonicNanos: String?, val workoutId: String? = null,
    val algorithmVersion: String? = null, val timestampUncertaintyMs: Int = 0,
    val deleted: Boolean = false, val details: JsonObject? = null,
) {
    fun encoded() = WireJson.encodeToString(serializer(), this)
    fun validate() { MeasurementValidator.validate(this); if (NativeNoise.available) NativeNoise.validate(encoded().toByteArray(Charsets.UTF_8)) }
}

@Serializable
data class FeatureStatus(val featureId: String, val state: String = "unverified", val reason: String,
    val reportedSupported: Boolean? = null, val verifiedWorking: Boolean = false, val testedAt: String? = null)

enum class ConnectionState { idle, discovering, connecting, authenticating, ready, backoff, needs_user_action, bluetooth_off, unsupported }
@Serializable data class AckItem(val sourceDeviceId: String, val recordId: String, val revision: Int, val status: String, val reason: String? = null)

data class CounterCheckpoint(val value: Double, val time: Instant, val resetId: String)
data class CounterDelta(val value: Double?, val start: Instant?, val gap: String?)
/** A first reading or reset establishes a checkpoint, never exports a cumulative total. */
fun counterDelta(previous: CounterCheckpoint?, current: CounterCheckpoint): CounterDelta {
    if (!current.value.isFinite() || current.value < 0) return CounterDelta(null, null, "invalid_counter")
    if (previous == null || previous.resetId != current.resetId) return CounterDelta(null, null, "counter_baseline")
    if (current.time <= previous.time) return CounterDelta(null, null, "non_monotonic_source")
    if (current.value < previous.value) return CounterDelta(null, null, "counter_reset")
    return CounterDelta(current.value - previous.value, previous.time, null)
}

interface HealthCollector { suspend fun census(): List<FeatureStatus>; suspend fun start(); suspend fun stop() }
interface AndroidHistoryProvider { val status: FeatureStatus; suspend fun records(after: String?): List<Measurement> }
interface AdvancedSensorProvider { suspend fun census(): List<FeatureStatus>; fun profile(profile: BiaProfile) { error("BIA profile unsupported in this build") }; fun workoutSession(): WorkoutSensorSession? = null; suspend fun measure(tracker: String, onRecord: suspend (Measurement) -> Unit); fun stop() }
data class CadenceSample(val value: Float,val epochMillis: Long)
interface WorkoutSensorSession {
    suspend fun prepare(profile: BiaProfile,workoutId: String,startUtc: String)
    fun started()
    fun cadence(points: List<CadenceSample>)
    suspend fun finish(): Measurement?
    fun close()
}
interface NotificationProvider { fun action(uid: Long, positive: Boolean); fun dismiss(uid: Long) }
interface MediaProvider { fun command(command: Int) }

class SensorSessionCoordinator {
    private var owner: String? = null
    @Synchronized fun acquire(name: String) { check(owner == null) { "Another sensor session is active" }; owner = name }
    @Synchronized fun release(name: String) { if (owner == name) owner = null }
}
