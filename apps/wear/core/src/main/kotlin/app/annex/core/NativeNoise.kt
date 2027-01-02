package app.annex.core

/** Both platforms call the same pinned Snow implementation. Never replace with plaintext fallbacks. */
object NativeNoise {
    val available: Boolean = runCatching { System.loadLibrary("annex_core") }.isSuccess
    @JvmStatic external fun create(initiator: Boolean, secret: ByteArray, pairing: String): Long
    @JvmStatic external fun call(handle: Long, operation: Int, input: ByteArray): ByteArray
    @JvmStatic external fun destroy(handle: Long)
    fun validate(json: ByteArray) { check(available) { "Native security core missing; build native libraries" }; call(0, 5, json) }
}
class PeerAuthenticator(initiator: Boolean, secret: ByteArray, pairing: String) : AutoCloseable {
    private var handle: Long
    init { check(NativeNoise.available) { "Native security core unavailable" }; handle = NativeNoise.create(initiator, secret, pairing) }
    fun writeHandshake() = NativeNoise.call(handle, 0, byteArrayOf())
    fun readHandshake(bytes: ByteArray) { NativeNoise.call(handle, 1, bytes) }
    fun seal(json: ByteArray) = NativeNoise.call(handle, 2, json)
    fun open(number: Int, body: ByteArray) = NativeNoise.call(handle, 3, byteArrayOf(number.toByte(), (number shr 8).toByte()) + body)
    override fun close() { if (handle != 0L) { NativeNoise.destroy(handle); handle = 0 } }
}
