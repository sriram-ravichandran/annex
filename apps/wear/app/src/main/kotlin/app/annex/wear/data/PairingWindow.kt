package app.annex.wear.data

import java.security.SecureRandom

class PairingMaterial(val id: String, val secret: ByteArray, val requiresConfirmation: Boolean = false)

// PeerStore serializes access to this single outstanding QR. Only a user action
// starts a window. Recomposition, scrolling and transport retries never extend it.
internal class PairingWindow(private val elapsedMs: () -> Long) {
    private var active: PairingMaterial? = null
    private var startedAt = 0L

    fun begin(): PairingMaterial {
        clear()
        val random = SecureRandom()
        val id = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        startedAt = elapsedMs()
        return PairingMaterial(id, ByteArray(32).also(random::nextBytes), true).also { active = it }
    }

    fun remainingMs(id: String): Long {
        if (active?.id != id) return 0
        return (120_000L - (elapsedMs() - startedAt)).coerceAtLeast(0)
    }

    fun current(): PairingMaterial? {
        val pairing = active ?: return null
        if (remainingMs(pairing.id) > 0) return pairing
        clear()
        return null
    }

    fun candidate(): PairingMaterial? = current()?.let { PairingMaterial(it.id, it.secret.copyOf(), true) }

    fun clear(expectedId: String? = null) {
        val pairing = active ?: return
        if (expectedId != null && pairing.id != expectedId) return
        pairing.secret.fill(0)
        active = null
    }
}
