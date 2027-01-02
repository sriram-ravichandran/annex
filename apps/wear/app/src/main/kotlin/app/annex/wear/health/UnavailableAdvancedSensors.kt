package app.annex.wear.health

import app.annex.core.*

class UnavailableAdvancedSensors : AdvancedSensorProvider {
    override suspend fun census() = listOf("oxygen_saturation","bia","skin_temperature","ibi","raw_ecg","raw_ppg","raw_accelerometer","sweat_loss").map { FeatureStatus(it,"blocked_sdk","Samsung SDK module is absent. Acquire the documented SDK; run capability census on the watch.") }
    override suspend fun measure(tracker: String,onRecord: suspend (Measurement) -> Unit) { error("Samsung SDK access unavailable in this build") }
    override fun stop() = Unit
}
