package app.annex.wear.health

import android.annotation.SuppressLint
import androidx.health.services.client.*
import androidx.health.services.client.data.*
import app.annex.core.*
import app.annex.wear.AnnexApplication
import app.annex.wear.data.WorkoutRow
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

class WorkoutRecorder(private val app: AnnexApplication) {
    private val exercise = HealthServices.getClient(app).exerciseClient
    private val serial = Mutex()
    private data class Update(val workoutId: String?,val value: ExerciseUpdate,val observed: Instant)
    private val updates = Channel<Update>(64)
    val state = MutableStateFlow("No active workout")
    @Volatile private var current: WorkoutRow? = null
    private var requestedEndId: String? = null
    private var sweatSession: WorkoutSensorSession? = null
    init {
        app.scope.launch {
            for ((id,update,observed) in updates) serial.withLock {
                if(id == null || id != current?.id) return@withLock
                try { accept(update,observed) }
                catch (e: Exception) { app.notice.value = "Workout checkpoint failed: ${e.message}. Reopen workout recovery." }
            }
        }
    }
    private fun journal(row: WorkoutRow) = row.journal?.let { WireJson.decodeFromString(WorkoutJournal.serializer(),it) } ?: WorkoutJournal(row.startUtc)
    suspend fun supportedActivities(): List<ExerciseType> = exercise.getCapabilitiesAsync().await().supportedExerciseTypes.sortedBy { it.name }
    suspend fun startById(id: Int,routes: Boolean,sweat: Boolean = false) { start(supportedActivities().firstOrNull { it.id == id } ?: error("Activity no longer reported by this watch"),routes,sweat) }
    private fun activityName(type: ExerciseType): String = when(type) {
        ExerciseType.WALKING -> "walking"; ExerciseType.RUNNING -> "running"; ExerciseType.RUNNING_TREADMILL -> "running_treadmill"
        ExerciseType.BIKING -> "cycling"; ExerciseType.BIKING_STATIONARY -> "cycling_stationary"; ExerciseType.MOUNTAIN_BIKING -> "mountain_biking"
        ExerciseType.SWIMMING_POOL -> "swimming_pool"; ExerciseType.SWIMMING_OPEN_WATER -> "swimming_open_water"
        ExerciseType.HIKING -> "hiking"; ExerciseType.ROWING -> "rowing"; ExerciseType.ROWING_MACHINE -> "rowing_machine"
        ExerciseType.YOGA -> "yoga"; ExerciseType.ELLIPTICAL -> "elliptical"; ExerciseType.STRENGTH_TRAINING -> "strength_training"
        else -> "health_services:${type.name.lowercase()}"
    }
    @SuppressLint("RestrictedApi", "WrongConstant")
    suspend fun requireNoExercise() {
        check(exercise.getCurrentExerciseInfoAsync().await().exerciseTrackedStatus == ExerciseTrackedStatus.NO_EXERCISE_IN_PROGRESS) { "Recover or end the current workout before starting another sensor session" }
    }
    // The public ownership constants have a RestrictTo IntDef container in Health Services 1.1.
    @SuppressLint("RestrictedApi", "WrongConstant")
    suspend fun reconnect() = serial.withLock { recover() }
    @SuppressLint("RestrictedApi", "WrongConstant")
    private suspend fun recover() {
        val info = exercise.getCurrentExerciseInfoAsync().await()
        val saved = app.db.dao().activeWorkout()
        if (info.exerciseTrackedStatus == ExerciseTrackedStatus.OWNED_EXERCISE_IN_PROGRESS) {
            check(saved != null) { "Owned exercise has no Annex journal; no new session started" }
            check(!saved.routeEnabled || app.health.granted(android.Manifest.permission.ACCESS_FINE_LOCATION)) { "Restore location permission before recovering this GPS workout" }
            if (current == null) app.sensorSessions.acquire("workout")
            val recovered = if(journal(saved).sweatState == "active") saved.copy(journal=WireJson.encodeToString(WorkoutJournal.serializer(),journal(saved).copy(sweatState="interrupted_process; SDK estimator cannot be resumed safely"))) else saved
            app.db.dao().workout(recovered); current = recovered; exercise.setUpdateCallback(callback); state.value = "Reconnected to owned workout"
        } else if (saved != null) {
            current = saved
            // Never extend a lost session to the time the owner opens the application again.
            finish("interrupted_process_or_reboot", Instant.parse(journal(saved).lastObservedUtc), partial = true)
        } else state.value = "No active workout"
    }
    @SuppressLint("RestrictedApi", "WrongConstant")
    suspend fun start(type: ExerciseType, routes: Boolean = false,sweat: Boolean = false) = serial.withLock {
        when (exercise.getCurrentExerciseInfoAsync().await().exerciseTrackedStatus) {
            ExerciseTrackedStatus.OTHER_APP_IN_PROGRESS -> error("Another app is recording a workout")
            ExerciseTrackedStatus.OWNED_EXERCISE_IN_PROGRESS -> { recover(); return@withLock }
            ExerciseTrackedStatus.NO_EXERCISE_IN_PROGRESS -> Unit
            else -> error("Exercise ownership unknown; start blocked")
        }
        if (app.db.dao().activeWorkout() != null) recover()
        val capabilities = exercise.getCapabilitiesAsync().await()
        check(type in capabilities.supportedExerciseTypes) { "Workout type unavailable on this watch" }
        val supported = capabilities.getExerciseTypeCapabilities(type).supportedDataTypes
        if(sweat) {
            check(type == ExerciseType.RUNNING && DataType.STEPS_PER_MINUTE in supported) { "Sweat estimate requires a supported outdoor running workout with cadence" }
            checkNotNull(app.biaProfile.value) { "Send current profile inputs from iPhone before enabling sweat estimation" }.validate()
        }
        if (routes) check(DataType.LOCATION in supported) { "This activity does not report GPS routes; disable the route option" }
        if (routes) check(app.health.granted(android.Manifest.permission.ACCESS_FINE_LOCATION)) { "Location permission needed for routes" }
        if (routes) check(app.getSystemService(android.location.LocationManager::class.java).isProviderEnabled(android.location.LocationManager.GPS_PROVIDER)) { "Turn on watch location before recording a GPS route" }
        val desired = setOf(DataType.STEPS,DataType.STEPS_TOTAL,DataType.DISTANCE,DataType.DISTANCE_TOTAL,DataType.SPEED,DataType.PACE,DataType.CALORIES_TOTAL,DataType.ELEVATION_GAIN,DataType.ELEVATION_GAIN_TOTAL,DataType.ELEVATION_LOSS,DataType.ELEVATION_LOSS_TOTAL,DataType.HEART_RATE_BPM,DataType.STEPS_PER_MINUTE,DataType.FLOORS,DataType.FLOORS_TOTAL,DataType.SWIMMING_LAP_COUNT,DataType.SWIMMING_LAP_COUNT_TOTAL,DataType.SWIMMING_STROKES,DataType.SWIMMING_STROKES_TOTAL,DataType.REP_COUNT,DataType.REP_COUNT_TOTAL,DataType.VO2_MAX) + if(routes) setOf(DataType.LOCATION) else emptySet()
        val types = desired.filter { it in supported && (it != DataType.HEART_RATE_BPM || app.health.granted(app.health.heartPermission)) }.toSet()
        check(app.health.granted(android.Manifest.permission.ACTIVITY_RECOGNITION)) { "Activity permission needed" }
        check(types.isNotEmpty()) { "No supported workout metrics" }
        app.budget.ensureCapacity(); app.sensorSessions.acquire("workout")
        val now = Instant.now().toString()
        val row = WorkoutRow(UUID.randomUUID().toString(), activityName(type), now,
            routeEnabled = routes,journal = WireJson.encodeToString(WorkoutJournal.serializer(),WorkoutJournal(now)))
        try {
            app.db.dao().workout(row); current = row; exercise.setUpdateCallback(callback)
            if(sweat) {
                sweatSession = app.advanced.workoutSession() ?: error("Samsung workout sensor module unavailable")
                sweatSession!!.prepare(app.biaProfile.value!!,row.id,row.startUtc)
            }
            exercise.startExerciseAsync(ExerciseConfig(type, types, isAutoPauseAndResumeEnabled = false, isGpsEnabled = routes)).await()
            if(sweat) {
                var status = "active"
                runCatching { sweatSession!!.started() }.onFailure { sweatSession?.close(); sweatSession = null; status = "unavailable_start"; app.notice.value = "Workout started; sweat estimator unavailable: ${it.message}" }
                val updated = row.copy(journal=WireJson.encodeToString(WorkoutJournal.serializer(),journal(row).copy(sweatState=status)))
                app.db.dao().workout(updated); current = updated
            }
        } catch (e: Exception) {
            if (current != null) finish("start_failed",Instant.now(),partial = true) else app.sensorSessions.release("workout")
            throw e
        }
        state.value = "Recording ${row.activity}"
    }
    suspend fun pause() = serial.withLock { check(current != null); exercise.pauseExerciseAsync().await(); Unit }
    suspend fun resume() = serial.withLock { check(current != null); exercise.resumeExerciseAsync().await(); Unit }
    suspend fun end() = serial.withLock {
        val row = checkNotNull(current)
        exercise.endExerciseAsync().await()
        // Only a successful stop for this workout counts as an owner-requested end.
        // The update consumer holds the same mutex, so it observes this before finalizing.
        requestedEndId = row.id
    }
    private val callback = object : ExerciseUpdateCallback {
        override fun onRegistered() = Unit
        override fun onRegistrationFailed(throwable: Throwable) { state.value = "Workout callback unavailable; reopen recovery" }
        override fun onLapSummaryReceived(lapSummary: ExerciseLapSummary) = Unit
        override fun onAvailabilityChanged(dataType: DataType<*, *>, availability: Availability) = Unit
        override fun onExerciseUpdateReceived(update: ExerciseUpdate) {
            if (!updates.trySend(Update(current?.id,update,Instant.now())).isSuccess) {
                app.notice.value = "Workout update queue full; ending owned session to preserve a bounded journal"
                app.scope.launch { serial.withLock {
                    if (current != null) {
                        runCatching { exercise.endExerciseAsync().await() }
                        finish("update_queue_overflow",Instant.parse(journal(current!!).lastObservedUtc),partial = true)
                    }
                } }
            }
        }
    }
    private suspend fun accept(update: ExerciseUpdate, observed: Instant) {
        val row = current ?: return
        val saved = journal(row)
        if (observed < Instant.parse(saved.lastObservedUtc)) return
        val actual = update.exerciseStateInfo
        val totalNames = mapOf(DataType.STEPS_TOTAL to "steps",DataType.DISTANCE_TOTAL to "distanceMeters",DataType.CALORIES_TOTAL to "caloriesTotalKcal",DataType.ELEVATION_GAIN_TOTAL to "elevationGainMeters",DataType.ELEVATION_LOSS_TOTAL to "elevationLossMeters",DataType.FLOORS_TOTAL to "floors",DataType.SWIMMING_LAP_COUNT_TOTAL to "swimLaps",DataType.SWIMMING_STROKES_TOTAL to "swimStrokes",DataType.REP_COUNT_TOTAL to "repetitions")
        val totals = update.latestMetrics.cumulativeDataPoints.mapNotNull { point ->
            val name = totalNames[point.dataType] ?: return@mapNotNull null
            val value = point.total.toDouble(); if(value.isFinite() && value >= 0) name to value else null
        }.toMap()
        val nextJournal = saved.observe(actual.state.toString(),observed.toString(),update.activeDurationCheckpoint?.activeDuration?.toMillis()?.div(1000.0),totals)
        val next = row.copy(startUtc = update.startTime?.toString() ?: row.startUtc,state = if (actual.state.isPaused) "paused" else "active",journal = WireJson.encodeToString(WorkoutJournal.serializer(),nextJournal))
        app.db.dao().workout(next); current = next
        sweatSession?.let { session ->
            val boot = Instant.now().minusNanos(android.os.SystemClock.elapsedRealtimeNanos())
            val cadence = update.latestMetrics.sampleDataPoints.filter { it.dataType == DataType.STEPS_PER_MINUTE }.mapNotNull { point ->
                val value = (point.value as? Number)?.toFloat() ?: return@mapNotNull null
                CadenceSample(value,boot.plus(point.timeDurationFromBoot).toEpochMilli())
            }
            runCatching { session.cadence(cadence) }.onFailure { session.close(); sweatSession = null; app.notice.value = "Sweat cadence feed failed; workout capture continues" }
        }
        app.health.ingest(update.latestMetrics,"exercise",row.id)
        state.value = actual.state.toString()
        if (actual.state.isEnded) finish(actual.endReason.toString(),observed,partial = requestedEndId != row.id)
    }
    private suspend fun finish(reason: String, end: Instant, partial: Boolean) {
        val row = current ?: return
        var saved = journal(row)
        sweatSession?.let { session ->
            sweatSession = null
            try {
                session.finish()?.let { app.save(it,"sweat:${row.id}") }
                saved = saved.copy(sweatState="estimator_finished")
            } catch(e: Exception) { saved = saved.copy(sweatState="unavailable_or_interrupted"); app.notice.value = "Sweat estimate not saved: ${e.message}" }
            finally { session.close() }
        }
        val finish = maxOf(end,Instant.parse(row.startUtc))
        val record = Measurement(recordId = row.id,sourceDeviceId = app.peers.deviceId,metric = "workout",startUtc = row.startUtc,endUtc = finish.toString(),unit = "structured",
            timezoneId = ZoneId.systemDefault().id,sourceBootId = "workout",sourceMonotonicNanos = android.os.SystemClock.elapsedRealtimeNanos().toString(),
            quality = if(partial) "uncertain" else "valid",timestampUncertaintyMs = 1000,details = buildJsonObject {
                put("activity",row.activity); put("endReason",reason); put("partial",partial); put("routeEnabled",row.routeEnabled)
                saved.activeDurationSeconds?.let { put("activeDurationSeconds",it) }
                put("events",WireJson.encodeToJsonElement(saved.events)); put("omittedEvents",saved.omittedEvents)
                put("eventTiming","callback_observed")
                put("reportedTotals",WireJson.encodeToJsonElement(saved.totals)); put("totalsSource","Health Services cumulative workout values; not additive passive samples")
                put("sweatEstimatorState",saved.sweatState)
            })
        // Allow one bounded final record at the collection budget; pending samples stay intact.
        app.db.dao().finishWorkout(row.copy(endUtc = finish.toString(),state = "ended"),record)
        requestedEndId = null
        current = null; app.onOutboxChanged?.invoke(); app.sensorSessions.release("workout")
        state.value = "Ended: $reason"; app.stopService(android.content.Intent(app,WorkoutService::class.java))
    }
}
