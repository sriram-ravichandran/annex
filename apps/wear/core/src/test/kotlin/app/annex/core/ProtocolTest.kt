package app.annex.core

import org.junit.Test
import org.junit.Assert.*
import java.time.Instant
import kotlinx.serialization.json.*

class ProtocolTest {
    @Test fun receiptsOnlyCompleteTheirOwnBatch() {
        val batch = PendingBatch(buildJsonArray {
            for (id in listOf("a", "b")) add(buildJsonObject {
                put("sourceDeviceId","watch"); put("recordId",id); put("revision",2)
            })
        })
        val a = AckItem("watch","a",2,"stored")
        val b = AckItem("watch","b",2,"rejected","invalid_record_or_source")
        assertTrue(batch.matches(listOf(b, a)))
        assertFalse(batch.matches(listOf(a)))
        assertFalse(batch.matches(listOf(a, a)))
        assertFalse(batch.matches(listOf(a, b.copy(revision = 1))))
        assertFalse(batch.matches(listOf(a, b.copy(sourceDeviceId = "old"))))
        assertFalse(batch.matches(listOf(a, b.copy(status = "invalid"))))
    }
    @Test fun minimumAttUtf8Roundtrip() {
        val text = "🙂 café 日本語 ".repeat(400).toByteArray(Charsets.UTF_8)
        val assembler = Reassembler(); var result: Pair<Int,ByteArray>? = null
        for ((i,frame) in Framing.split(65535,text,20).withIndex()) result = assembler.push(frame,i.toLong())
        assertEquals(65535,result!!.first); assertArrayEquals(text,result!!.second)
    }
    @Test fun fragmentGoldenVector() {
        assertArrayEquals(byteArrayOf(1,0x34,0x12,0,0,1,0,0x61,0x62,0x63),Framing.split(0x1234,"abc".toByteArray(),20).single())
    }
    @Test fun duplicatesOutOfOrderAndTimeoutRejected() {
        val frames = Framing.split(1,ByteArray(30),20)
        assertThrows(IllegalArgumentException::class.java) { Reassembler().push(frames[1],0) }
        val a = Reassembler(); a.push(frames[0],0)
        assertThrows(IllegalArgumentException::class.java) { a.push(frames[0],1) }
        val b = Reassembler(); b.push(frames[0],0)
        assertThrows(IllegalArgumentException::class.java) { b.push(frames[1],15001) }
    }
    @Test fun malformedHeadersBounded() {
        for (bytes in listOf(byteArrayOf(),ByteArray(7),byteArrayOf(2,0,0,0,0,1,0,1),byteArrayOf(1,0,0,0,0,0,0,1))) assertThrows(IllegalArgumentException::class.java) { Reassembler().push(bytes,0) }
        assertThrows(IllegalArgumentException::class.java) { Framing.split(1,ByteArray(16385),20) }
        assertThrows(IllegalArgumentException::class.java) { Framing.split(1,byteArrayOf(1),7) }
    }
    @Test fun wrapIsRoutingOnly() {
        val a = Reassembler()
        for (number in listOf(65535,0)) assertEquals(number,a.push(Framing.split(number,byteArrayOf(42),20).single(),0)!!.first)
    }
    @Test fun notificationEventAndFragmentedEmoji() {
        val event = NotificationEvent.parse(byteArrayOf(0,12,1,2,0x78,0x56,0x34,0x12))
        assertEquals(0x12345678L,event.uid); assertTrue(event.preExisting); assertTrue(event.hasPositive)
        val text = "a🙂b".toByteArray(); val bytes = byteArrayOf(0,0x78,0x56,0x34,0x12,1,text.size.toByte(),0)+text
        val p = AncsAttributeParser(event.uid,listOf(1)); var result: NotificationAttributes? = null
        bytes.forEach { result = p.push(byteArrayOf(it)) }
        assertEquals("a🙂b",result!!.attributes[1])
    }
    @Test fun ancsAttributesRequestBounds() {
        val (request,ids) = ancsRequest(NotificationEvent(0,24,1,1,1))
        assertEquals(listOf(0,1,3,6,7),ids); assertEquals(0,request[0].toInt())
        assertThrows(IllegalArgumentException::class.java) { AncsAttributeParser(1,listOf(1)).push(byteArrayOf(0,2,0,0,0)) }
    }
    @Test fun mediaTruncationAndCommands() {
        val u = MediaUpdate.parse(byteArrayOf(2,2,1)+"Track".toByteArray())
        assertTrue(u.truncated); assertEquals("Track",u.value)
        assertThrows(IllegalArgumentException::class.java) { MediaUpdate.parse(byteArrayOf(2,2)) }
    }
    private fun record() = Measurement(sourceDeviceId="test-watch",metric="heart_rate",startUtc="2026-10-14T06:00:00.000Z",endUtc="2026-10-14T06:00:00.000Z",value=72.0,unit="bpm",timezoneId="America/Chicago",sourceBootId="boot",sourceMonotonicNanos="18446744073709551615")
    @Test fun schemaPreservesLargeCountersAndSameTimeSamples() {
        val r = record(); MeasurementValidator.validate(r)
        val decoded = WireJson.decodeFromString<Measurement>(r.encoded())
        assertEquals("18446744073709551615",decoded.sourceMonotonicNanos)
        assertNotEquals(r.recordId,record().recordId)
        MeasurementValidator.validate(r.copy(sourceMonotonicNanos=null))
        assertNull(WireJson.decodeFromString<Measurement>(r.copy(sourceMonotonicNanos=null).encoded()).sourceMonotonicNanos)
    }
    @Test fun invalidContactsUnitsAndOriginsRejected() {
        for(r in listOf(record().copy(unit="%"),record().copy(quality="invalid_contact"),record().copy(value=Double.NaN),record().copy(revision=0),record().copy(sourceMonotonicNanos="-1"),record().copy(sourceProvider="manual"),record().copy(origin="derived"))) assertThrows(IllegalArgumentException::class.java) { MeasurementValidator.validate(r) }
    }
    @Test fun abnormalButFiniteReadingIsPreserved() { MeasurementValidator.validate(record().copy(value=250.0)) }
    @Test fun routeCoordinatesAndTimeAreBounded() {
        fun route(latitude: Double) = record().copy(metric="route",unit="structured",value=null,workoutId="test-workout",details=buildJsonObject { put("points",buildJsonArray { add(buildJsonObject { put("latitude",latitude); put("longitude",-87.0); put("atUtc","2026-10-14T06:00:00.000Z") }) }) })
        MeasurementValidator.validate(route(41.0))
        assertThrows(IllegalArgumentException::class.java) { MeasurementValidator.validate(route(100.0)) }
        assertThrows(IllegalArgumentException::class.java) { MeasurementValidator.validate(route(41.0).copy(workoutId=null)) }
    }
    @Test fun counterMidnightDstRebootAndResetDoNotCreateTotals() {
        val at = Instant.parse("2026-11-01T06:00:00Z")
        val old = CounterCheckpoint(1200.0,at,"boot1/day1/Chicago")
        val current = CounterCheckpoint(1250.0,at.plusSeconds(3600),old.resetId)
        assertEquals(50.0,counterDelta(old,current).value!!,0.0)
        assertNull(counterDelta(null,current).value)
        assertNull(counterDelta(old,current.copy(resetId="boot2/day1/Chicago")).value)
        assertNull(counterDelta(old,current.copy(value=10.0)).value)
        assertNull(counterDelta(old,current.copy(time=at)).value)
    }
    @Test fun sensorArbitrationPreservesExistingSession() {
        val coordinator = SensorSessionCoordinator(); coordinator.acquire("workout")
        assertThrows(IllegalStateException::class.java) { coordinator.acquire("bia") }
        coordinator.release("bia")
        assertThrows(IllegalStateException::class.java) { coordinator.acquire("heart_rate") }
        coordinator.release("workout"); coordinator.acquire("heart_rate")
    }
    @Test fun workoutJournalSurvivesRecoveryWithoutExtendingDuration() {
        val at = "2026-10-14T06:00:00Z"
        val saved = WorkoutJournal(at).observe("ACTIVE","2026-10-14T06:05:00Z",300.0)
            .observe("PAUSED","2026-10-14T06:06:00Z",350.0)
        val recovered = WireJson.decodeFromString(WorkoutJournal.serializer(),WireJson.encodeToString(WorkoutJournal.serializer(),saved))
        assertEquals(350.0,recovered.activeDurationSeconds!!,0.0)
        assertEquals("2026-10-14T06:06:00Z",recovered.lastObservedUtc)
        assertThrows(IllegalArgumentException::class.java) { recovered.observe("ACTIVE",at,400.0) }
        assertThrows(IllegalArgumentException::class.java) { recovered.observe("ACTIVE","2026-10-14T07:00:00Z",Double.NaN) }
        assertEquals(350.0,recovered.observe("ACTIVE","2026-10-14T07:00:00Z",100.0).activeDurationSeconds!!,0.0)
    }
    @Test fun workoutJournalBoundsTransitionsAndReportsOmissions() {
        var journal = WorkoutJournal("2026-10-14T06:00:00Z")
        for (i in 1..80) journal = journal.observe(if(i % 2 == 0) "PAUSED" else "ACTIVE",Instant.parse("2026-10-14T06:00:00Z").plusSeconds(i.toLong()).toString(),i.toDouble())
        assertEquals(20,journal.events.size); assertEquals(60,journal.omittedEvents)
        assertTrue(WireJson.encodeToString(WorkoutJournal.serializer(),journal).toByteArray().size < 3000)
    }
    @Test fun syncControlsRejectUnknownMetricsBoundsAndForeignExportStatus() {
        SettingsPatch("request-1",retentionDays = 30,budgetMiB = 100,enabledMetrics = listOf("steps")).validate()
        assertThrows(IllegalArgumentException::class.java) { SettingsPatch("x",retentionDays = 0).validate() }
        assertThrows(IllegalArgumentException::class.java) { SettingsPatch("x",budgetMiB = 10000).validate() }
        assertThrows(IllegalArgumentException::class.java) { SettingsPatch("x",enabledMetrics = listOf("invented_sensor")).validate() }
        assertThrows(IllegalArgumentException::class.java) { ExportStatusItem("foreign-watch","id",1,"exported").validate("this-watch") }
        assertThrows(IllegalArgumentException::class.java) { ExportStatusItem("this-watch","id",1,"guessed").validate("this-watch") }
    }
    @Test fun biaProfileExpiresAndNeverDefaultsMissingInputs() {
        val now = Instant.parse("2026-10-14T06:00:00Z")
        val profile = BiaProfile(profileId="test",observedAtUtc=now.toString(),heightCm=175.0,weightKg=75.0,age=35,sexCode=1)
        profile.validate(now)
        assertThrows(IllegalArgumentException::class.java) { profile.validate(now.plusSeconds(901)) }
        assertThrows(IllegalArgumentException::class.java) { profile.copy(sexCode=-1).validate(now) }
        assertThrows(IllegalArgumentException::class.java) { profile.copy(weightKg=Double.NaN).validate(now) }
    }
    @Test fun rawChunksAreBoundedHashedAndResumeIndependently() = kotlinx.coroutines.runBlocking {
        val records = mutableListOf<Measurement>()
        val writer = RawChunkWriter("watch","raw_ppg","UTC",{ records += it })
        for(i in 0..199) writer.add("2026-10-14T06:00:00Z",buildJsonObject { put("atUtc","2026-10-14T06:00:00Z"); put("greenAdc",i) })
        writer.finish("duration_limit_30s")
        assertTrue(records.size > 2)
        var offset = 0L
        for(record in records.dropLast(1)) {
            MeasurementValidator.validate(record)
            val chunk = WireJson.decodeFromJsonElement<RawChunk>(record.details!!)
            assertEquals(offset.toString(),chunk.offset); offset += chunk.validate().size
            assertThrows(IllegalArgumentException::class.java) { chunk.copy(sha256="0".repeat(64)).validate() }
        }
        val manifest = records.last(); MeasurementValidator.validate(manifest)
        assertEquals(offset.toString(),manifest.details!!["totalBytes"]!!.jsonPrimitive.content)
        val joined = records.dropLast(1).flatMap { WireJson.decodeFromJsonElement<RawChunk>(it.details!!).validate().toList() }.toByteArray()
        assertEquals(RawChunk.digest(joined),manifest.details!!["sha256"]!!.jsonPrimitive.content)
    }
    @Test fun rawGoldenFixtureMatchesIndependentWireProducer() {
        val chunk = WireJson.decodeFromString<RawChunk>(java.io.File(System.getProperty("annex.fixtures"),"raw-chunk.json").readText())
        assertEquals("{\"atUtc\":\"2026-10-14T06:00:00Z\",\"greenAdc\":42,\"status\":0}\n",chunk.validate().toString(Charsets.UTF_8))
    }
    @Test fun phoneSummaryIsDisplayOnlyBoundedAndExpires() {
        val now = Instant.parse("2026-10-14T06:00:00Z")
        val summary = PhoneHealthSummary(createdAtUtc=now.toString(),values=listOf(PhoneSummaryValue("weight",75.0,"kg",now.minusSeconds(86400).toString(),"Synthetic test source")))
        summary.validate(now)
        assertThrows(IllegalArgumentException::class.java) { summary.validate(now.plusSeconds(1801)) }
        assertThrows(IllegalArgumentException::class.java) { summary.copy(values=summary.values + summary.values).validate(now) }
        assertThrows(IllegalArgumentException::class.java) { summary.copy(values=listOf(summary.values.first().copy(unit="mL"))).validate(now) }
    }
}
