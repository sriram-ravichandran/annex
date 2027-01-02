package app.annex.core

import java.time.Instant
import kotlinx.serialization.json.*

object MeasurementValidator {
    val units = mapOf("steps" to "count", "steps_daily" to "count", "distance" to "m", "distance_daily" to "m", "heart_rate" to "bpm", "floors" to "count", "floors_daily" to "count", "elevation_gain" to "m", "elevation_loss" to "m", "calories_daily_total" to "kcal", "calories_workout_total" to "kcal", "speed" to "m/s", "pace" to "s/m", "cadence" to "count/min", "swim_laps" to "count", "swim_strokes" to "count", "repetitions" to "count", "oxygen_saturation" to "%", "body_fat_percentage" to "%", "fat_free_mass" to "kg", "body_fat_mass" to "kg", "skeletal_muscle_mass" to "kg", "skeletal_muscle_ratio" to "%", "body_water" to "L", "estimated_bmr" to "kcal/day", "impedance" to "ohm", "impedance_phase" to "degree", "skin_temperature" to "degC", "ambient_temperature" to "degC", "ibi" to "ms", "hrv_sdnn" to "ms", "hrv_rmssd" to "ms", "weight" to "kg", "height" to "m", "bmi" to "kg/m2", "water_intake" to "mL", "sweat_loss" to "mL", "stress_score" to "score", "energy_score" to "score", "resting_heart_rate" to "bpm", "blood_glucose" to "mmol/L", "vo2_max" to "mL/kg/min") + listOf("workout","route","bia","collection_gap","raw_ecg","raw_ppg","raw_accelerometer","sleep","sleep_stages","nutrition","blood_pressure","clinical_result").associateWith { "structured" }
    fun validate(r: Measurement) {
        require(r.schemaVersion == 1 && r.revision > 0) { "invalid_schema_or_revision" }
        listOf(r.sourceDeviceId,r.recordId,r.sourceProvider,r.sourceBootId,r.timezoneId).forEach { require(it.isNotEmpty() && it.toByteArray().size <= 128 && it.none(Char::isISOControl)) { "invalid_identifier" } }
        require(units[r.metric] == r.unit) { "invalid_unit" }
        require(r.sourceProvider in listOf("wear_health_services","samsung_sensor","manual","android_history","annex_derived")) { "unknown_provider" }
        require(r.origin in listOf("measured","entered","derived","imported")) { "invalid_origin" }
        require(r.quality in listOf("valid","uncertain","estimated","invalid_contact","unavailable")) { "invalid_quality" }
        require(r.sourceProvider != "manual" || r.origin == "entered") { "origin_mismatch" }
        require(r.sourceProvider != "android_history" || r.origin == "imported") { "origin_mismatch" }
        require(r.origin != "derived" || !r.algorithmVersion.isNullOrBlank() && r.algorithmVersion.length <= 64) { "missing_algorithm" }
        r.sourceMonotonicNanos?.let { require(it.isNotEmpty() && it.length <= 20 && it.all(Char::isDigit) && it.toULongOrNull() != null) { "invalid_monotonic_time" } }
        require(r.startUtc.endsWith("Z") && r.endUtc.endsWith("Z") && Instant.parse(r.endUtc) >= Instant.parse(r.startUtc)) { "invalid_interval" }
        if (!r.deleted) {
            require(r.quality !in listOf("invalid_contact","unavailable")) { "invalid_sensor_status" }
            if (r.unit == "structured") require(r.value == null && r.details != null) { "invalid_structure" }
            else require(r.value?.isFinite() == true) { "invalid_value" }
        }
        require(r.details?.toString()?.toByteArray()?.size?.let { it <= 4096 } != false) { "details_too_large" }
        require(r.timestampUncertaintyMs >= 0) { "invalid_uncertainty" }
        require(r.workoutId == null || r.workoutId.isNotEmpty() && r.workoutId.toByteArray().size <= 128) { "invalid_workout_id" }
        if(!r.deleted && r.metric.startsWith("raw_")) {
            val details = requireNotNull(r.details)
            when(details["kind"]?.jsonPrimitive?.content) {
                "chunk" -> {
                    val chunk = WireJson.decodeFromJsonElement<RawChunk>(details); chunk.validate(r.startUtc,r.endUtc)
                    require(r.recordId == "${chunk.sessionId}:${chunk.index}") { "Raw record identity mismatch" }
                }
                "manifest" -> {
                    val session = details.getValue("sessionId").jsonPrimitive.content
                    require(java.util.UUID.fromString(session).toString() == session && r.recordId == "$session:manifest")
                    require(details.getValue("chunks").jsonPrimitive.int in 1..2048)
                    require(details.getValue("totalBytes").jsonPrimitive.content.toLong() in 1..1048576)
                    require(details.getValue("sha256").jsonPrimitive.content.matches(Regex("[0-9a-f]{64}")))
                }
                else -> error("Raw record requires chunk or manifest")
            }
        }
        if(!r.deleted && r.metric == "route") {
            require(r.workoutId != null) { "route_requires_workout" }
            val points = r.details?.get("points") as? JsonArray ?: error("invalid_route")
            require(points.size in 1..20) { "invalid_route_size" }
            for(point in points) {
                val p = point as? JsonObject ?: error("invalid_route_point")
                val lat = p["latitude"] as? JsonPrimitive; val lon = p["longitude"] as? JsonPrimitive
                require(lat?.isString == false && lat.doubleOrNull?.let { it.isFinite() && it in -90.0..90.0 } == true) { "invalid_latitude" }
                require(lon?.isString == false && lon.doubleOrNull?.let { it.isFinite() && it in -180.0..180.0 } == true) { "invalid_longitude" }
                val time = (p["atUtc"] as? JsonPrimitive)?.content ?: error("invalid_route_time")
                val at = Instant.parse(time)
                require(time.endsWith("Z") && at >= Instant.parse(r.startUtc) && at <= Instant.parse(r.endUtc)) { "invalid_route_interval" }
            }
        }
    }
}
