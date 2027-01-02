package app.annex.wear.ble

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// Evidence lasts only as long as the authenticated session. Service discovery
// may finish after the first notification or media update has already arrived.
internal enum class ServiceState(val wire: String) {
    Checking("checking"), Subscribed("subscribed"), Received("received"), Unavailable("unavailable"), Interrupted("interrupted");

    fun subscribed() = if (this == Received) this else Subscribed
}

internal data class AccessoryStatus(
    val notifications: ServiceState = ServiceState.Checking,
    val music: ServiceState = ServiceState.Checking,
    val alertsEnabled: Boolean
) {
    fun asJson() = buildJsonObject {
        put("notifications", notifications.wire)
        put("music", music.wire)
        put("alertsEnabled", alertsEnabled)
    }
}
