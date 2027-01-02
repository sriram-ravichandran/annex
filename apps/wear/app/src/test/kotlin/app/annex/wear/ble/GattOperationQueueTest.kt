package app.annex.wear.ble

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class GattOperationQueueTest {
    @Test fun rejectedStartDoesNotTearDownTheNextSubscription() = runBlocking {
        var failures = 0
        val queue = GattOperationQueue(this) { failures++ }
        try {
            withTimeout(3000) {
                val rejected = runCatching { queue.execute { false } }
                assertTrue(rejected.exceptionOrNull() is IllegalStateException)
                val result = queue.execute {
                    queue.completed(0)
                    true
                }
                assertEquals(0, result.status)
                assertEquals(0, failures)
            }
        } finally {
            queue.close()
        }
    }
}
