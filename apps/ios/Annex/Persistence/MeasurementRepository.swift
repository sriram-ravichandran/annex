import Foundation
import SQLite3

private let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)
actor MeasurementRepository {
    private var db: OpaquePointer?
    let directory: URL
    init(directory: URL? = nil) throws {
        var folder = try directory ?? FileManager.default.url(for: .applicationSupportDirectory,in: .userDomainMask,appropriateFor: nil,create: true).appendingPathComponent("Annex",isDirectory: true)
        try FileManager.default.createDirectory(at: folder,withIntermediateDirectories: true,attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
        var resource = URLResourceValues(); resource.isExcludedFromBackup = true; try folder.setResourceValues(resource)
        self.directory = folder
        guard sqlite3_open_v2(folder.appendingPathComponent("annex.sqlite").path,&db,SQLITE_OPEN_CREATE | SQLITE_OPEN_READWRITE | SQLITE_OPEN_FULLMUTEX,nil) == SQLITE_OK else { throw AnnexError.failure("Local history unavailable until unlock") }
        sqlite3_busy_timeout(db,3000)
        try Self.exec(db,"PRAGMA foreign_keys=ON; PRAGMA journal_mode=WAL; PRAGMA synchronous=FULL;")
        let version = try Self.scalar(db,"PRAGMA user_version;")
        guard version <= 4 else { throw AnnexError.failure("Database created by a newer Annex version") }
        if version == 0 {
            try Self.exec(db,"""
            BEGIN IMMEDIATE;
            CREATE TABLE measurement(device TEXT NOT NULL,id TEXT NOT NULL,revision INTEGER NOT NULL,json TEXT NOT NULL,deleted INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(device,id));
            CREATE TABLE ingestion_receipt(device TEXT NOT NULL,id TEXT NOT NULL,revision INTEGER NOT NULL,json TEXT NOT NULL,PRIMARY KEY(device,id,revision));
            CREATE TABLE healthkit_export_job(device TEXT NOT NULL,id TEXT NOT NULL,revision INTEGER NOT NULL,state TEXT NOT NULL,reason TEXT,PRIMARY KEY(device,id),FOREIGN KEY(device,id) REFERENCES measurement(device,id) ON DELETE CASCADE);
            CREATE TABLE healthkit_export_receipt(device TEXT NOT NULL,id TEXT NOT NULL,revision INTEGER NOT NULL,sample_uuid TEXT NOT NULL,PRIMARY KEY(device,id,revision));
            CREATE TABLE deletion_tombstone(device TEXT NOT NULL,id TEXT NOT NULL,reason TEXT NOT NULL,PRIMARY KEY(device,id));
            CREATE TABLE settings(key TEXT PRIMARY KEY,value BLOB NOT NULL);
            CREATE TABLE capability_snapshot(feature TEXT PRIMARY KEY,json TEXT NOT NULL);
            PRAGMA user_version=1;
            COMMIT;
            """)
        }
        if version < 2 {
            try Self.exec(db,"""
            BEGIN IMMEDIATE;
            CREATE TABLE IF NOT EXISTS healthkit_export_attempt(sample_uuid TEXT PRIMARY KEY,device TEXT NOT NULL,id TEXT NOT NULL,revision INTEGER NOT NULL);
            PRAGMA user_version=2;
            COMMIT;
            """)
        }
        if version < 3 {
            try Self.exec(db,"""
            BEGIN IMMEDIATE;
            CREATE TABLE healthkit_deletion_request(device TEXT NOT NULL,id TEXT NOT NULL,type TEXT NOT NULL,sync_identifier TEXT NOT NULL,PRIMARY KEY(device,id));
            CREATE INDEX measurement_workout ON measurement(device,json_extract(json,'$.workoutId'));
            CREATE INDEX export_job_state ON healthkit_export_job(state);
            PRAGMA user_version=3;
            COMMIT;
            """)
        }
        if version < 4 {
            try Self.exec(db,"""
            BEGIN IMMEDIATE;
            CREATE TABLE healthkit_deleted_observation(sample_uuid TEXT PRIMARY KEY);
            PRAGMA user_version=4;
            COMMIT;
            """)
        }
        // Protect main database and WAL/SHM. Directory protection also applies to newly created sidecars.
        for url in try FileManager.default.contentsOfDirectory(at: folder,includingPropertiesForKeys: nil) {
            try FileManager.default.setAttributes([.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication],ofItemAtPath: url.path)
        }
        try Self.exec(db,"CREATE INDEX IF NOT EXISTS measurement_by_end ON measurement(julianday(json_extract(json,'$.endUtc'))) WHERE deleted=0;")
        try Self.exec(db,"UPDATE healthkit_export_job SET state='pending',reason='recovering_save_receipt_window' WHERE state='saving';")
        try Self.exec(db,"UPDATE healthkit_export_job SET state='waiting_reconciliation',reason='Route finish may have succeeded; query exact identity before retry' WHERE state='route_saving';")
        try Self.exec(db,"UPDATE ingestion_receipt SET json='owner_deleted' WHERE EXISTS (SELECT 1 FROM deletion_tombstone t WHERE t.device=ingestion_receipt.device AND t.id=ingestion_receipt.id AND t.reason='deleted_locally');")
    }
    deinit { sqlite3_close(db) }
    private static func exec(_ db: OpaquePointer?, _ sql: String) throws {
        guard sqlite3_exec(db,sql,nil,nil,nil) == SQLITE_OK else { throw AnnexError.failure("Local database write failed (\(sqlite3_errcode(db)))") }
    }
    private static func scalar(_ db: OpaquePointer?, _ sql: String) throws -> Int {
        var stmt: OpaquePointer?; guard sqlite3_prepare_v2(db,sql,-1,&stmt,nil) == SQLITE_OK else { throw AnnexError.failure("Database query failed") }; defer { sqlite3_finalize(stmt) }
        guard sqlite3_step(stmt) == SQLITE_ROW else { return 0 }; return Int(sqlite3_column_int(stmt,0))
    }
    private func statement(_ sql: String, _ values: [String?] = []) throws -> OpaquePointer {
        var stmt: OpaquePointer?; guard sqlite3_prepare_v2(db,sql,-1,&stmt,nil) == SQLITE_OK, let stmt else { throw AnnexError.failure("Database statement failed") }
        for (i,value) in values.enumerated() {
            let status: Int32 = value.map { sqlite3_bind_text(stmt,Int32(i+1),$0,-1,transient) } ?? sqlite3_bind_null(stmt,Int32(i+1))
            if status != SQLITE_OK { sqlite3_finalize(stmt); throw AnnexError.failure("Database binding failed") }
        }; return stmt
    }
    private func execute(_ sql: String,_ values: [String?] = []) throws {
        let stmt = try statement(sql,values); defer { sqlite3_finalize(stmt) }
        guard sqlite3_step(stmt) == SQLITE_DONE else { throw AnnexError.failure("Database commit failed (\(sqlite3_errcode(db)))") }
    }
    private func row(_ sql: String,_ values: [String?] = []) throws -> [String?]? {
        let stmt = try statement(sql,values); defer { sqlite3_finalize(stmt) }
        let status = sqlite3_step(stmt)
        guard status == SQLITE_ROW else { if status != SQLITE_DONE { throw AnnexError.failure("Database read failed") }; return nil }
        return (0..<sqlite3_column_count(stmt)).map { i in sqlite3_column_text(stmt,i).map { String(cString:$0) } }
    }
    func ingest(_ records: [Measurement]) throws -> [AckItem] {
        try Self.exec(db,"BEGIN IMMEDIATE;")
        do {
            var items: [AckItem] = []
            for r in records {
                let json = String(decoding: try r.data(),as: UTF8.self)
                let key = [r.sourceDeviceId,r.recordId,String(r.revision)]
                if let prior = try row("SELECT json FROM ingestion_receipt WHERE device=? AND id=? AND revision=?",key) {
                    let identical = prior[0] == json || prior[0] == "owner_deleted"
                    items.append(AckItem(sourceDeviceId:r.sourceDeviceId,recordId:r.recordId,revision:r.revision,status:identical ? "already_stored" : "rejected",reason:identical ? nil : "revision_conflict")); continue
                }
                if let prior = try row("SELECT revision FROM measurement WHERE device=? AND id=?",Array(key.prefix(2))), let text = prior[0], let revision = Int(text), revision >= r.revision {
                    items.append(AckItem(sourceDeviceId:r.sourceDeviceId,recordId:r.recordId,revision:r.revision,status:"rejected",reason:"stale_revision")); continue
                }
                if let tombstone = try row("SELECT reason FROM deletion_tombstone WHERE device=? AND id=?",Array(key.prefix(2))), tombstone[0] == "deleted_locally" {
                    try execute("INSERT INTO ingestion_receipt(device,id,revision,json) VALUES(?,?,?,?)",key + ["owner_deleted"])
                    items.append(AckItem(sourceDeviceId:r.sourceDeviceId,recordId:r.recordId,revision:r.revision,status:"stored",reason:"owner_deleted_suppressed")); continue
                }
                try execute("INSERT INTO measurement(device,id,revision,json,deleted) VALUES(?,?,?,?,?) ON CONFLICT(device,id) DO UPDATE SET revision=excluded.revision,json=excluded.json,deleted=excluded.deleted",key + [json,r.deleted ? "1":"0"])
                try execute("INSERT INTO ingestion_receipt(device,id,revision,json) VALUES(?,?,?,?)",key + [json])
                let suppressed = try row("SELECT reason FROM deletion_tombstone WHERE device=? AND id=?",Array(key.prefix(2))) != nil
                let state = r.deleted ? "deleted" : suppressed ? "user_suppressed" : HealthMapping.supports(r) ? "pending" : "unsupported_mapping"
                try execute("INSERT INTO healthkit_export_job(device,id,revision,state,reason) VALUES(?,?,?,?,?) ON CONFLICT(device,id) DO UPDATE SET revision=excluded.revision,state=excluded.state,reason=excluded.reason",key + [state,state == "unsupported_mapping" ? "No validated Apple Health mapping" : nil])
                items.append(AckItem(sourceDeviceId:r.sourceDeviceId,recordId:r.recordId,revision:r.revision,status:"stored",reason:nil))
            }
            try Self.exec(db,"COMMIT;"); return items
        } catch { try? Self.exec(db,"ROLLBACK;"); throw error }
    }
    // Use local calendar boundaries, including 23- and 25-hour days.
    func daily(_ day: Date, calendar: Calendar = .current) throws -> [DailyMetric] {
        guard let range = calendar.dateInterval(of:.day, for:day) else { return [] }
        let stmt = try statement("""
            WITH points AS (
              SELECT device,id,json_extract(json,'$.metric') AS metric,
                json_extract(json,'$.value') AS value, json_extract(json,'$.workoutId') AS workout,
                julianday(json_extract(json,'$.startUtc')) AS start,
                julianday(json_extract(json,'$.endUtc')) AS finish
              FROM measurement WHERE deleted=0 AND julianday(json_extract(json,'$.endUtc')) >= julianday(?)
                AND julianday(json_extract(json,'$.endUtc')) < julianday(?)
            ), grouped AS (
              SELECT *, CASE metric WHEN 'steps_daily' THEN 'steps' WHEN 'floors_daily' THEN 'floors'
                WHEN 'distance_daily' THEN 'distance' ELSE metric END AS family,
                metric IN ('steps_daily','floors_daily','distance_daily') AS daily
              FROM points
            ), ranked AS (
              SELECT *, row_number() OVER (PARTITION BY family ORDER BY daily DESC,finish DESC,id) AS rank,
                count(*) OVER (PARTITION BY family) AS n,
                min(value) OVER (PARTITION BY family) AS low, max(value) OVER (PARTITION BY family) AS high,
                max(finish) OVER (PARTITION BY family,device ORDER BY start,finish,id ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING) AS prior
              FROM grouped
            ), totals AS (
              SELECT *, sum(CASE WHEN workout IS NULL AND (prior IS NULL OR start>=prior) THEN value END)
                OVER (PARTITION BY family,device) AS total FROM ranked
            )
            SELECT family,m.json,n,low,high,total FROM totals t JOIN measurement m USING(device,id) WHERE rank=1
            """,[WireDate.string(range.start),WireDate.string(range.end)])
        defer { sqlite3_finalize(stmt) }
        var result = [DailyMetric]()
        while sqlite3_step(stmt) == SQLITE_ROW {
            let key = String(cString:sqlite3_column_text(stmt,0))
            let record = try JSONDecoder().decode(Measurement.self,from:Data(String(cString:sqlite3_column_text(stmt,1)).utf8))
            func number(_ i:Int32) -> Double? { sqlite3_column_type(stmt,i) == SQLITE_NULL ? nil : sqlite3_column_double(stmt,i) }
            result.append(DailyMetric(id:key, record:record, count:Int(sqlite3_column_int(stmt,2)), low:number(3), high:number(4), intervalTotal:number(5)))
        }
        return result.sorted { ($0.order,$0.id) < ($1.order,$1.id) }
    }

    func samples(day: Date, metric: String, limit: Int) throws -> [Measurement] {
        guard let range = Calendar.current.dateInterval(of:.day,for:day) else { return [] }
        let stmt = try statement("""
            SELECT json FROM measurement WHERE deleted=0
              AND julianday(json_extract(json,'$.endUtc')) >= julianday(?)
              AND julianday(json_extract(json,'$.endUtc')) < julianday(?)
              AND json_extract(json,'$.metric') IN (?,?)
            ORDER BY julianday(json_extract(json,'$.endUtc')) DESC,id LIMIT ?
            """,[WireDate.string(range.start),WireDate.string(range.end),metric,metric+"_daily",String(limit)])
        defer { sqlite3_finalize(stmt) }
        var rows = [Measurement]()
        while sqlite3_step(stmt) == SQLITE_ROW {
            rows.append(try JSONDecoder().decode(Measurement.self,from:Data(String(cString:sqlite3_column_text(stmt,0)).utf8)))
        }
        return rows
    }
    func history(limit: Int = 500) throws -> [Measurement] {
        let stmt = try statement("SELECT json FROM measurement WHERE deleted=0 ORDER BY json_extract(json,'$.endUtc') DESC LIMIT ?",[String(min(limit,10000))]); defer { sqlite3_finalize(stmt) }
        var result: [Measurement] = []
        while sqlite3_step(stmt) == SQLITE_ROW {
            guard let bytes = sqlite3_column_text(stmt,0) else { continue }
            result.append(try JSONDecoder().decode(Measurement.self,from: Data(String(cString:bytes).utf8)))
        }; return result
    }
    func measurement(device: String,id: String) throws -> Measurement? {
        guard let values = try row("SELECT json FROM measurement WHERE device=? AND id=? AND deleted=0",[device,id]),let text = values[0] else { return nil }
        return try JSONDecoder().decode(Measurement.self,from:Data(text.utf8))
    }
    func exportUUID(_ record: Measurement) throws -> UUID? {
        guard let values = try row("SELECT sample_uuid FROM healthkit_export_receipt WHERE device=? AND id=? AND revision=?",[record.sourceDeviceId,record.recordId,String(record.revision)]),let text = values[0] else { return nil }
        return UUID(uuidString:text)
    }
    func jobs(limit: Int = 100,pendingOnly: Bool = false) throws -> [ExportJob] {
        let filter = pendingOnly ? "WHERE j.state IN ('pending','saving','waiting_unlock','retryable_error','waiting_dependency','waiting_reconciliation')" : ""
        let order = pendingOnly ? "ASC" : "DESC"
        let stmt = try statement("SELECT m.json,j.state,j.reason FROM healthkit_export_job j JOIN measurement m USING(device,id) \(filter) ORDER BY CASE WHEN json_extract(m.json,'$.metric')='workout' THEN 0 ELSE 1 END,json_extract(m.json,'$.endUtc') \(order) LIMIT ?",[String(min(limit,10000))]); defer { sqlite3_finalize(stmt) }
        var result: [ExportJob] = []
        while sqlite3_step(stmt) == SQLITE_ROW {
            let r = try JSONDecoder().decode(Measurement.self,from: Data(String(cString:sqlite3_column_text(stmt,0)).utf8))
            result.append(ExportJob(record:r,state:String(cString:sqlite3_column_text(stmt,1)),reason:sqlite3_column_text(stmt,2).map { String(cString:$0) }))
        }; return result
    }
    func exportState(_ record: Measurement,_ state: String,_ reason: String? = nil) throws {
        try execute("UPDATE healthkit_export_job SET state=?,reason=? WHERE device=? AND id=? AND revision=?",[state,reason,record.sourceDeviceId,record.recordId,String(record.revision)])
    }
    func exportReceipt(_ record: Measurement,uuid: String) throws {
        try Self.exec(db,"BEGIN IMMEDIATE;")
        do {
            try execute("INSERT OR REPLACE INTO healthkit_export_receipt VALUES(?,?,?,?)",[record.sourceDeviceId,record.recordId,String(record.revision),uuid])
            try execute("INSERT OR IGNORE INTO healthkit_export_attempt VALUES(?,?,?,?)",[uuid,record.sourceDeviceId,record.recordId,String(record.revision)])
            if try row("SELECT 1 FROM healthkit_deleted_observation WHERE sample_uuid=?",[uuid]) != nil,
               let current = try row("SELECT revision FROM measurement WHERE device=? AND id=?",[record.sourceDeviceId,record.recordId]),current[0] == String(record.revision) {
                try execute("INSERT OR REPLACE INTO deletion_tombstone VALUES(?,?,'deleted_in_apple_health')",[record.sourceDeviceId,record.recordId])
            }
            let suppressed = try row("SELECT 1 FROM deletion_tombstone WHERE device=? AND id=?",[record.sourceDeviceId,record.recordId]) != nil
            try exportState(record,suppressed ? "user_suppressed" : "exported"); try Self.exec(db,"COMMIT;")
        } catch { try? Self.exec(db,"ROLLBACK;"); throw error }
    }
    func prepareExport(_ record: Measurement,uuid: String) throws {
        // Persist the intended UUID BEFORE HealthKit save, so even a save-success/receipt-crash deletion can be identified.
        try Self.exec(db,"BEGIN IMMEDIATE;")
        do {
            try execute("INSERT OR IGNORE INTO healthkit_export_attempt VALUES(?,?,?,?)",[uuid,record.sourceDeviceId,record.recordId,String(record.revision)])
            try exportState(record,"saving"); try Self.exec(db,"COMMIT;")
        } catch { try? Self.exec(db,"ROLLBACK;"); throw error }
    }
    func suppressDeletedSample(uuid: String) throws {
        // Retain even a currently unknown UUID: route builders expose UUID only after save completes.
        try execute("INSERT OR IGNORE INTO healthkit_deleted_observation VALUES(?)",[uuid])
        guard let key = try row("SELECT a.device,a.id FROM healthkit_export_attempt a JOIN measurement m ON a.device=m.device AND a.id=m.id AND a.revision=m.revision WHERE a.sample_uuid=?",[uuid]) else { return }
        try Self.exec(db,"BEGIN IMMEDIATE;")
        do {
            try execute("INSERT OR REPLACE INTO deletion_tombstone VALUES(?,?,'deleted_in_apple_health')",key)
            try execute("UPDATE healthkit_export_job SET state='user_suppressed',reason='deleted_in_apple_health' WHERE device=? AND id=?",key)
            try Self.exec(db,"COMMIT;")
        } catch { try? Self.exec(db,"ROLLBACK;"); throw error }
    }
    func retryPermissionJobs() throws { try execute("UPDATE healthkit_export_job SET state='pending',reason=NULL WHERE state='waiting_permission'") }
    func capabilities(device: String) throws -> [FeatureStatus] {
        let s = try statement("SELECT json FROM capability_snapshot WHERE feature LIKE ? ORDER BY feature",[device + "/%"]); defer { sqlite3_finalize(s) }
        var result: [FeatureStatus] = []
        while sqlite3_step(s) == SQLITE_ROW { result.append(try JSONDecoder().decode(FeatureStatus.self,from:Data(String(cString:sqlite3_column_text(s,0)).utf8))) }
        return result
    }
    func capabilities(_ features: [FeatureStatus], device: String) throws {
        guard features.count <= 10,device.utf8.count <= 128 else { throw AnnexError.failure("Capability report exceeds bounds") }
        try Self.exec(db,"BEGIN IMMEDIATE;")
        do {
            for feature in features {
                guard !feature.featureId.isEmpty,feature.featureId.utf8.count <= 128,feature.reason.utf8.count <= 1024 else { throw AnnexError.failure("Invalid capability report") }
                // A reported sensor capability is not physical verification evidence.
                var actual = feature; actual.verifiedWorking = false
                try execute("INSERT OR REPLACE INTO capability_snapshot(feature,json) VALUES(?,?)",[device + "/" + actual.featureId,String(decoding:try JSONEncoder().encode(actual),as:UTF8.self)])
            }
            try Self.exec(db,"COMMIT;")
        } catch { try? Self.exec(db,"ROLLBACK;"); throw error }
    }
    func suppressExport(_ record: Measurement, reason: String) throws {
        try Self.exec(db,"BEGIN IMMEDIATE;")
        do {
            try execute("INSERT OR REPLACE INTO deletion_tombstone VALUES(?,?,?)",[record.sourceDeviceId,record.recordId,reason])
            try exportState(record,"delete_pending",reason); try Self.exec(db,"COMMIT;")
        } catch { try? Self.exec(db,"ROLLBACK;"); throw error }
    }
    func requestHealthDeletion(_ record: Measurement, type: String) throws {
        try Self.exec(db,"BEGIN IMMEDIATE;")
        do {
            try execute("INSERT OR REPLACE INTO deletion_tombstone VALUES(?,?,'owner_selected_health_deletion')",[record.sourceDeviceId,record.recordId])
            // Intents survive local history deletion and process termination independently of export jobs.
            try execute("INSERT OR REPLACE INTO healthkit_deletion_request VALUES(?,?,?,?)",[record.sourceDeviceId,record.recordId,type,HealthMapping.syncIdentifier(record)])
            try exportState(record,"delete_pending","Owner requested removal from Apple Health")
            try Self.exec(db,"COMMIT;")
        } catch { try? Self.exec(db,"ROLLBACK;"); throw error }
    }
    func pendingHealthDeletions() throws -> [HealthDeletionRequest] {
        let s = try statement("SELECT device,id,type,sync_identifier FROM healthkit_deletion_request"); defer { sqlite3_finalize(s) }
        var result: [HealthDeletionRequest] = []
        while sqlite3_step(s) == SQLITE_ROW {
            result.append(HealthDeletionRequest(device:String(cString:sqlite3_column_text(s,0)),id:String(cString:sqlite3_column_text(s,1)),type:String(cString:sqlite3_column_text(s,2)),syncIdentifier:String(cString:sqlite3_column_text(s,3))))
        }; return result
    }
    func completeHealthDeletion(_ request: HealthDeletionRequest) throws {
        try Self.exec(db,"BEGIN IMMEDIATE;")
        do {
            try execute("DELETE FROM healthkit_deletion_request WHERE device=? AND id=?",[request.device,request.id])
            try execute("UPDATE healthkit_export_job SET state='user_suppressed',reason='owner_selected_health_deletion' WHERE device=? AND id=?",[request.device,request.id])
            try Self.exec(db,"COMMIT;")
        } catch { try? Self.exec(db,"ROLLBACK;"); throw error }
    }
    func mayExport(_ record: Measurement) throws -> Bool {
        let values = [record.sourceDeviceId,record.recordId]
        return try row("SELECT 1 FROM measurement WHERE device=? AND id=? AND revision=? AND deleted=0",values + [String(record.revision)]) != nil && row("SELECT 1 FROM deletion_tombstone WHERE device=? AND id=?",values) == nil
    }
    func reExport(_ record: Measurement) throws {
        guard try row("SELECT 1 FROM healthkit_deletion_request WHERE device=? AND id=?",[record.sourceDeviceId,record.recordId]) == nil else { throw AnnexError.failure("Finish the pending Apple Health deletion before re-exporting") }
        try Self.exec(db,"BEGIN IMMEDIATE;")
        do {
            try execute("DELETE FROM deletion_tombstone WHERE device=? AND id=?",[record.sourceDeviceId,record.recordId])
            try exportState(record,"pending","owner_requested_reexport"); try Self.exec(db,"COMMIT;")
        } catch { try? Self.exec(db,"ROLLBACK;"); throw error }
    }
    func setting(_ key: String) throws -> Data? {
        let s = try statement("SELECT value FROM settings WHERE key=?",[key]); defer { sqlite3_finalize(s) }
        guard sqlite3_step(s) == SQLITE_ROW, let b = sqlite3_column_blob(s,0) else { return nil }; return Data(bytes:b,count:Int(sqlite3_column_bytes(s,0)))
    }
    func setting(_ key: String,data: Data) throws {
        let s = try statement("INSERT OR REPLACE INTO settings(key,value) VALUES(?,?)",[key]); defer { sqlite3_finalize(s) }
        _ = data.withUnsafeBytes { sqlite3_bind_blob(s,2,$0.baseAddress,Int32(data.count),transient) }
        guard sqlite3_step(s) == SQLITE_DONE else { throw AnnexError.failure("Settings write failed") }
    }
    func deleteLocalHistory() throws {
        // Keep transport receipts and suppression keys: an ACK-lost replay must not resurrect owner-deleted history.
        try Self.exec(db,"BEGIN IMMEDIATE; INSERT OR REPLACE INTO deletion_tombstone SELECT device,id,'deleted_locally' FROM measurement; UPDATE ingestion_receipt SET json='owner_deleted' WHERE EXISTS (SELECT 1 FROM deletion_tombstone t WHERE t.device=ingestion_receipt.device AND t.id=ingestion_receipt.id AND t.reason='deleted_locally'); DELETE FROM measurement; COMMIT;")
        for file in try FileManager.default.contentsOfDirectory(at:directory,includingPropertiesForKeys:[.isRegularFileKey]) {
            let name = file.lastPathComponent
            guard name.hasPrefix("Annex-health-export-") || name.hasPrefix("Annex-raw-export-"),
                  ["json", "jsonl"].contains(file.pathExtension),
                  try file.resourceValues(forKeys: [.isRegularFileKey]).isRegularFile == true else { continue }
            try FileManager.default.removeItem(at: file)
        }
    }
    func exportHealth() throws -> URL {
        let url = directory.appendingPathComponent("Annex-health-export-\(UUID().uuidString).json")
        try Data("[\n".utf8).write(to:url,options:[.atomic,.completeFileProtectionUntilFirstUserAuthentication])
        let file = try FileHandle(forWritingTo:url); defer { try? file.close() }; try file.seekToEnd()
        let stmt = try statement("SELECT json FROM measurement WHERE deleted=0 ORDER BY json_extract(json,'$.endUtc') ASC"); defer { sqlite3_finalize(stmt) }
        var first = true
        while true {
            let result = sqlite3_step(stmt)
            if result == SQLITE_DONE { break }
            guard result == SQLITE_ROW,let bytes = sqlite3_column_text(stmt,0) else { throw AnnexError.failure("Health export failed; no complete export file was shared") }
            if !first { try file.write(contentsOf:Data(",\n".utf8)) }; first = false
            try file.write(contentsOf:Data(String(cString:bytes).utf8))
        }
        try file.write(contentsOf:Data("\n]\n".utf8)); try file.synchronize(); return url
    }
    func exportRaw(_ manifest: Measurement) throws -> URL {
        _ = try RawRecord.validate(manifest)
        guard manifest.details?["kind"]?.string == "manifest",let session = manifest.details?["sessionId"]?.string else { throw AnnexError.failure("Select a raw-session manifest") }
        let stmt = try statement("SELECT json FROM measurement WHERE device=? AND deleted=0 AND json_extract(json,'$.metric')=? AND json_extract(json,'$.details.sessionId')=? AND json_extract(json,'$.details.kind')='chunk' ORDER BY CAST(json_extract(json,'$.details.offset') AS INTEGER)",[manifest.sourceDeviceId,manifest.metric,session]); defer { sqlite3_finalize(stmt) }
        var bytes = Data(), index = 0
        while true {
            let status = sqlite3_step(stmt)
            if status == SQLITE_DONE { break }
            guard status == SQLITE_ROW else { throw AnnexError.failure("Raw export database read failed") }
            let record = try JSONDecoder().decode(Measurement.self,from:Data(String(cString:sqlite3_column_text(stmt,0)).utf8))
            guard let chunk = try RawRecord.validate(record),record.details?["offset"]?.string == String(bytes.count),record.details?["index"]?.number == Double(index),bytes.count + chunk.count <= 1048576 else { throw AnnexError.failure("Raw session has missing, duplicate or out-of-order chunks; finish syncing") }
            bytes.append(chunk); index += 1
        }
        guard manifest.details?["chunks"]?.number == Double(index),manifest.details?["totalBytes"]?.string == String(bytes.count),manifest.details?["sha256"]?.string == RawRecord.hash(bytes) else { throw AnnexError.failure("Raw session is incomplete; finish syncing before export") }
        let url = directory.appendingPathComponent("Annex-raw-export-\(UUID().uuidString).jsonl")
        try bytes.write(to:url,options:[.atomic,.completeFileProtectionUntilFirstUserAuthentication]); return url
    }
}

actor HealthIngestor {
    let repository: MeasurementRepository
    init(repository: MeasurementRepository) { self.repository = repository }
    func capabilities(_ features: [FeatureStatus],device: String) async throws { try await repository.capabilities(features,device:device) }
    func ingest(_ data: Data, expectedDevice: String) async throws -> [AckItem] {
        guard data.count <= 8192, let payload = try JSONSerialization.jsonObject(with:data) as? [String:Any], let raw = payload["records"] as? [[String:Any]], (1...100).contains(raw.count) else { throw AnnexError.failure("Invalid health batch") }
        var valid: [Measurement] = [], rejected: [AckItem] = []
        for item in raw {
            let bytes = try JSONSerialization.data(withJSONObject:item,options:[.sortedKeys])
            do {
                try PeerAuthenticator.validate(bytes)
                let record = try JSONDecoder().decode(Measurement.self,from:bytes)
                _ = try RawRecord.validate(record)
                guard record.sourceDeviceId == expectedDevice else { throw AnnexError.failure("Source identity mismatch") }
                valid.append(record)
            } catch {
                rejected.append(AckItem(sourceDeviceId:item["sourceDeviceId"] as? String ?? "",recordId:item["recordId"] as? String ?? "",revision:item["revision"] as? Int ?? 0,status:"rejected",reason:"invalid_record_or_source"))
            }
        }
        // Return only after SQLite commit; no BLE write callback is treated as a receipt.
        return try await repository.ingest(valid) + rejected
    }
}
