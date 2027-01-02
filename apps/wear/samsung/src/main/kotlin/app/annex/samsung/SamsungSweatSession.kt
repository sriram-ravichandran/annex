package app.annex.samsung

import android.content.Context
import app.annex.core.*
import com.samsung.android.service.health.tracking.*
import com.samsung.android.service.health.tracking.data.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.time.Instant
import java.time.ZoneId

/** An explicitly requested running extension; its lifetime is the foreground workout, not an activity. */
class SamsungSweatSession(private val context: Context,private val deviceId: String) : WorkoutSensorSession {
    private var service: HealthTrackingService? = null
    private var tracker: HealthTracker? = null
    private var started = false
    private var startedEpoch = Long.MAX_VALUE
    private var lastCadenceEpoch = Long.MIN_VALUE
    private var workoutId = ""
    private var startUtc = ""
    private val result = CompletableDeferred<Measurement>()
    override suspend fun prepare(profile: BiaProfile,workoutId: String,startUtc: String) {
        profile.validate(); this.workoutId = workoutId; this.startUtc = startUtc
        val ready = CompletableDeferred<Unit>()
        val connected = HealthTrackingService(object : ConnectionListener {
            override fun onConnectionSuccess() { ready.complete(Unit) }
            override fun onConnectionEnded() { result.completeExceptionally(IllegalStateException("Sweat tracker connection ended")) }
            override fun onConnectionFailed(exception: HealthTrackerException) { ready.completeExceptionally(IllegalStateException("Samsung sweat connection ${exception.errorCode}")) }
        },context)
        service = connected; connected.connectService(); withTimeout(15000) { ready.await() }
        check(HealthTrackerType.SWEAT_LOSS in connected.trackingCapability.supportHealthTrackerTypes) { "Sweat loss not reported by this watch" }
        val user = TrackerUserProfile.Builder().setHeight(profile.heightCm.toFloat()).setWeight(profile.weightKg.toFloat()).setAge(profile.age).setGender(profile.sexCode).build()
        tracker = connected.getHealthTracker(HealthTrackerType.SWEAT_LOSS,user,ExerciseType.RUNNING).also { t ->
            t.setEventListener(object : HealthTracker.TrackerEventListener {
                override fun onDataReceived(points: List<DataPoint>) {
                    val point = points.firstOrNull() ?: return
                    val status = point.getValue(ValueKey.SweatLossSet.STATUS)
                    if(status != 0) { result.completeExceptionally(IllegalStateException("Sweat loss unavailable (SDK status $status); no zero reading saved")); return }
                    val value = point.getValue(ValueKey.SweatLossSet.SWEAT_LOSS)?.toDouble() ?: return
                    if(!value.isFinite() || value < 0) return
                    result.complete(Measurement(recordId="$workoutId:sweat",sourceDeviceId=deviceId,sourceProvider="samsung_sensor",metric="sweat_loss",startUtc=startUtc,endUtc=Instant.ofEpochMilli(point.timestamp).toString(),value=value,unit="mL",quality="estimated",origin="derived",algorithmVersion="SamsungSweatLossSDK-1.4.1",timezoneId=ZoneId.systemDefault().id,sourceBootId=android.provider.Settings.Global.getInt(context.contentResolver,android.provider.Settings.Global.BOOT_COUNT,0).toString(),sourceMonotonicNanos=null,workoutId=workoutId,timestampUncertaintyMs=1000,details=buildJsonObject { put("sdkStatus",0); put("profileId",profile.profileId); put("method","Samsung running sweat-loss estimator"); put("cadenceSource","Health Services") }))
                }
                override fun onFlushCompleted() = Unit
                override fun onError(error: HealthTracker.TrackerError) { result.completeExceptionally(IllegalStateException("Sweat tracker: $error")) }
            })
        }
    }
    override fun started() { startedEpoch = System.currentTimeMillis(); checkNotNull(tracker).setExerciseState(ExerciseState.START); started = true }
    override fun cadence(points: List<CadenceSample>) {
        if(!started || result.isCompleted) return
        val valid = points.filter { it.value.isFinite() && it.value >= 0 && it.epochMillis >= startedEpoch && it.epochMillis > lastCadenceEpoch }.sortedBy { it.epochMillis }.distinctBy { it.epochMillis }
        for(chunk in valid.chunked(200)) {
            tracker?.setExerciseData(DataType.STEP_PER_MINUTE,chunk.map { it.value }.toFloatArray(),chunk.map { it.epochMillis }.toLongArray())
            lastCadenceEpoch = chunk.last().epochMillis
        }
    }
    override suspend fun finish(): Measurement? {
        if(!started) { close(); return null }
        return try { checkNotNull(tracker).setExerciseState(ExerciseState.STOP); withTimeout(15000) { result.await() } }
        finally { close() }
    }
    override fun close() {
        started = false; runCatching { tracker?.unsetEventListener() }; tracker = null
        val old = service; service = null; runCatching { old?.disconnectService() }
    }
}
