package app.annex.wear

import android.app.Application
import app.annex.core.*
import app.annex.wear.data.*
import app.annex.wear.health.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class AnnexApplication : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val phoneModel = MutableStateFlow("iPhone")
    val connection = MutableStateFlow(ConnectionState.idle)
    val notice = MutableStateFlow("Start the bridge to run device checks")
    val ancsStatus = MutableStateFlow("Unverified — requires iPhone service discovery")
    val amsStatus = MutableStateFlow("Unverified — requires iPhone service discovery")
    val inbox = MutableStateFlow<List<WatchNotification>>(emptyList())
    val media = MutableStateFlow(MediaState())
    val confirmationRequested = MutableStateFlow<String?>(null)
    val biaProfile = MutableStateFlow<BiaProfile?>(null)
    val phoneSummary = MutableStateFlow<PhoneHealthSummary?>(null)
    // The home screen doesn't need Room, Health Services or the workout SDK.
    // Each lazy value is shared by the UI and background services.
    val db by lazy { AnnexDatabase.open(this) }
    val peers by lazy { PeerStore(this) }
    private val collector = lazy { WatchHealthCollector(this) }
    val health by collector
    val workouts by lazy { WorkoutRecorder(this) }
    val budget by lazy { StorageBudget(this, db) }
    val capabilities by lazy { CapabilityRegistry(db.dao()) }
    val outbox by lazy { HealthOutbox(db.dao()) }
    private val sensors = lazy {
        if (BuildConfig.FLAVOR == "samsung") runCatching {
            Class.forName("app.annex.samsung.SamsungSensorProvider").getConstructor(android.content.Context::class.java,String::class.java).newInstance(this,peers.deviceId) as AdvancedSensorProvider
        }.getOrElse { UnavailableAdvancedSensors() } else UnavailableAdvancedSensors()
    }
    val advanced by sensors
    fun stopMeasurements() {
        if (collector.isInitialized()) health.stopMeasure()
        if (sensors.isInitialized()) advanced.stop()
    }
    val sensorSessions = SensorSessionCoordinator()
    var onOutboxChanged: (() -> Unit)? = null
    @Volatile var notificationProvider: NotificationProvider? = null
    @Volatile var mediaProvider: MediaProvider? = null
    private val writes = Mutex()
    suspend fun save(record: Measurement, dedupKey: String) = writes.withLock {
        val settings = getSharedPreferences("annex-settings",0)
        try { budget.ensureCapacity(); if(record.metric.startsWith("raw_")) budget.ensureRawCapacity(record.encoded().toByteArray().size) } catch(e: Exception) {
            if (!settings.contains("captureGapStart")) settings.edit().putString("captureGapStart",java.time.Instant.now().toString()).commit()
            throw e
        }
        record.validate()
        if(budget.bytes() >= budget.limit * 80 / 100) notice.value = "Watch storage above 80%. Sync pending data or adjust retention."
        settings.getString("captureGapStart",null)?.let { start ->
            val gap = Measurement(sourceDeviceId = peers.deviceId, metric = "collection_gap",startUtc = start,endUtc = java.time.Instant.now().toString(),unit = "structured",timezoneId = java.time.ZoneId.systemDefault().id,sourceBootId = record.sourceBootId,sourceMonotonicNanos = android.os.SystemClock.elapsedRealtimeNanos().toString(),details = kotlinx.serialization.json.buildJsonObject { put("reason",kotlinx.serialization.json.JsonPrimitive("storage_exhaustion")) })
            db.dao().commit(gap,"gap:$start"); settings.edit().remove("captureGapStart").commit()
        }
        if (db.dao().commit(record, dedupKey)) {
            if(record.metric.startsWith("raw_")) budget.rawCommitted(record.encoded().toByteArray().size)
            onOutboxChanged?.invoke()
        }
    }
    suspend fun saveCounter(point: Checkpoint,record: Measurement?,dedup: String) = writes.withLock {
        budget.ensureCapacity()
        record?.validate()
        if(db.dao().commitCounter(record,dedup,point)) onOutboxChanged?.invoke()
    }
}
data class WatchNotification(val uid: Long, val app: String, val title: String, val message: String, val positive: String? = null, val negative: String? = null, val appId: String = "")
data class MediaState(val player: String = "No player", val title: String = "No active track", val artist: String = "", val playback: String = "", val commands: Set<Int> = emptySet(), val stale: Boolean = true)
