package app.annex.wear.ble

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.junit.Assert.*
import org.junit.Test

class ServiceRefreshTest {
    @Test fun burstAndInFlightChangesAreCoalescedAndSerialized() = runBlocking {
        val refresh = ServiceRefresh(settleMs = 0)
        val started = Channel<Int>(Channel.UNLIMITED)
        val finish = Channel<Unit>()
        var calls = 0
        repeat(10) { refresh.request() }
        val worker = launch {
            refresh.collect {
                started.send(++calls)
                finish.receive()
            }
        }
        try {
            withTimeout(3000) {
                assertEquals(1, started.receive())
                repeat(10) { refresh.request() }
                yield()
                assertEquals(1, calls)
                finish.send(Unit)
                assertEquals(2, started.receive())
                finish.send(Unit)
                yield()
                assertEquals(2, calls)
            }
        } finally {
            worker.cancelAndJoin()
        }
    }
}
