package app.annex.wear.data

import org.junit.Assert.*
import org.junit.Test

class PairingWindowTest {
    private var elapsed = 100L
    private val window = PairingWindow { elapsed }

    @Test fun transportRetriesKeepTheScannedQrUntilConfirmation() {
        val displayed = window.begin()
        val first = checkNotNull(window.candidate())
        assertTrue(first.requiresConfirmation)
        assertNotSame(displayed.secret, first.secret)
        assertArrayEquals(displayed.secret, first.secret)
        first.secret.fill(0) // BridgeService retires its copy immediately.
        elapsed += 45_000
        val retry = checkNotNull(window.candidate())
        assertEquals(displayed.id, retry.id)
        assertArrayEquals(displayed.secret, retry.secret)
        assertSame(displayed, window.current())
        assertEquals(75_000L, window.remainingMs(displayed.id))
    }

    @Test fun disposingAnOlderScreenCannotCancelANewerQr() {
        val old = window.begin()
        val fresh = window.begin()
        assertNotEquals(old.id, fresh.id)
        assertTrue(old.secret.all { it == 0.toByte() })
        window.clear(old.id)
        assertEquals(0L, window.remainingMs(old.id))
        assertSame(fresh, window.current())
    }

    @Test fun expirationIncludesTimeSpentWaitingForConfirmation() {
        val qr = window.begin()
        elapsed += 119_999
        assertEquals(1L, window.remainingMs(qr.id))
        assertNotNull(window.candidate())
        elapsed++
        assertNull(window.current())
        assertNull(window.candidate())
        assertTrue(qr.secret.all { it == 0.toByte() })
    }

    @Test fun leavingTheScreenRetiresOnlyThatAttempt() {
        val qr = window.begin()
        window.clear(qr.id)
        assertNull(window.candidate())
        assertTrue(qr.secret.all { it == 0.toByte() })
    }
}
