package app.annex.wear.ble

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay

/**
 * Service change indications often arrive in a burst during the initial MTU
 * exchange. Keep one GATT client alive and finish each discovery before the
 * next one. Cancelling in-flight requests would misroute their callbacks.
 */
internal class ServiceRefresh(private val settleMs: Long = 750L) {
    private val requests = Channel<Unit>(Channel.CONFLATED)

    fun request() {
        requests.trySend(Unit)
    }

    suspend fun collect(discover: suspend () -> Unit) {
        for (request in requests) {
            delay(settleMs)
            requests.tryReceive() // Merge changes observed before discovery.
            discover()
        }
    }
}
