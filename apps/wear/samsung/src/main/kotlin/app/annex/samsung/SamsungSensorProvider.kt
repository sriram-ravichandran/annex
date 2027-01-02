package app.annex.samsung

import android.content.Context
import app.annex.core.*
import com.samsung.android.service.health.tracking.*
import com.samsung.android.service.health.tracking.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlinx.serialization.json.*

/** Optional SDK integration. It is not present in baseline and has not been device-validated. */
class SamsungSensorProvider(private val context: Context,private val deviceId: String) : AdvancedSensorProvider {
    private var service: HealthTrackingService? = null
    private var tracker: HealthTracker? = null
    private var failure: Throwable? = null
    private var measurementJob: Job? = null
    private var userProfile: BiaProfile? = null
    override fun profile(profile: BiaProfile) { profile.validate(); userProfile = profile }
    override fun workoutSession(): WorkoutSensorSession = SamsungSweatSession(context,deviceId)
    private suspend fun connected(): HealthTrackingService {
        failure = null
        val ready = CompletableDeferred<Unit>()
        val listener = object : ConnectionListener {
            override fun onConnectionSuccess() { ready.complete(Unit) }
            override fun onConnectionEnded() { failure = IllegalStateException("Samsung service disconnected"); stop() }
            override fun onConnectionFailed(exception: HealthTrackerException) { ready.completeExceptionally(IllegalStateException("Samsung service error ${exception.errorCode}")) }
        }
        val s = HealthTrackingService(listener,context); service = s; s.connectService()
        withTimeout(15000) { ready.await() }; return s
    }
    override suspend fun census(): List<FeatureStatus> {
        try {
            val available = connected().trackingCapability.supportHealthTrackerTypes
            val metrics = mapOf(HealthTrackerType.SPO2_ON_DEMAND to listOf("oxygen_saturation"),HealthTrackerType.SKIN_TEMPERATURE_ON_DEMAND to listOf("skin_temperature","ambient_temperature"),HealthTrackerType.HEART_RATE_CONTINUOUS to listOf("heart_rate","ibi"),HealthTrackerType.BIA_ON_DEMAND to listOf("bia","body_fat_percentage","fat_free_mass","body_fat_mass","skeletal_muscle_mass","skeletal_muscle_ratio","body_water","impedance","impedance_phase"),HealthTrackerType.PPG_CONTINUOUS to listOf("raw_ppg"),HealthTrackerType.ECG_ON_DEMAND to listOf("raw_ecg"),HealthTrackerType.ACCELEROMETER_CONTINUOUS to listOf("raw_accelerometer"),HealthTrackerType.SWEAT_LOSS to listOf("sweat_loss"))
            return metrics.flatMap { (type,ids) -> ids.map { id ->
                FeatureStatus(id,if(type in available) "unverified" else "unavailable_hardware",if(type in available) "Samsung SDK reports $type; real measurement required" else "Samsung SDK does not report $type",type in available,false,Instant.now().toString())
            } } + HealthTrackerType.values().filterNot { it in metrics || it.name in setOf("PPG_GREEN","PPG_IR","PPG_RED","HEART_RATE","SKIN_TEMPERATURE","SPO2","ECG","BIA","ACCELEROMETER") }.map { type ->
                FeatureStatus("tracker_${type.name.lowercase()}",if(type in available) "unverified" else "unavailable_hardware","Additional SDK tracker; requires tracker-specific measurement validation",type in available,false,Instant.now().toString())
            }
        } finally { stop() }
    }
    override suspend fun measure(tracker: String,onRecord: suspend (Measurement) -> Unit) {
        val requested = HealthTrackerType.valueOf(tracker)
        if(requested in setOf(HealthTrackerType.PPG_CONTINUOUS,HealthTrackerType.ACCELEROMETER_CONTINUOUS,HealthTrackerType.ECG_ON_DEMAND)) {
            recordRaw(requested,onRecord); return
        }
        measurementJob = currentCoroutineContext()[Job]
        val type = HealthTrackerType.valueOf(tracker)
        check(type in setOf(HealthTrackerType.SPO2_ON_DEMAND,HealthTrackerType.SKIN_TEMPERATURE_ON_DEMAND,HealthTrackerType.HEART_RATE_CONTINUOUS,HealthTrackerType.BIA_ON_DEMAND)) { "Tracker needs a dedicated recording adapter" }
        val incoming = Channel<List<DataPoint>>(16); val session = UUID.randomUUID().toString()
        val bootId = android.provider.Settings.Global.getInt(context.contentResolver,android.provider.Settings.Global.BOOT_COUNT,0).toString()
        try {
            val s = connected(); check(type in s.trackingCapability.supportHealthTrackerTypes) { "Not supported on this watch" }
            val t = if(type == HealthTrackerType.BIA_ON_DEMAND) {
                val profile = userProfile ?: error("Explicit current profile required"); profile.validate()
                s.getHealthTracker(type,TrackerUserProfile.Builder().setHeight(profile.heightCm.toFloat()).setWeight(profile.weightKg.toFloat()).setAge(profile.age).setGender(profile.sexCode).build())
            } else s.getHealthTracker(type)
            this.tracker = t
            t.setEventListener(object : HealthTracker.TrackerEventListener {
                override fun onDataReceived(points: List<DataPoint>) { if (points.size > 500 || incoming.trySend(points).isFailure) { failure = IllegalStateException("Sensor backpressure exceeded"); incoming.close(failure) } }
                override fun onFlushCompleted() = Unit
                override fun onError(error: HealthTracker.TrackerError) { failure = IllegalStateException("Samsung tracker: $error"); incoming.close(failure) }
            })
            withTimeoutOrNull(30000) {
                for (points in incoming) for (point in points) {
                    failure?.let { throw it }
                    val time = Instant.ofEpochMilli(point.timestamp).toString()
                    suspend fun emit(metric: String,value: Double,unit: String,ordinal: Int = 0) {
                        onRecord(Measurement(recordId="$session:${point.timestamp}:$metric:$ordinal",sourceDeviceId=deviceId,sourceProvider="samsung_sensor",metric=metric,startUtc=time,endUtc=time,value=value,unit=unit,timezoneId=ZoneId.systemDefault().id,sourceBootId=bootId,sourceMonotonicNanos=null,timestampUncertaintyMs=1000,details=buildJsonObject { put("sensorSessionId",session); put("sdkSampleIndex",ordinal); put("timestampMeaning",if(metric == "ibi") "SDK IBI batch epoch timestamp; individual beat timestamps unavailable" else "SDK epoch timestamp; no source monotonic timestamp provided") }))
                    }
                    when(type) {
                        HealthTrackerType.BIA_ON_DEMAND -> {
                            val status = point.getValue(ValueKey.BiaSet.STATUS)
                            check(status == 0) { "BIA did not complete successfully (Samsung status $status). No body composition saved; follow the SDK contact guide and retry." }
                            val fields = listOf(
                                Triple("body_fat_percentage",ValueKey.BiaSet.BODY_FAT_RATIO,"%"),Triple("body_fat_mass",ValueKey.BiaSet.BODY_FAT_MASS,"kg"),
                                Triple("fat_free_mass",ValueKey.BiaSet.FAT_FREE_MASS,"kg"),Triple("skeletal_muscle_mass",ValueKey.BiaSet.SKELETAL_MUSCLE_MASS,"kg"),
                                Triple("skeletal_muscle_ratio",ValueKey.BiaSet.SKELETAL_MUSCLE_RATIO,"%"),Triple("body_water",ValueKey.BiaSet.TOTAL_BODY_WATER,"L"),
                                Triple("impedance",ValueKey.BiaSet.BODY_IMPEDANCE_MAGNITUDE,"ohm"),Triple("impedance_phase",ValueKey.BiaSet.BODY_IMPEDANCE_DEGREE,"degree"))
                            for((metric,key,unit) in fields) { val value = point.getValue(key)?.toDouble() ?: continue; if(value.isFinite()) emit(metric,value,unit) }
                            onRecord(Measurement(recordId="$session:bia",sourceDeviceId=deviceId,sourceProvider="samsung_sensor",metric="bia",startUtc=time,endUtc=time,unit="structured",timezoneId=ZoneId.systemDefault().id,sourceBootId=bootId,sourceMonotonicNanos=null,timestampUncertaintyMs=1000,details=buildJsonObject {
                                put("profileId",userProfile!!.profileId); put("profileOrigin","entered"); put("sdkStatus",status)
                                // SDK reference labels BMR as kcal without an interval. Preserve it; do not invent kcal/day or basal-energy samples.
                                point.getValue(ValueKey.BiaSet.BASAL_METABOLIC_RATE)?.takeIf { it.isFinite() }?.let { put("basalMetabolicRateSdkKcal",it) }
                                point.getValue(ValueKey.BiaSet.FAT_FREE_RATIO)?.takeIf { it.isFinite() }?.let { put("fatFreeRatioPercent",it) }
                            })); return@withTimeoutOrNull
                        }
                        HealthTrackerType.SPO2_ON_DEMAND -> if(point.getValue(ValueKey.SpO2Set.STATUS) == 2) { emit("oxygen_saturation",point.getValue(ValueKey.SpO2Set.SPO2).toDouble(),"%"); return@withTimeoutOrNull }
                        HealthTrackerType.SKIN_TEMPERATURE_ON_DEMAND -> if(point.getValue(ValueKey.SkinTemperatureSet.STATUS) == 0) {
                            emit("skin_temperature",point.getValue(ValueKey.SkinTemperatureSet.OBJECT_TEMPERATURE).toDouble(),"degC")
                            emit("ambient_temperature",point.getValue(ValueKey.SkinTemperatureSet.AMBIENT_TEMPERATURE).toDouble(),"degC"); return@withTimeoutOrNull
                        }
                        HealthTrackerType.HEART_RATE_CONTINUOUS -> {
                            if(point.getValue(ValueKey.HeartRateSet.HEART_RATE_STATUS) == 1) emit("heart_rate",point.getValue(ValueKey.HeartRateSet.HEART_RATE).toDouble(),"bpm")
                            val intervals = point.getValue(ValueKey.HeartRateSet.IBI_LIST) ?: emptyList()
                            val statuses = point.getValue(ValueKey.HeartRateSet.IBI_STATUS_LIST) ?: emptyList()
                            if(intervals.size == statuses.size) for(i in intervals.indices) if(statuses[i] == 0 && intervals[i] > 0) emit("ibi",intervals[i].toDouble(),"ms",i)
                        }
                        else -> Unit
                    }
                }
            }
        } finally { measurementJob = null; incoming.close(); stop() }
    }
    private suspend fun recordRaw(type: HealthTrackerType,onRecord: suspend (Measurement) -> Unit) {
        measurementJob = currentCoroutineContext()[Job]
        val metric = when(type) { HealthTrackerType.PPG_CONTINUOUS -> "raw_ppg"; HealthTrackerType.ECG_ON_DEMAND -> "raw_ecg"; else -> "raw_accelerometer" }
        val writer = RawChunkWriter(deviceId,metric,ZoneId.systemDefault().id,onRecord,bootId=android.provider.Settings.Global.getInt(context.contentResolver,android.provider.Settings.Global.BOOT_COUNT,0).toString())
        val incoming = Channel<List<DataPoint>>(16)
        var reason = "sensor_ended"
        try {
            val s = connected(); check(type in s.trackingCapability.supportHealthTrackerTypes) { "Not supported on this watch" }
            val t = if(type == HealthTrackerType.PPG_CONTINUOUS) s.getHealthTracker(type,setOf(PpgType.GREEN,PpgType.IR,PpgType.RED)) else s.getHealthTracker(type)
            tracker = t
            t.setEventListener(object : HealthTracker.TrackerEventListener {
                override fun onDataReceived(points: List<DataPoint>) {
                    if(points.size > 500 || incoming.trySend(points).isFailure) incoming.close(IllegalStateException("Raw capture backpressure; recording interrupted"))
                }
                override fun onFlushCompleted() = Unit
                override fun onError(error: HealthTracker.TrackerError) { incoming.close(IllegalStateException("Raw tracker error: $error")) }
            })
            var leadOff: Int? = null; var minimum: Float? = null; var maximum: Float? = null
            val ended = withTimeoutOrNull(30000) {
                for(points in incoming) for(point in points) {
                    val at = Instant.ofEpochMilli(point.timestamp).toString()
                    val sample = when(type) {
                        HealthTrackerType.PPG_CONTINUOUS -> {
                            val green = if(point.getValue(ValueKey.PpgSet.GREEN_STATUS) == 0) point.getValue(ValueKey.PpgSet.PPG_GREEN) else null
                            val ir = if(point.getValue(ValueKey.PpgSet.IR_STATUS) == 0) point.getValue(ValueKey.PpgSet.PPG_IR) else null
                            val red = if(point.getValue(ValueKey.PpgSet.RED_STATUS) == 0) point.getValue(ValueKey.PpgSet.PPG_RED) else null
                            if(green == null && ir == null && red == null) continue
                            buildJsonObject {
                                put("atUtc",at); green?.let { put("greenAdc",it) }; ir?.let { put("irRaw",it) }; red?.let { put("redRaw",it) }
                            }
                        }
                        HealthTrackerType.ACCELEROMETER_CONTINUOUS -> {
                            val x = point.getValue(ValueKey.AccelerometerSet.ACCELEROMETER_X) ?: continue
                            val y = point.getValue(ValueKey.AccelerometerSet.ACCELEROMETER_Y) ?: continue
                            val z = point.getValue(ValueKey.AccelerometerSet.ACCELEROMETER_Z) ?: continue
                            buildJsonObject { put("atUtc",at); put("xRaw",x); put("yRaw",y); put("zRaw",z) }
                        }
                        else -> {
                            point.getValue(ValueKey.EcgSet.LEAD_OFF)?.let { leadOff = it }
                            point.getValue(ValueKey.EcgSet.MIN_THRESHOLD_MV)?.let { minimum = it }
                            point.getValue(ValueKey.EcgSet.MAX_THRESHOLD_MV)?.let { maximum = it }
                            val value = point.getValue(ValueKey.EcgSet.ECG_MV) ?: continue
                            if(leadOff != 0 || !value.isFinite() || minimum == null || maximum == null || value < minimum!! || value > maximum!!) continue
                            buildJsonObject { put("atUtc",at); put("ecgMv",value); put("leadOff",0); point.getValue(ValueKey.EcgSet.SEQUENCE)?.let { put("sdkSequence",it) } }
                        }
                    }
                    writer.add(at,sample)
                }
                true
            }
            if(ended == null) reason = "duration_limit_30s"
        } catch(e: CancellationException) { reason = "owner_or_lifecycle_stop"; throw e }
        catch(e: Exception) { reason = "interrupted_sensor_or_storage"; throw e }
        finally {
            tracker?.unsetEventListener(); incoming.close()
            // The bounded tail is written after acquisition stops, including a genuine interrupted-session marker.
            withContext(NonCancellable) { withTimeoutOrNull(5000) { runCatching { writer.finish(reason) } } }
            measurementJob = null; stop()
        }
    }
    override fun stop() { measurementJob?.cancel(); measurementJob = null; userProfile = null; tracker?.unsetEventListener(); tracker = null; val old = service; service = null; old?.disconnectService() }
}
