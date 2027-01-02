package app.annex.core

object Framing {
    const val MAX_RECORD = 16384
    const val HEADER = 7
    fun split(number: Int, bytes: ByteArray, attBytes: Int): List<ByteArray> {
        require(attBytes in 8..512 && bytes.isNotEmpty() && bytes.size <= MAX_RECORD)
        val size = attBytes - HEADER
        val count = (bytes.size + size - 1) / size
        return bytes.asList().chunked(size).mapIndexed { index, part ->
            byteArrayOf(1, number.toByte(), (number shr 8).toByte(), index.toByte(), (index shr 8).toByte(), count.toByte(), (count shr 8).toByte()) + part.toByteArray()
        }
    }
}
class Reassembler {
    private var number = -1; private var count = 0; private var next = 0; private var start = 0L
    private var body = java.io.ByteArrayOutputStream()
    fun reset() { number = -1; count = 0; next = 0; body.reset() }
    fun push(frame: ByteArray, nowMs: Long): Pair<Int, ByteArray>? = try {
        require(frame.size in 8..512 && frame[0] == 1.toByte()) { "invalid_fragment" }
        fun u16(i: Int) = (frame[i].toInt() and 255) or ((frame[i+1].toInt() and 255) shl 8)
        val n = u16(1); val index = u16(3); val total = u16(5)
        require(total in 1..16384 && index < total) { "invalid_count" }
        if (next == 0) { require(index == 0) { "out_of_order" }; number = n; count = total; start = nowMs }
        require(nowMs - start in 0..15000) { "fragment_timeout" }
        require(n == number && total == count && index == next) { "out_of_order" }
        require(body.size() + frame.size - 7 <= 16384) { "record_too_large" }
        body.write(frame, 7, frame.size - 7); next++
        if (next == count) Pair(number, body.toByteArray()).also { reset() } else null
    } catch (e: Exception) { reset(); throw e }
}
