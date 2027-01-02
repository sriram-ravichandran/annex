package app.annex.wear.health

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.health.services.client.*
import androidx.health.services.client.data.*
import app.annex.core.*
import app.annex.wear.AnnexApplication
import app.annex.wear.BuildConfig
import app.annex.wear.data.CapabilityRow
import kotlinx.coroutines.*
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import app.annex.wear.data.Checkpoint
import kotlinx.serialization.json.*
import java.time.Instant
import java.time.ZoneId

class WatchHealthCollector(private val app: AnnexApplication) : HealthCollector {
    private val client = HealthServices.getClient(app)
    private val passive = client.passiveMonitoringClient
    private var measuring = false
    private var measureJob: Job? = null
    private val ingestion = Mutex()
    val heartPermission get() = if (Build.VERSION.SDK_INT >= 36) "android.permission.health.READ_HEART_RATE" else Manifest.permission.BODY_SENSORS
    fun granted(permission: String) = ContextCompat.checkSelfPermission(app, permission) == PackageManager.PERMISSION_GRANTED
    private val bindings: Map<DataType<*, *>, Pair<String, String>> = mapOf(
        DataType.HEART_RATE_BPM to ("heart_rate" to "bpm"), DataType.STEPS to ("steps" to "count"),
        DataType.STEPS_DAILY to ("steps_daily" to "count"), DataType.DISTANCE to ("distance" to "m"),
        DataType.DISTANCE_DAILY to ("distance_daily" to "m"), DataType.FLOORS to ("floors" to "count"),
        DataType.FLOORS_DAILY to ("floors_daily" to "count"), DataType.CALORIES_DAILY to ("calories_daily_total" to "kcal"),
        DataType.ELEVATION_GAIN to ("elevation_gain" to "m"), DataType.ELEVATION_LOSS to ("elevation_loss" to "m"),
        DataType.SPEED to ("speed" to "m/s"), DataType.PACE to ("pace" to "s/m"),
        DataType.STEPS_PER_MINUTE to ("cadence" to "count/min"), DataType.SWIMMING_STROKES to ("swim_strokes" to "count"),
        DataType.SWIMMING_LAP_COUNT to ("swim_laps" to "count"),
        DataType.REP_COUNT to ("repetitions" to "count"),DataType.VO2_MAX to ("vo2_max" to "mL/kg/min"),DataType.CALORIES to ("calories_workout_total" to "kcal")
    )
    override suspend fun census(): List<FeatureStatus> {
        val p = passive.getCapabilitiesAsync().await().supportedDataTypesPassiveMonitoring
        val m = client.measureClient.getCapabilitiesAsync().await().supportedDataTypesMeasure
        val e = client.exerciseClient.getCapabilitiesAsync().await()
        val results = bindings.map { (type, metric) ->
            val supported = type in p || type == DataType.STEPS && DataType.STEPS_DAILY in p || type in m || e.supportedExerciseTypes.any { type in e.getExerciseTypeCapabilities(it).supportedDataTypes }
            FeatureStatus(metric.first, if (supported) "unverified" else "unavailable_hardware", if (supported) "SDK reports support; real reading not verified" else "Not reported by Health Services on this device", supported, false, Instant.now().toString())
        }
        app.capabilities.record(results)
        return results
    }
    override suspend fun start() {
        val settings = app.getSharedPreferences("annex-settings",0)
        val enabled = settings.getStringSet("enabledMetrics",bindings.values.map { it.first }.toSet()).orEmpty()
        val supported = passive.getCapabilitiesAsync().await().supportedDataTypesPassiveMonitoring
        val types = bindings.keys.filter { bindings[it]?.first in enabled && it in supported && if (it == DataType.HEART_RATE_BPM) {
            granted(heartPermission) && (Build.VERSION.SDK_INT < 33 || granted(if (Build.VERSION.SDK_INT >= 36) "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND" else Manifest.permission.BODY_SENSORS_BACKGROUND))
        } else granted(Manifest.permission.ACTIVITY_RECOGNITION) }.toSet()
        check(types.isNotEmpty()) { "Enable activity permission to collect baseline health" }
        passive.setPassiveListenerServiceAsync(PassiveService::class.java, PassiveListenerConfig.builder().setDataTypes(types).build()).await()
        settings.edit().putBoolean("passiveEnabled",true).putBoolean("nativeStepIntervals",DataType.STEPS in types).putString("counterEpoch",java.util.UUID.randomUUID().toString()).commit()
        if (BuildConfig.BUILD_TYPE == "debug") android.util.Log.d("AnnexBridge","Tracking registered steps=${DataType.STEPS in types || DataType.STEPS_DAILY in types}, heart=${DataType.HEART_RATE_BPM in types}")
        app.notice.value = "Passive capture enabled. Heart rate in background needs separate permission."
    }
    override suspend fun stop() { passive.clearPassiveListenerServiceAsync().await(); stopMeasure(); app.getSharedPreferences("annex-settings",0).edit().putBoolean("passiveEnabled",false).apply() }
    fun stopMeasure() {
        measureJob?.cancel(); measureJob = null
        if (measuring) { client.measureClient.unregisterMeasureCallbackAsync(DataType.HEART_RATE_BPM, measureCallback); measuring = false; app.sensorSessions.release("heart_rate") }
    }
    suspend fun measureHeartRate() {
        app.workouts.requireNoExercise()
        check(granted(heartPermission)) { "Heart rate permission needed" }
        check(DataType.HEART_RATE_BPM in client.measureClient.getCapabilitiesAsync().await().supportedDataTypesMeasure) { "Heart rate not available" }
        app.sensorSessions.acquire("heart_rate"); measuring = true
        client.measureClient.registerMeasureCallback(DataType.HEART_RATE_BPM, measureCallback)
        measureJob = app.scope.launch { delay(30000); stopMeasure() }
        app.notice.value = "Measuring for up to 30 seconds"
    }
    private var measureAvailable = false
    private val measureCallback = object : MeasureCallback {
        override fun onAvailabilityChanged(dataType: DeltaDataType<*, *>, availability: Availability) {
            measureAvailable = availability == DataTypeAvailability.AVAILABLE
            app.notice.value = if (measureAvailable) "Heart rate sensor available" else "Heart rate: $availability"
        }
        override fun onDataReceived(data: DataPointContainer) { if (measureAvailable) ingest(data, "measure") }
    }
    fun ingest(data: DataPointContainer, stream: String, workoutId: String? = null) {
        val boot = Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, 0).toString()
        val observedBoot = Instant.now().minusNanos(SystemClock.elapsedRealtimeNanos())
        app.scope.launch { ingestion.withLock {
            try {
                val checkpoint = app.db.dao().checkpoint("boot-clock:$boot")
                val savedBoot = checkpoint?.value?.let(Instant::parse)
                val drift = savedBoot?.let { kotlin.math.abs(java.time.Duration.between(it,observedBoot).toMillis()) } ?: 0
                val changed = savedBoot != null && drift > 2000
                val bootInstant = if(savedBoot == null || changed) observedBoot else savedBoot
                if(savedBoot == null || changed) app.db.dao().checkpoint(Checkpoint("boot-clock:$boot",bootInstant.toString()))
                if(changed) {
                    val now = Instant.now().toString()
                    app.save(Measurement(sourceDeviceId = app.peers.deviceId,metric = "collection_gap",startUtc = now,endUtc = now,unit = "structured",timezoneId = ZoneId.systemDefault().id,sourceBootId = boot,sourceMonotonicNanos = SystemClock.elapsedRealtimeNanos().toString(),timestampUncertaintyMs = drift.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),details = buildJsonObject { put("reason","wall_clock_adjusted"); put("uncertaintyMs",drift.toString()) }),"clock-gap:$boot:${SystemClock.elapsedRealtimeNanos()}")
                }
                for (point in data.sampleDataPoints) {
                    if (point.dataType == DataType.LOCATION && workoutId != null) {
                        val location = point.value as? LocationData ?: continue
                        if (!location.latitude.isFinite() || !location.longitude.isFinite()) continue
                        val at = bootInstant.plus(point.timeDurationFromBoot).toString()
                        val accuracy = point.accuracy as? LocationAccuracy
                        val route = Measurement(sourceDeviceId = app.peers.deviceId, metric = "route", startUtc = at,endUtc = at,unit = "structured",timezoneId = ZoneId.systemDefault().id, sourceBootId = boot,sourceMonotonicNanos = point.timeDurationFromBoot.toNanos().toString(),workoutId = workoutId,timestampUncertaintyMs = if(changed) drift.coerceIn(1000,Int.MAX_VALUE.toLong()).toInt() else 1000,quality = if(changed) "uncertain" else "valid",details = kotlinx.serialization.json.buildJsonObject {
                            put("points",kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.buildJsonObject {
                                put("atUtc",kotlinx.serialization.json.JsonPrimitive(at)); put("latitude",kotlinx.serialization.json.JsonPrimitive(location.latitude)); put("longitude",kotlinx.serialization.json.JsonPrimitive(location.longitude))
                                accuracy?.horizontalPositionErrorMeters?.takeIf { it.isFinite() && it >= 0 }?.let { put("horizontalAccuracyMeters",JsonPrimitive(it)) }
                                if(location.altitude.isFinite()) {
                                    put("altitudeMeters",JsonPrimitive(location.altitude))
                                    accuracy?.verticalPositionErrorMeters?.takeIf { it.isFinite() && it >= 0 }?.let { put("verticalAccuracyMeters",JsonPrimitive(it)) }
                                }
                            })))
                        })
                        app.save(route,"$boot:route:$workoutId:${point.timeDurationFromBoot.toNanos()}"); continue
                    }
                    val binding = bindings[point.dataType] ?: continue
                    val accuracy = (point.accuracy as? HeartRateAccuracy)?.sensorStatus
                    if(binding.first == "heart_rate" && accuracy in setOf(HeartRateAccuracy.SensorStatus.NO_CONTACT,HeartRateAccuracy.SensorStatus.UNRELIABLE)) {
                        app.notice.value = "Heart sensor: $accuracy. No health value saved."; continue
                    }
                    val value = (point.value as? Number)?.toDouble() ?: continue
                    if (!value.isFinite()) continue
                    val at = bootInstant.plus(point.timeDurationFromBoot)
                    val nanos = point.timeDurationFromBoot.toNanos().toString()
                    var record = record(binding, value, at, at, boot, nanos, workoutId,if(changed) drift.coerceIn(1000,Int.MAX_VALUE.toLong()).toInt() else 1000)
                    if(binding.first == "heart_rate") record = record.copy(quality = if(accuracy in setOf(HeartRateAccuracy.SensorStatus.UNKNOWN,HeartRateAccuracy.SensorStatus.ACCURACY_LOW)) "uncertain" else record.quality,details=buildJsonObject { put("sensorAccuracy",accuracy?.toString() ?: "not_reported") })
                    if(binding.first == "vo2_max") record = record.copy(quality="estimated",details=buildJsonObject { put("method","Health Services fitness estimate; not a clinical laboratory measurement") })
                    app.save(record, "$boot:$stream:${binding.first}:$nanos")
                }
                for (point in data.intervalDataPoints) {
                    val binding = bindings[point.dataType] ?: continue
                    val value = (point.value as? Number)?.toDouble() ?: continue
                    if (!value.isFinite()) continue
                    val start = bootInstant.plus(point.startDurationFromBoot); val end = bootInstant.plus(point.endDurationFromBoot)
                    val nanos = point.endDurationFromBoot.toNanos().toString()
                    val record = record(binding, value, start, end, boot, nanos, workoutId,if(changed) drift.coerceIn(1000,Int.MAX_VALUE.toLong()).toInt() else 1000)
                    app.save(record, "$boot:$stream:${binding.first}:${point.startDurationFromBoot.toNanos()}:$nanos")
                    if(stream == "passive" && binding.first == "steps_daily") dailyStepDelta(record,value,boot,nanos)
                }
            } catch (e: Exception) {
                if (BuildConfig.BUILD_TYPE == "debug") android.util.Log.d("AnnexBridge","Capture failed (${e.javaClass.simpleName})")
                app.notice.value = "Capture paused: ${e.message}" }
        } }
    }
    private suspend fun dailyStepDelta(total: Measurement,value: Double,boot: String,nanos: String) {
        val settings = app.getSharedPreferences("annex-settings",0)
        if(settings.getBoolean("nativeStepIntervals",true) || "steps" !in settings.getStringSet("enabledMetrics",MeasurementValidator.units.keys).orEmpty()) return
        val at = Instant.parse(total.endUtc)
        val day = at.atZone(ZoneId.of(total.timezoneId)).toLocalDate()
        val reset = "$boot:$day:${total.timezoneId}:${settings.getString("counterEpoch","unconfigured")}"
        val key = "daily-step-counter:$reset"
        val previous = app.db.dao().checkpoint(key)?.value?.let { json ->
            val p = WireJson.parseToJsonElement(json).jsonObject
            CounterCheckpoint(p.getValue("value").jsonPrimitive.double,Instant.parse(p.getValue("time").jsonPrimitive.content),reset)
        }
        if(previous != null && at <= previous.time) return // Older SDK replays never roll back a durable checkpoint.
        val current = CounterCheckpoint(value,at,reset)
        val delta = counterDelta(previous,current)
        val point = Checkpoint(key,buildJsonObject { put("value",value); put("time",at.toString()) }.toString())
        val record = delta.value?.let { increment -> total.copy(recordId=java.util.UUID.randomUUID().toString(),sourceProvider="annex_derived",metric="steps",startUtc=delta.start!!.toString(),value=increment,origin="derived",algorithmVersion="daily-counter-delta-v1",details=buildJsonObject {
            put("inputMetric","steps_daily"); put("endCounter",value); put("startCounter",previous!!.value); put("resetId",reset)
        }) } ?: total.copy(recordId=java.util.UUID.randomUUID().toString(),sourceProvider="annex_derived",metric="collection_gap",startUtc=total.endUtc,value=null,unit="structured",origin="derived",algorithmVersion="daily-counter-delta-v1",details=buildJsonObject {
            put("reason",delta.gap ?: "counter_baseline"); put("inputMetric","steps_daily"); put("meaning","Incremental history before this counter observation is unknown")
        })
        app.saveCounter(point,record,"$boot:passive:daily-step-delta:$nanos")
        if(delta.gap != null) app.notice.value = "Steps: counter baseline/reset saved; no cumulative total exported"
    }
    private fun record(binding: Pair<String,String>, value: Double, start: Instant, end: Instant, boot: String, nanos: String, workoutId: String?,uncertaintyMs: Int) = Measurement(
        sourceDeviceId = app.peers.deviceId, metric = binding.first, startUtc = start.toString(), endUtc = end.toString(),
        value = value, unit = binding.second, timezoneId = ZoneId.systemDefault().id, sourceBootId = boot,
        sourceMonotonicNanos = nanos, workoutId = workoutId, timestampUncertaintyMs = uncertaintyMs,quality = if(uncertaintyMs > 1000) "uncertain" else "valid"
    )
}
