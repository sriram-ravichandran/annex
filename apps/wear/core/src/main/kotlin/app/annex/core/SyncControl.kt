package app.annex.core

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.Duration

@Serializable data class PhoneSummaryValue(val metric: String,val value: Double,val unit: String,val observedAtUtc: String,val providerLabel: String)
@Serializable data class PhoneHealthSummary(val kind: String = "apple_health_summary",val createdAtUtc: String,val values: List<PhoneSummaryValue>) {
    fun validate(now: Instant = Instant.now()) {
        require(kind == "apple_health_summary" && values.size <= 3)
        require(Duration.between(Instant.parse(createdAtUtc),now).seconds in -60..1800)
        require(values.map { it.metric }.distinct().size == values.size)
        for(value in values) {
            require(value.metric in setOf("weight","height","heart_rate") && MeasurementValidator.units[value.metric] == value.unit && value.value.isFinite())
            require(value.providerLabel.length in 1..128 && value.providerLabel.none(Char::isISOControl))
            require(Instant.parse(value.observedAtUtc) <= now.plusSeconds(60))
        }
    }
}

@Serializable data class BiaProfile(val kind: String = "bia_profile",val profileId: String,val observedAtUtc: String,
    val heightCm: Double,val weightKg: Double,val age: Int,val sexCode: Int) {
    fun validate(now: Instant = Instant.now()) {
        require(kind == "bia_profile" && profileId.length in 1..64)
        require(heightCm.isFinite() && heightCm in 20.0..300.0 && weightKg.isFinite() && weightKg in 2.0..500.0)
        require(age in 0..200 && sexCode in 0..1) { "Samsung profile fields outside SDK bounds" }
        val ageSeconds = Duration.between(Instant.parse(observedAtUtc),now).seconds
        require(ageSeconds in -60..900) { "Profile expired; explicitly resend current inputs from iPhone" }
    }
}

@Serializable data class SettingsPatch(val requestId: String, val retentionDays: Int? = null,
    val budgetMiB: Int? = null, val quietEnabled: Boolean? = null, val enabledMetrics: List<String>? = null) {
    fun validate() {
        require(requestId.length in 1..64 && requestId.all { it.isLetterOrDigit() || it in "-_" }) { "Invalid settings request identity" }
        require(retentionDays == null || retentionDays in 1..365) { "Retention must be 1–365 days" }
        require(budgetMiB == null || budgetMiB in 50..500) { "Storage must be 50–500 MiB" }
        require(enabledMetrics == null || enabledMetrics.size <= 54 && enabledMetrics.distinct().size == enabledMetrics.size && enabledMetrics.all { it in MeasurementValidator.units }) { "Invalid capture metric selection" }
    }
}
@Serializable data class ExportStatusItem(val sourceDeviceId: String,val recordId: String,val revision: Int,val state: String) {
    fun validate(deviceId: String) {
        require(sourceDeviceId == deviceId && recordId.length in 1..128 && revision > 0)
        require(state in setOf("pending","saving","exported","waiting_permission","waiting_unlock","unsupported_mapping","retryable_error","user_suppressed","deleted","waiting_dependency","delete_pending","route_saving","waiting_reconciliation"))
    }
}
