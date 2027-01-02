package app.annex.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** One per session. A resume request is not a receipt for a batch already on the wire. */
class PendingBatch(records: JsonArray) {
    private data class Key(val device: String, val id: String, val revision: Int)
    private val keys = records.map { record ->
        val fields = record.jsonObject
        Key(fields.getValue("sourceDeviceId").jsonPrimitive.content,
            fields.getValue("recordId").jsonPrimitive.content,
            fields.getValue("revision").jsonPrimitive.int)
    }.toSet()

    init { require(keys.isNotEmpty() && keys.size == records.size) }

    fun matches(items: List<AckItem>): Boolean =
        items.size == keys.size &&
        items.all { it.status in setOf("stored", "already_stored", "rejected", "retry_later") } &&
        items.map { Key(it.sourceDeviceId, it.recordId, it.revision) }.toSet() == keys
}
