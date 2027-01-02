package app.annex.wear.ble

import org.junit.Assert.*
import org.junit.Test

class AccessoryStatusTest {
    @Test fun aSubscriptionIsNotEvidenceOfDelivery() {
        assertEquals(ServiceState.Subscribed, ServiceState.Checking.subscribed())
        assertEquals(ServiceState.Received, ServiceState.Received.subscribed())
        val status = AccessoryStatus(ServiceState.Subscribed, ServiceState.Received, false)
        assertEquals("""{"notifications":"subscribed","music":"received","alertsEnabled":false}""", status.asJson().toString())
    }

    @Test fun newSessionsDoNotInheritDeliveryState() {
        val newSession = AccessoryStatus(alertsEnabled = true)
        assertEquals(ServiceState.Checking, newSession.notifications)
        assertEquals(ServiceState.Checking, newSession.music)
        assertEquals(setOf("notifications", "music", "alertsEnabled"), newSession.asJson().keys)
    }
}
