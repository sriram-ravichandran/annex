package app.annex.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID

@Serializable data class RawChunk(val kind: String = "chunk",val sessionId: String,val index: Int,val offset: String,
    val byteCount: Int,val sha256: String,val base64: String,val encoding: String = "jsonl-v1") {
    fun validate(startUtc: String? = null,endUtc: String? = null): ByteArray {
        require(kind == "chunk" && encoding == "jsonl-v1" && UUID.fromString(sessionId).toString() == sessionId)
        require(index in 0..2047 && offset.toLongOrNull()?.let { it in 0..1048576 } == true && byteCount in 1..2048)
        require(sha256.matches(Regex("[0-9a-f]{64}")) && base64.length <= 2732)
        val bytes = Base64.getDecoder().decode(base64)
        require(offset.toLong() + byteCount <= 1048576)
        require(bytes.size == byteCount && digest(bytes) == sha256) { "Raw chunk hash mismatch" }
        require(bytes.last() == 10.toByte()) { "Incomplete JSONL sample" }
        val text = Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        for(line in text.removeSuffix("\n").split('\n')) {
            val point = WireJson.parseToJsonElement(line) as? JsonObject ?: error("Invalid raw JSONL point")
            require(point.size in 2..16 && point.keys.all { it.length in 1..64 })
            val atText = point.getValue("atUtc").jsonPrimitive.content
            val at = java.time.Instant.parse(atText); require(atText.endsWith("Z"))
            require(startUtc == null || at >= java.time.Instant.parse(startUtc))
            require(endUtc == null || at <= java.time.Instant.parse(endUtc))
            for((key,value) in point) if(key != "atUtc") require(value is JsonPrimitive && !value.isString && value.doubleOrNull?.isFinite() == true) { "Raw point requires finite numeric channels" }
        }
        return bytes
    }
    companion object {
        fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}

/** Independently acknowledged records resume by session/index/byte offset. No unlimited sample arrays. */
class RawChunkWriter(private val device: String,private val metric: String,private val timezone: String,
    private val emit: suspend (Measurement) -> Unit,val sessionId: String = UUID.randomUUID().toString(),private val bootId: String = "not_provided") {
    private val buffer = ByteArrayOutputStream(2048)
    private val totalHash = MessageDigest.getInstance("SHA-256")
    private var offset = 0L; private var index = 0; private var first: String? = null; private var last: String? = null
    private var sessionStart: String? = null; private var closed = false
    init { require(metric in setOf("raw_ecg","raw_ppg","raw_accelerometer")) }
    suspend fun add(atUtc: String, sample: JsonObject) {
        check(!closed)
        require(last == null || java.time.Instant.parse(atUtc) >= java.time.Instant.parse(last)) { "Raw timestamps out of order" }
        val bytes = (sample.toString() + "\n").toByteArray(Charsets.UTF_8)
        require(bytes.size <= 2048) { "Raw sample too large" }
        if(buffer.size() + bytes.size > 2048) flush()
        check(offset + buffer.size() + bytes.size <= 1048576 && index < 2048) { "Raw session quota reached" }
        if(first == null) first = atUtc
        if(sessionStart == null) sessionStart = atUtc
        last = atUtc; buffer.write(bytes)
    }
    private suspend fun flush() {
        if(buffer.size() == 0) return
        val bytes = buffer.toByteArray()
        val chunk = RawChunk(sessionId=sessionId,index=index,offset=offset.toString(),byteCount=bytes.size,sha256=RawChunk.digest(bytes),base64=Base64.getEncoder().encodeToString(bytes))
        emit(record("$sessionId:$index",first!!,last!!,WireJson.encodeToJsonElement(RawChunk.serializer(),chunk).jsonObject))
        totalHash.update(bytes); offset += bytes.size; index++; buffer.reset(); first = null
    }
    suspend fun finish(reason: String) {
        if(closed) return
        flush(); closed = true
        if(index == 0) return
        emit(record("$sessionId:manifest",sessionStart!!,last!!,buildJsonObject {
            put("kind","manifest"); put("sessionId",sessionId); put("chunks",index); put("totalBytes",offset.toString())
            put("sha256",totalHash.digest().joinToString("") { "%02x".format(it.toInt() and 255) }); put("endReason",reason)
        }))
    }
    private fun record(id: String,start: String,end: String,details: JsonObject) = Measurement(recordId=id,sourceDeviceId=device,sourceProvider="samsung_sensor",metric=metric,startUtc=start,endUtc=end,unit="structured",timezoneId=timezone,sourceBootId=bootId,sourceMonotonicNanos=null,timestampUncertaintyMs=1000,details=details)
}
