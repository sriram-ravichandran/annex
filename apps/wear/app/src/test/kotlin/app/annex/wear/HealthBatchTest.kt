package app.annex.wear

import app.annex.wear.data.healthBatch
import org.junit.Assert.assertEquals
import org.junit.Test

class HealthBatchTest {
    @Test fun exactUtf8LimitAndSeparator() {
        val empty = """{"type":"HEALTH_BATCH","payload":{"records":[{},{"label":"é"}]}}"""
        val padding = "a".repeat(7680 - empty.encodeToByteArray().size)
        val row = """{"label":"é$padding"}"""
        assertEquals(2, healthBatch(sequenceOf("{}", row, "{}")).size)
        assertEquals(1, healthBatch(sequenceOf("{}", row.replace("é","éa"), "{}")).size)
        assertEquals(0, healthBatch(emptySequence()).size)
    }
}
