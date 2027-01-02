package app.annex.wear.data

import app.annex.core.*
import kotlinx.serialization.json.*

class CapabilityRegistry(private val dao: AnnexDao) {
    val snapshots get() = dao.capabilities()
    suspend fun record(features: List<FeatureStatus>) { dao.capabilitySnapshot(features.map { CapabilityRow(it.featureId,WireJson.encodeToString(FeatureStatus.serializer(),it)) }) }
}
class HealthOutbox(private val dao: AnnexDao) {
    val pendingCount get() = dao.pendingCount()
    suspend fun selectBatch(): JsonArray {
        return healthBatch(dao.pending().asSequence().map { it.json })
    }
    suspend fun acknowledge(items: List<AckItem>) = dao.acknowledge(items)
    suspend fun replayRetained() = dao.replayRetained()
}

// Count the UTF-8 envelope once, then only the next element and its separator.
// Reserve the same headroom for framing inside the 8 KiB plaintext limit.
internal fun healthBatch(rows: Sequence<String>): JsonArray {
    val records = mutableListOf<JsonElement>()
    var remaining = 7680 - """{"type":"HEALTH_BATCH","payload":{"records":[]}}""".encodeToByteArray().size
    for (row in rows) {
        val record = WireJson.parseToJsonElement(row)
        val bytes = record.toString().encodeToByteArray().size + if (records.isEmpty()) 0 else 1
        if (bytes > remaining) break
        records += record
        remaining -= bytes
    }
    return JsonArray(records)
}
