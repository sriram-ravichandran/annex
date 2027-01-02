package app.annex.core

data class NotificationEvent(val event: Int, val flags: Int, val category: Int, val count: Int, val uid: Long) {
    val preExisting get() = flags and 4 != 0
    val hasPositive get() = flags and 8 != 0
    val hasNegative get() = flags and 16 != 0
    companion object {
        fun parse(bytes: ByteArray): NotificationEvent {
            require(bytes.size == 8 && bytes[0].toInt() in 0..2) { "invalid_ancs_event" }
            val uid = (4..7).fold(0L) { value, i -> value or ((bytes[i].toLong() and 255) shl ((i - 4) * 8)) }
            return NotificationEvent(bytes[0].toInt(), bytes[1].toInt() and 255, bytes[2].toInt() and 255, bytes[3].toInt() and 255, uid)
        }
    }
}
data class NotificationAttributes(val uid: Long, val attributes: Map<Int, String>)
class AncsAttributeParser(private val uid: Long, private val requested: List<Int>) {
    private val bytes = java.io.ByteArrayOutputStream()
    fun push(fragment: ByteArray): NotificationAttributes? {
        require(bytes.size() + fragment.size <= 8192) { "ancs_response_too_large" }; bytes.write(fragment)
        val b = bytes.toByteArray(); if (b.size < 5) return null
        require(b[0] == 0.toByte()) { "ancs_command_mismatch" }
        val id = (1..4).fold(0L) { value, i -> value or ((b[i].toLong() and 255) shl ((i-1)*8)) }
        require(id == uid) { "ancs_uid_mismatch" }
        var offset = 5; val result = linkedMapOf<Int, String>()
        for (attribute in requested) {
            if (b.size < offset+3) return null
            require((b[offset].toInt() and 255) == attribute) { "ancs_attribute_mismatch" }
            val length = (b[offset+1].toInt() and 255) or ((b[offset+2].toInt() and 255) shl 8)
            require(length <= 4096); offset += 3
            if (b.size < offset + length) return null
            result[attribute] = b.copyOfRange(offset, offset + length).toString(Charsets.UTF_8); offset += length
        }
        require(offset == b.size) { "ancs_trailing_data" }
        return NotificationAttributes(uid, result)
    }
}
fun ancsRequest(event: NotificationEvent): Pair<ByteArray, List<Int>> {
    val attributes = listOf(0, 1, 3) + (if (event.hasPositive) listOf(6) else emptyList()) + (if (event.hasNegative) listOf(7) else emptyList())
    val bytes = java.io.ByteArrayOutputStream(); bytes.write(0)
    repeat(4) { bytes.write((event.uid shr (it*8)).toInt() and 255) }
    for (id in attributes) { bytes.write(id); if (id == 1 || id == 3) { val n = if (id == 1) 256 else 2048; bytes.write(n and 255); bytes.write(n shr 8) } }
    return bytes.toByteArray() to attributes
}
data class MediaUpdate(val entity: Int, val attribute: Int, val truncated: Boolean, val value: String) {
    companion object { fun parse(b: ByteArray): MediaUpdate {
        require(b.size in 3..512) { "invalid_ams_update" }
        return MediaUpdate(b[0].toInt() and 255, b[1].toInt() and 255, b[2].toInt() and 1 != 0, b.copyOfRange(3,b.size).toString(Charsets.UTF_8))
    } }
}
