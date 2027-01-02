import XCTest
@testable import Annex

final class AnnexTests: XCTestCase {
    func testDeviceLabels() {
        XCTAssertEqual(DeviceLabels.phone("iPhone15,4"), "iPhone 15")
        XCTAssertEqual(DeviceLabels.phone("unknown"), "iPhone")
        XCTAssertEqual(DeviceLabels.watch("Annex watch"), "Wear OS watch")
        XCTAssertEqual(DeviceLabels.watch("Pixel Watch"), "Pixel Watch")
        XCTAssertEqual(DeviceLabels.watch("invalid\nlabel"), "Wear OS watch")
    }

    func testAccessorySubscriptionIsSeparateFromReceiptAndPermission() throws {
        let report = try JSONDecoder().decode(WatchAccessoryStatus.self, from: Data(
            #"{"notifications":"subscribed","music":"received","alertsEnabled":true}"#.utf8))
        XCTAssertEqual(report.notificationLabel, "Subscribed")
        XCTAssertEqual(report.musicLabel, "Player state received")
        let quiet = WatchAccessoryStatus(notifications: .received, music: .checking, alertsEnabled: false)
        XCTAssertEqual(quiet.notificationLabel, "Received · alerts off")
        XCTAssertEqual(quiet.musicLabel, "Checking watch")
        let live = WatchAccessoryStatus(notifications: .received, music: .subscribed, alertsEnabled: true)
        XCTAssertEqual(live.notificationLabel, "Received on watch")
        XCTAssertEqual(live.musicLabel, "Subscribed")
    }

    func testUnexpectedAccessoryStateCannotClaimDelivery() {
        XCTAssertThrowsError(try JSONDecoder().decode(WatchAccessoryStatus.self, from: Data(
            #"{"notifications":"success","music":"received","alertsEnabled":true}"#.utf8)))
    }

    func testRestoredSubscriptionIsRefreshedBeforeOneHandshake() {
        var setup = LinkSetup.info
        XCTAssertEqual(setup.notificationChanged(enabled: true), .ignore)
        XCTAssertFalse(setup.afterInfo(alreadySubscribed: true))
        XCTAssertEqual(setup.notificationChanged(enabled: false), .enable)
        XCTAssertEqual(setup.notificationChanged(enabled: true), .handshake)
        XCTAssertEqual(setup.notificationChanged(enabled: true), .ignore)
        XCTAssertEqual(setup.notificationChanged(enabled: false), .failed)
    }

    func testFreshSubscriptionRequiresSuccessfulEnable() {
        var setup = LinkSetup.info
        XCTAssertTrue(setup.afterInfo(alreadySubscribed: false))
        XCTAssertEqual(setup.notificationChanged(enabled: false), .failed)
        setup = .info
        XCTAssertTrue(setup.afterInfo(alreadySubscribed: false))
        XCTAssertEqual(setup.notificationChanged(enabled: true), .handshake)
    }

    func testRapidAuthenticatedDropsStopAfterFourRetries() {
        var policy = ReconnectPolicy()
        var time = 0.0
        for delay in [2.0, 4.0, 8.0, 16.0] {
            policy.authenticated(at: time)
            XCTAssertEqual(policy.nextDelay(at: time + 3), delay)
            time += 3 + delay
        }
        policy.authenticated(at: time)
        XCTAssertNil(policy.nextDelay(at: time + 3))
        XCTAssertNil(policy.nextDelay(at: time + 3600))
    }

    func testOnlyContinuousReadyTimeResetsBackoff() {
        var policy = ReconnectPolicy()
        XCTAssertEqual(policy.nextDelay(at: 0), 2)
        XCTAssertEqual(policy.nextDelay(at: 100), 4)
        policy.authenticated(at: 110)
        XCTAssertEqual(policy.nextDelay(at: 169), 8)
        policy.authenticated(at: 200)
        XCTAssertEqual(policy.nextDelay(at: 260), 2)
    }

    func testAccessoryFallbackOnlyAfterTwoShortAuthenticatedSessions() {
        var policy = ReconnectPolicy()
        _ = policy.nextDelay(at: 0)
        _ = policy.nextDelay(at: 5)
        XCTAssertFalse(policy.shouldPauseAccessories)
        policy.authenticated(at: 10)
        _ = policy.nextDelay(at: 20)
        XCTAssertFalse(policy.shouldPauseAccessories)
        policy.authenticated(at: 30)
        _ = policy.nextDelay(at: 34)
        XCTAssertTrue(policy.shouldPauseAccessories)
        policy.authenticated(at: 50)
        _ = policy.nextDelay(at: 120)
        XCTAssertFalse(policy.shouldPauseAccessories)
    }

    func testMinimumATTAndUnicode() throws {
        let data = Data(String(repeating:"🙂 café 日本語 ",count:400).utf8)
        var assembler = Reassembler(); var result: (UInt16,Data)?
        for (i,f) in try Framing.split(number:65535,body:data,attBytes:20).enumerated() { result = try assembler.push(f,now:Double(i)/1000) }
        XCTAssertEqual(result?.0,65535); XCTAssertEqual(result?.1,data)
    }
    func testGoldenFragment() throws { XCTAssertEqual(try Framing.split(number:4660,body:Data("abc".utf8),attBytes:20).first,Data([1,0x34,0x12,0,0,1,0,0x61,0x62,0x63])) }
    func testDuplicateAndTimeout() throws {
        let frames = try Framing.split(number:1,body:Data(repeating:42,count:30),attBytes:20)
        var assembler = Reassembler(); _ = try assembler.push(frames[0],now:0)
        XCTAssertThrowsError(try assembler.push(frames[0],now:1))
        _ = try assembler.push(frames[0],now:0); XCTAssertThrowsError(try assembler.push(frames[1],now:15.01))
    }
    func testNativeInteropAndReplay() throws {
        let material = PairingMaterial(id:"0123456789abcdef0123456789abcdef",secret:Data(repeating:7,count:32))
        let phone = try PeerAuthenticator(initiator:true,material:material), watch = try PeerAuthenticator(initiator:false,material:material)
        _ = try watch.call(1,input:phone.call(0)); _ = try phone.call(1,input:watch.call(0))
        let ready = Data("{\"type\":\"SESSION_READY\",\"payload\":{\"deviceId\":\"test\"}}".utf8)
        _ = try watch.call(3,input:Data([0,0])+phone.call(2,input:ready)); _ = try phone.call(3,input:Data([0,0])+watch.call(2,input:ready))
        let message = try phone.call(2,input:Data("{\"type\":\"RESUME_QUERY\",\"payload\":{}}".utf8))
        _ = try watch.call(3,input:Data([1,0])+message)
        XCTAssertThrowsError(try watch.call(3,input:Data([1,0])+message))
    }
    func testQRRejectsShortSecretAndUnknownVersion() {
        XCTAssertThrowsError(try PairingMaterial.parse("annex://pair?v=2&id=0123456789abcdef0123456789abcdef&secret=short"))
    }
    func testDatabaseACKLossAndDeletion() async throws {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let repo = try MeasurementRepository(directory:folder)
        let r = synthetic()
        let first = try await repo.ingest([r]), repeatAck = try await repo.ingest([r])
        XCTAssertEqual(first.first?.status,"stored"); XCTAssertEqual(repeatAck.first?.status,"already_stored")
        let history = try await repo.history(); XCTAssertEqual(history.count,1)
        try await repo.deleteLocalHistory()
        let repeated = try await repo.ingest([r]); XCTAssertEqual(repeated.first?.status,"already_stored")
        let after = try await repo.history(); XCTAssertTrue(after.isEmpty)
    }
    func testWatchBatchSurvivesReconnectionAndRejectsOtherSources() async throws {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let repo = try MeasurementRepository(directory: folder)
        let ingestor = HealthIngestor(repository: repo)
        let record = synthetic()
        var other = record
        other.sourceDeviceId = "different-watch"
        let payload = try JSONEncoder().encode(["records": [record, other]])
        let first = try await ingestor.ingest(payload, expectedDevice: record.sourceDeviceId)
        XCTAssertEqual(first.map(\.status), ["stored", "rejected"])
        let reconnected = HealthIngestor(repository: repo)
        let next = try await reconnected.ingest(payload, expectedDevice: record.sourceDeviceId)
        XCTAssertEqual(next.map(\.status), ["already_stored", "rejected"])
        let history = try await repo.history()
        XCTAssertEqual(history, [record])
    }
    func testManualMeasurementsHaveNoWatchDevice() {
        var record = synthetic()
        XCTAssertTrue(HealthMapping.measuredOnWatch(record))
        record.origin = "entered"
        record.sourceProvider = "manual"
        for (metric,unit) in [("height","m"), ("weight","kg"), ("water_intake","mL")] {
            record.metric = metric
            record.unit = unit
            XCTAssertNotNil(HealthMapping.quantity(record))
            XCTAssertFalse(HealthMapping.measuredOnWatch(record))
        }
    }
    func testExactMappingsAndLocalOnlySemantics() {
        var r = synthetic(); r.metric = "oxygen_saturation"; r.unit = "%"; r.value = 98
        XCTAssertEqual(HealthMapping.quantity(r)?.value,0.98)
        for (metric,unit) in [("body_water","L"),("skin_temperature","degC"),("calories_daily_total","kcal"),("hrv_rmssd","ms")] { r.metric = metric; r.unit = unit; XCTAssertNil(HealthMapping.quantity(r)) }
    }
    func testDeletionIntentSurvivesLocalDeletionAndBlocksExport() async throws {
        let repo = try MeasurementRepository(directory:FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString))
        let r = synthetic(); _ = try await repo.ingest([r])
        try await repo.requestHealthDeletion(r,type:"HKQuantityTypeIdentifierHeartRate")
        let allowed = try await repo.mayExport(r); XCTAssertFalse(allowed)
        try await repo.deleteLocalHistory()
        let intents = try await repo.pendingHealthDeletions(); XCTAssertEqual(intents.count,1)
        do { try await repo.reExport(r); XCTFail("Pending deletion cannot be silently overridden") } catch {}
    }
    func testDeletionObservationBeforeRouteReceiptStillSuppressesExport() async throws {
        let repo = try MeasurementRepository(directory:FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString))
        let r = synthetic(); _ = try await repo.ingest([r]); let uuid = UUID().uuidString
        try await repo.suppressDeletedSample(uuid:uuid)
        try await repo.exportReceipt(r,uuid:uuid)
        let jobs = try await repo.jobs(); XCTAssertEqual(jobs.first?.state,"user_suppressed")
    }
    func testRawExportRequiresEveryChunkAndWholeRecordingHash() async throws {
        let repo = try MeasurementRepository(directory:FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString))
        let session = UUID().uuidString.lowercased(), bytes = Data("{\"atUtc\":\"2026-10-14T06:00:00Z\",\"greenAdc\":42}\n".utf8)
        var chunk = synthetic(); chunk.recordId = session + ":0"; chunk.metric = "raw_ppg"; chunk.unit = "structured"; chunk.value = nil
        chunk.details = ["kind":.string("chunk"),"sessionId":.string(session),"index":.number(0),"offset":.string("0"),"byteCount":.number(Double(bytes.count)),"sha256":.string(RawRecord.hash(bytes)),"base64":.string(bytes.base64EncodedString()),"encoding":.string("jsonl-v1")]
        var manifest = chunk; manifest.recordId = session + ":manifest"
        manifest.details = ["kind":.string("manifest"),"sessionId":.string(session),"chunks":.number(1),"totalBytes":.string(String(bytes.count)),"sha256":.string(RawRecord.hash(bytes)),"endReason":.string("duration_limit_30s")]
        _ = try await repo.ingest([manifest])
        do { _ = try await repo.exportRaw(manifest); XCTFail("Missing chunk must prevent sharing") } catch {}
        _ = try await repo.ingest([chunk]); let file = try await repo.exportRaw(manifest)
        XCTAssertEqual(try Data(contentsOf:file),bytes)
        try await repo.deleteLocalHistory(); XCTAssertFalse(FileManager.default.fileExists(atPath:file.path))
    }
    func testDailyTotalsReplaceIntervalsWithoutDeletingRecords() async throws {
        let repo = try MeasurementRepository(directory: FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString))
        var interval = synthetic()
        interval.metric = "steps"; interval.unit = "count"; interval.value = 9; interval.recordId = "interval"
        var total = interval
        total.recordId = "daily"; total.metric = "steps_daily"; total.value = 234
        var earlier = total
        earlier.recordId = "yesterday"; earlier.endUtc = "2026-10-13T06:00:00.000Z"; earlier.startUtc = earlier.endUtc
        _ = try await repo.ingest([interval,total,earlier,synthetic()])
        let day = interval.date!
        let rows = try await repo.daily(day)
        XCTAssertEqual(rows.map { $0.id },["steps","heart_rate"])
        XCTAssertEqual(rows.first?.value,234)
        XCTAssertEqual(rows.first?.count,2)
        let records = try await repo.samples(day:day,metric:"steps",limit:50)
        XCTAssertEqual(records.count,2)
        let past = try await repo.daily(earlier.date!)
        XCTAssertEqual(past.first?.count,1)
    }

    func testIntervalSummaryAndHeartRange() async throws {
        let repo = try MeasurementRepository(directory:FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString))
        var row = synthetic()
        row.metric = "distance"; row.unit = "m"; row.value = 300; row.recordId = "one"
        var next = row
        next.recordId = "two"; next.endUtc = "2026-10-14T06:01:00.000Z"
        var pulse = synthetic()
        pulse.recordId = "later"; pulse.endUtc = next.endUtc; pulse.value = 95
        _ = try await repo.ingest([row,next,pulse,synthetic()])
        let summary = try await repo.daily(row.date!)
        XCTAssertEqual(summary.first?.low,72)
        XCTAssertEqual(summary.first?.high,95)
        XCTAssertEqual(summary.last?.value,600)
    }

    private func synthetic() -> Annex.Measurement { Annex.Measurement(recordId:"synthetic-heart",revision:1,sourceDeviceId:"test-watch",sourceProvider:"wear_health_services",metric:"heart_rate",startUtc:"2026-10-14T06:00:00.000Z",endUtc:"2026-10-14T06:00:00.000Z",value:72,unit:"bpm",quality:"valid",origin:"measured",timezoneId:"America/Chicago",sourceBootId:"boot",sourceMonotonicNanos:"18446744073709551615") }
}
