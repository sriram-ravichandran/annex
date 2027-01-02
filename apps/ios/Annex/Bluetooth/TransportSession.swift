import UIKit
import Foundation
import CoreBluetooth
import Combine

// Model identifiers from Xcode's device catalog. Never transmit a personal device name.
enum DeviceLabels {
    private static let phones = [
        "iPhone19,2": "iPhone 18 Pro",
        "iPhone19,3": "iPhone 18 Pro Max",
        "iPhone19,4": "iPhone Duo",
        "iPhone18,1": "iPhone 17 Pro",
        "iPhone18,2": "iPhone 17 Pro Max",
        "iPhone18,5": "iPhone 17e",
        "iPhone18,4": "iPhone Air",
        "iPhone18,3": "iPhone 17",
        "iPhone17,1": "iPhone 16 Pro",
        "iPhone17,2": "iPhone 16 Pro Max",
        "iPhone17,5": "iPhone 16e",
        "iPhone17,3": "iPhone 16",
        "iPhone17,4": "iPhone 16 Plus",
        "iPhone16,1": "iPhone 15 Pro",
        "iPhone16,2": "iPhone 15 Pro Max",
        "iPhone15,4": "iPhone 15",
        "iPhone15,5": "iPhone 15 Plus",
        "iPhone15,2": "iPhone 14 Pro",
        "iPhone15,3": "iPhone 14 Pro Max",
        "iPhone14,7": "iPhone 14",
        "iPhone14,8": "iPhone 14 Plus",
        "iPhone14,6": "iPhone SE (3rd generation)",
        "iPhone14,2": "iPhone 13 Pro",
        "iPhone14,3": "iPhone 13 Pro Max",
        "iPhone14,5": "iPhone 13",
        "iPhone14,4": "iPhone 13 mini",
        "iPhone13,3": "iPhone 12 Pro",
        "iPhone13,4": "iPhone 12 Pro Max",
        "iPhone13,2": "iPhone 12",
        "iPhone13,1": "iPhone 12 mini",
        "iPhone12,8": "iPhone SE (2nd generation)",
        "iPhone12,3": "iPhone 11 Pro",
        "iPhone12,5": "iPhone 11 Pro Max",
        "iPhone12,1": "iPhone 11",
        "iPhone11,8": "iPhone Xʀ",
        "iPhone11,2": "iPhone Xs",
        "iPhone11,4": "iPhone Xs Max",
    ]
    static func phone(_ identifier: String) -> String { phones[identifier] ?? "iPhone" }
    static var localPhone: String {
        var info = utsname()
        guard uname(&info) == 0 else { return "iPhone" }
        return withUnsafeBytes(of: &info.machine) {
            phone(String(decoding: $0.prefix { $0 != 0 }, as: UTF8.self))
        }
    }

    static func watch(_ model: String?) -> String {
        guard let name = model?.trimmingCharacters(in: .whitespacesAndNewlines),
              !name.isEmpty, name.count <= 48, name != "Annex watch",
              name.rangeOfCharacter(from: .controlCharacters) == nil else { return "Wear OS watch" }
        return name
    }
}

// A brief Core Bluetooth connection does not establish a stable Annex session.
struct ReconnectPolicy {
    private static let delays: [TimeInterval] = [2, 4, 8, 16]
    private var attempts = 0
    private var readySince: TimeInterval?
    private var shortSessions = 0
    var shouldPauseAccessories: Bool { shortSessions >= 2 }

    mutating func authenticated(at uptime: TimeInterval) {
        if readySince == nil { readySince = uptime }
    }

    mutating func nextDelay(at uptime: TimeInterval) -> TimeInterval? {
        if let readySince {
            if uptime - readySince >= 60 {
                attempts = 0
                shortSessions = 0
            } else {
                shortSessions += 1
            }
        }
        readySince = nil
        guard attempts < Self.delays.count else { return nil }
        defer { attempts += 1 }
        return Self.delays[attempts]
    }
}

// Core Bluetooth may restore the physical connection and its notification subscription.
// Every app session still needs one fresh exchange, in this order.
enum LinkSetup {
    case idle, services, characteristics, info, unsubscribing, subscribing, started

    mutating func afterInfo(alreadySubscribed: Bool) -> Bool {
        self = alreadySubscribed ? .unsubscribing : .subscribing
        return !alreadySubscribed
    }

    enum Action { case enable, handshake, ignore, failed }
    mutating func notificationChanged(enabled: Bool) -> Action {
        switch self {
        case .unsubscribing where !enabled: self = .subscribing; return .enable
        case .subscribing where enabled: self = .started; return .handshake
        case .unsubscribing, .subscribing: return .failed
        case .started where !enabled: return .failed
        default: return .ignore
        }
    }
}

// The iPhone's ANCS authorization flag and the watch's live evidence are separate.
// Never persist the latter or reuse it after a reconnect.
struct WatchAccessoryStatus: Decodable, Equatable {
    enum Service: String, Decodable { case checking, subscribed, received, unavailable, interrupted }
    let notifications: Service
    let music: Service
    let alertsEnabled: Bool

    var notificationLabel: String {
        switch notifications {
        case .checking: return "Checking watch"
        case .subscribed: return alertsEnabled ? "Subscribed" : "Watch alerts off"
        case .received: return alertsEnabled ? "Received on watch" : "Received · alerts off"
        case .unavailable: return "Sharing unavailable"
        case .interrupted: return "Reconnect to retry"
        }
    }
    var musicLabel: String {
        switch music {
        case .checking: return "Checking watch"
        case .subscribed: return "Subscribed"
        case .received: return "Player state received"
        case .unavailable, .interrupted: return "Unavailable"
        }
    }
}

// Core Bluetooth dispatches both delegates on the manager's explicit main queue.
@MainActor final class TransportSession: NSObject, ObservableObject, @preconcurrency CBCentralManagerDelegate, @preconcurrency CBPeripheralDelegate {
    @Published private(set) var state = ConnectionState.idle {
        didSet { trace(state.rawValue) }
    }
    @Published private(set) var accessoryServices = !UserDefaults.standard.bool(forKey: "syncOnly")
    @Published private(set) var fallbackActive = false
    #if DEBUG
    private let linkTest = ProcessInfo.processInfo.environment["ANNEX_LINK_TEST"]
    private var events = [String]()
    #endif
    private func trace(_ event: String) {
        #if DEBUG
        // Only state transitions and numeric errors for a developer-initiated link test.
        guard linkTest != nil else { return }
        events = Array((events + ["\(Int(ProcessInfo.processInfo.systemUptime)) \(event)"]).suffix(48))
        if let url = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first {
            try? events.joined(separator: "\n").write(to: url.appendingPathComponent("annex-link-test.txt"), atomically: true, encoding: .utf8)
        }
        #endif
    }
    @Published private(set) var detail = "Pair a watch to begin"
    @Published private(set) var ancsAuthorized = false
    @Published private(set) var watchAccessory: WatchAccessoryStatus?
    var notificationLabel: String {
        guard accessoryServices else { return "Paused for sync" }
        guard state == .ready else { return "Not connected" }
        return watchAccessory?.notificationLabel ?? (ancsAuthorized ? "Authorized · checking watch" : "Checking watch")
    }
    var musicLabel: String {
        guard accessoryServices else { return "Paused for sync" }
        guard state == .ready else { return "Not connected" }
        return watchAccessory?.musicLabel ?? "Checking watch"
    }
    @Published private(set) var lastSync: Date?
    @Published private(set) var serviceEvidence = [String]()
    @Published private(set) var watchModel = DeviceLabels.watch(UserDefaults.standard.string(forKey: "pairedWatchModel"))
    @Published private(set) var peerDeviceId: String?
    @Published private(set) var watchSettingsStatus = "Connect to change watch settings"
    var onCommitted: (() -> Void)?
    private var manager: CBCentralManager!
    private var peripheral: CBPeripheral?
    private var setup = LinkSetup.idle
    private var input: CBCharacteristic?, output: CBCharacteristic?
    private var material: PairingMaterial?
    private var pendingExpiry: Date?
    private var authenticator: PeerAuthenticator?
    private var assembler = Reassembler()
    private var handshaken = false
    private var tx: UInt16 = 0
    private var frames = [Data]()
    private var writing = false
    private var pendingStatuses: [String:[String:Any]] = [:]
    private var sentStatuses: [String:String] = [:]
    private var reconnectPolicy = ReconnectPolicy()
    private var retryTask: Task<Void,Never>?, scanTask: Task<Void,Never>?, deadlineTask: Task<Void,Never>?
    private var receiveQueue: [(UInt16,Data)] = []
    private var receiving = false
    private var wantsConnection = false
    private var repairRequired = false
    private let ingestor: HealthIngestor
    private let phoneId: String
    static let service = CBUUID(string:"b8611250-152b-4ddd-a37f-a7dcd5006f01")
    static let info = CBUUID(string:"b8611251-152b-4ddd-a37f-a7dcd5006f01")
    static let incoming = CBUUID(string:"b8611253-152b-4ddd-a37f-a7dcd5006f01")
    static let outgoing = CBUUID(string:"b8611252-152b-4ddd-a37f-a7dcd5006f01")
    init(ingestor: HealthIngestor) {
        self.ingestor = ingestor
        let existingId = UserDefaults.standard.string(forKey:"installationId")
        phoneId = existingId ?? UUID().uuidString
        repairRequired = existingId == nil && (try? PeerStore.load()) != nil
        UserDefaults.standard.set(phoneId,forKey:"installationId")
        super.init()
        manager = CBCentralManager(delegate:self,queue:.main,options:[CBCentralManagerOptionRestoreIdentifierKey:"app.annex.central"])
    }
    #if DEBUG
    func startLinkTestIfRequested() {
        guard let linkTest, ["sync", "full", "saved"].contains(linkTest) else { return }
        if linkTest != "saved" { accessoryServices = linkTest == "full" }
        resume()
    }
    #endif

    func setAccessories(_ enabled: Bool) {
        guard accessoryServices != enabled else { return }
        let restart = wantsConnection
        if restart { disconnect() }
        accessoryServices = enabled
        fallbackActive = false
        UserDefaults.standard.set(!enabled, forKey: "syncOnly")
        if restart { resume() }
    }

    func pair(qr: String) throws {
        let candidate = try PairingMaterial.parse(qr)
        disconnect(manual:false); wantsConnection = true; material = candidate; pendingExpiry = Date().addingTimeInterval(120)
        detail = "Find the watch, then confirm the iPhone on its screen"; scan()
    }
    func resumeSavedLink() {
        guard !UserDefaults.standard.bool(forKey:"manualDisconnect"),
              UserDefaults.standard.string(forKey:"peerDeviceId") != nil,
              state == .idle || state == .bluetooth_off || state == .backoff else { return }
        resume()
    }
    func resume() {
        UserDefaults.standard.set(false,forKey:"manualDisconnect")
        guard state != .ready, state != .connecting, state != .authenticating, state != .discovering else { return }
        reconnectPolicy = ReconnectPolicy()
        wantsConnection = true
        guard !repairRequired else { state = .needs_user_action; detail = "New iPhone installation detected. Scan a fresh watch QR, then replay retained history."; return }
        do { if material == nil { material = try PeerStore.load() }; guard material != nil else { state = .needs_user_action; detail = "Scan the private QR on your watch"; return }; scan() }
        catch { state = .needs_user_action; detail = "Unlock iPhone to access pairing key" }
    }
    func scan() {
        guard manager.state == .poweredOn else { state = manager.state == .unauthorized ? .needs_user_action : .bluetooth_off; detail = "Bluetooth must be enabled and authorized"; return }
        guard material != nil else { state = .needs_user_action; detail = "Pair the watch first"; return }
        if let expiry = pendingExpiry, expiry < Date() { material = nil; pendingExpiry = nil; state = .needs_user_action; detail = "QR expired. Create a new pairing QR."; return }
        retryTask?.cancel(); scanTask?.cancel(); state = .discovering
        manager.scanForPeripherals(withServices:[Self.service],options:[CBCentralManagerScanOptionAllowDuplicatesKey:false])
        if pendingExpiry == nil {
            detail = "Looking for your watch…"
            return
        }
        scanTask = Task { try? await Task.sleep(nanoseconds:20_000_000_000); guard !Task.isCancelled, self.state == .discovering else { return }; self.manager.stopScan(); self.state = .needs_user_action; self.detail = "Watch not found. Keep it nearby with Annex bridge running, then retry." }
    }
    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        switch central.state {
        case .poweredOn:
            guard material != nil, wantsConnection, setup == .idle, state != .backoff, state != .discovering else { return }
            if let peripheral, peripheral.state == .connected {
                discover(peripheral)
            } else if peripheral?.state == .connecting {
                state = .connecting
                deadline(30, reason:"Connection timed out")
            } else {
                peripheral?.delegate = nil
                peripheral = nil
                scan()
            }
        case .unauthorized: disconnect(manual:false); state = .needs_user_action; detail = "Allow Bluetooth in Settings"
        case .unsupported:
            disconnect(manual:false)
            state = .unsupported
            #if targetEnvironment(simulator)
            detail = "Use a physical iPhone to pair your watch. Bluetooth is unavailable in this simulator."
            #else
            detail = "Bluetooth Low Energy is unavailable on this device."
            #endif
        default:
            peripheral?.delegate = nil
            peripheral = nil
            resetSession(); state = .bluetooth_off; detail = "Bluetooth is off or unavailable"
        }
    }
    func centralManager(_ central: CBCentralManager, willRestoreState dict: [String:Any]) {
        guard !repairRequired, !UserDefaults.standard.bool(forKey:"manualDisconnect") else { return }
        wantsConnection = true
        do { material = try PeerStore.load() } catch { state = .needs_user_action; detail = "Unlock iPhone before restoring trust"; return }
        guard material != nil else { return }
        if let restored = (dict[CBCentralManagerRestoredStatePeripheralsKey] as? [CBPeripheral])?.first {
            peripheral = restored; restored.delegate = self
            // Wait for poweredOn. It must not scan a second time during restoration.
            trace("restored peripheral")
        }
    }
    func centralManager(_ central: CBCentralManager, didDiscover device: CBPeripheral, advertisementData: [String:Any], rssi RSSI: NSNumber) {
        guard state == .discovering else { return }; manager.stopScan(); scanTask?.cancel(); peripheral = device; device.delegate = self; state = .connecting
        // These are explicit OS authorization probes, not evidence that ANCS was subscribed on Wear OS.
        trace(accessoryServices ? "accessories requested" : "sync only")
        central.connect(device, options: accessoryServices ? [CBConnectPeripheralOptionRequiresANCS:true] : nil)
        deadline(30, reason:"Connection timed out")
    }
    func centralManager(_ central: CBCentralManager, didConnect device: CBPeripheral) {
        guard peripheral === device, manager.state == .poweredOn else { return }
        discover(device)
    }
    private func discover(_ device: CBPeripheral) {
        guard wantsConnection, setup == .idle else { return }
        setup = .services
        if state != .connecting { state = .connecting }
        device.delegate = self; ancsAuthorized = device.ancsAuthorized
        device.discoverServices([Self.service]); deadline(30,reason:"Service discovery or handshake timed out")
    }
    func centralManager(_ central: CBCentralManager, didUpdateANCSAuthorizationFor device: CBPeripheral) { if peripheral === device { ancsAuthorized = device.ancsAuthorized } }
    func centralManager(_ central: CBCentralManager, didFailToConnect device: CBPeripheral, error: Error?) {
        guard peripheral === device else { return }
        trace("connect error \((error as NSError?)?.code ?? 0)")
        reconnect()
    }
    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral device: CBPeripheral, error: Error?) {
        guard peripheral === device else { return }
        trace("disconnect \((error as NSError?)?.code ?? 0)")
        reconnect()
    }
    func peripheral(_ device: CBPeripheral, didDiscoverServices error: Error?) {
        guard peripheral === device, setup == .services else { return }
        guard error == nil, let service = device.services?.first(where:{ $0.uuid == Self.service }) else { retryLink(); return }
        serviceEvidence = (device.services ?? []).map { $0.uuid.uuidString }
        setup = .characteristics
        device.discoverCharacteristics([Self.info,Self.outgoing,Self.incoming],for:service)
    }
    func peripheral(_ device: CBPeripheral, didModifyServices invalidatedServices: [CBService]) {
        guard peripheral === device else { return }
        if invalidatedServices.contains(where:{ $0.uuid == Self.service }) { retryLink() }
    }
    func peripheral(_ device: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        guard peripheral === device, setup == .characteristics, service.uuid == Self.service else { return }
        input = service.characteristics?.first(where:{ $0.uuid == Self.outgoing }); output = service.characteristics?.first(where:{ $0.uuid == Self.incoming })
        guard error == nil, input != nil, output != nil, let info = service.characteristics?.first(where:{ $0.uuid == Self.info }) else { retryLink(); return }
        setup = .info
        device.readValue(for:info)
    }
    func peripheral(_ device: CBPeripheral, didUpdateNotificationStateFor characteristic: CBCharacteristic, error: Error?) {
        guard peripheral === device, characteristic === output else { return }
        guard error == nil, let material else { retryLink(); return }
        switch setup.notificationChanged(enabled: characteristic.isNotifying) {
        case .enable: device.setNotifyValue(true, for:characteristic); return
        case .ignore: return
        case .failed: retryLink(); return
        case .handshake: break
        }
        do {
            if let expiry = pendingExpiry, expiry < Date() { throw AnnexError.failure("QR expired") }
            state = .authenticating; authenticator = try PeerAuthenticator(initiator:true,material:material)
            try enqueue(number:0,body:authenticator!.call(0))
            deadline(pendingExpiry == nil ? 30 : 120,reason:"Confirm pairing on the watch or scan a fresh QR")
        } catch { fail("Authentication could not start") }
    }
    func peripheral(_ device: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?) {
        guard peripheral === device else { return }
        if characteristic.uuid == Self.info {
            guard setup == .info, let output else { return }
            guard error == nil, let data = characteristic.value else { retryLink(); return }
            guard let info = try? JSONSerialization.jsonObject(with:data) as? [String:Any], info["protocolVersion"] as? Int == 1 else { fail("Incompatible protocol version"); return }
            let enable = setup.afterInfo(alreadySubscribed: output.isNotifying)
            trace(enable ? "subscribing" : "refreshing subscription")
            device.setNotifyValue(enable, for:output)
            return
        }
        guard setup == .started, characteristic === output else { return }
        guard error == nil, let data = characteristic.value else { retryLink(); return }
        do {
            guard let record = try assembler.push(data,now:ProcessInfo.processInfo.systemUptime) else { return }
            guard receiveQueue.count < 8 else { throw AnnexError.failure("Backpressure exceeded") }
            receiveQueue.append(record); processNext()
        } catch { fail("Invalid or interrupted Bluetooth record") }
    }
    private func processNext() {
        guard !receiving, !receiveQueue.isEmpty else { return }; receiving = true
        let record = receiveQueue.removeFirst()
        Task {
            do { try await receive(number:record.0,body:record.1) }
            catch { fail("Authentication, validation or local commit failed; watch retains pending data") }
            receiving = false; processNext()
        }
    }
    private func receive(number: UInt16,body: Data) async throws {
        guard let authenticator else { throw AnnexError.failure("No authenticated session") }
        if !handshaken {
            _ = try authenticator.call(1,input:body); handshaken = true
            try send(type:"SESSION_READY",payload:["deviceId":phoneId, "name":DeviceLabels.localPhone, "accessoryServices":accessoryServices]); return
        }
        var input = Data([UInt8(truncatingIfNeeded:number),UInt8(truncatingIfNeeded:number >> 8)]); input.append(body)
        let decoded = try authenticator.call(3,input:input)
        guard let envelope = try JSONSerialization.jsonObject(with:decoded) as? [String:Any], let type = envelope["type"] as? String, let payload = envelope["payload"] as? [String:Any] else { throw AnnexError.failure("Invalid envelope") }
        switch type {
        case "SESSION_READY":
            guard let id = payload["deviceId"] as? String else { throw AnnexError.failure("Missing device identity") }
            let newPairing = pendingExpiry != nil
            if !newPairing, let saved = UserDefaults.standard.string(forKey:"peerDeviceId"), saved != id { throw AnnexError.failure("Watch installation changed; scan a new pairing QR") }
            if pendingExpiry != nil { guard let material,pendingExpiry! >= Date() else { throw AnnexError.failure("Pairing expired") }; try PeerStore.save(material); pendingExpiry = nil }
            repairRequired = false
            UserDefaults.standard.set(false,forKey:"manualDisconnect")
            reconnectPolicy.authenticated(at: ProcessInfo.processInfo.systemUptime)
            watchModel = DeviceLabels.watch(payload["name"] as? String)
            UserDefaults.standard.set(watchModel, forKey:"pairedWatchModel")
            peerDeviceId = id; UserDefaults.standard.set(id,forKey:"peerDeviceId"); state = .ready; deadlineTask?.cancel(); detail = "Connected"
            if !accessoryServices {
                detail = "Sync connected. Notifications and music are paused."
            }
            try send(type:"RESUME_QUERY",payload:[:])
            try send(type:"CLOCK_ESTIMATE",payload:["phoneUtc":WireDate.string(Date())])
            onCommitted?()
        case "HEALTH_BATCH":
            guard state == .ready, let peerDeviceId else { throw AnnexError.failure("Session not ready") }
            let data = try JSONSerialization.data(withJSONObject:payload,options:[.sortedKeys])
            beginTransfer()
            defer { committing -= 1; finishIfIdle() }
            let items = try await ingestor.ingest(data,expectedDevice:peerDeviceId)
            // A disconnect during commit preserves the receipt, but must never ACK into a different session.
            guard self.authenticator === authenticator, state == .ready else { return }
            let object = try JSONSerialization.jsonObject(with:JSONEncoder().encode(items))
            try send(type:"DURABLE_ACK",payload:["items":object]); lastSync = Date(); trace(UIApplication.shared.applicationState == .background ? "background health batch processed" : "health batch processed"); onCommitted?()
        case "CAPABILITIES":
            guard state == .ready, let peerDeviceId,payload["deviceId"] as? String == peerDeviceId,
                  let features = payload["features"] as? [[String:Any]] else { throw AnnexError.failure("Invalid capability source") }
            if accessoryServices, let report = payload["accessory"] as? [String:Any],
               let bytes = try? JSONSerialization.data(withJSONObject: report),
               let status = try? JSONDecoder().decode(WatchAccessoryStatus.self, from: bytes) {
                watchAccessory = status
                trace("watch notifications=\(status.notifications.rawValue) music=\(status.music.rawValue) alerts=\(status.alertsEnabled)")
            }
            // Session-only status never replaces a saved health capability snapshot.
            guard !features.isEmpty else { return }
            let data = try JSONSerialization.data(withJSONObject:features)
            try await ingestor.capabilities(JSONDecoder().decode([FeatureStatus].self,from:data),device:peerDeviceId)
            onCommitted?()
        case "SETTINGS_PATCH":
            guard let status = payload["status"] as? String,["applied","applied_capture_paused"].contains(status) else { throw AnnexError.failure("Invalid settings response") }
            trace("settings \(status)")
            watchSettingsStatus = status == "applied" ? "Saved on watch" : "Saved; capture needs attention on watch"
        case "ERROR": detail = "Watch reported a sync error"
        default: break
        }
    }
    func watchSettings(retentionDays: Int, budgetMiB: Int, quietEnabled: Bool) throws {
        guard state == .ready,(1...365).contains(retentionDays),(50...500).contains(budgetMiB) else { throw AnnexError.failure("Connect the watch and choose valid storage limits") }
        try send(type:"SETTINGS_PATCH",payload:["requestId":UUID().uuidString,"retentionDays":retentionDays,"budgetMiB":budgetMiB,"quietEnabled":quietEnabled])
        watchSettingsStatus = "Waiting for watch confirmation"
    }
    func sendBiaProfile(heightCm: Double,weightKg: Double,age: Int,sexCode: Int) throws {
        guard state == .ready,heightCm.isFinite,weightKg.isFinite,(20...300).contains(heightCm),(2...500).contains(weightKg),(0...200).contains(age),(0...1).contains(sexCode) else { throw AnnexError.failure("Connect the watch and enter all profile values within Samsung SDK bounds") }
        try send(type:"PROFILE_SUMMARY",payload:["kind":"bia_profile","profileId":UUID().uuidString,"observedAtUtc":WireDate.string(Date()),"heightCm":heightCm,"weightKg":weightKg,"age":age,"sexCode":sexCode])
    }
    func revokeBiaProfile() throws {
        guard state == .ready else { throw AnnexError.failure("Connect the watch first") }
        try send(type:"PROFILE_SUMMARY",payload:["kind":"revoke_bia_profile"])
    }
    func sendSummary(_ summary: PhoneHealthSummary) throws {
        guard state == .ready else { throw AnnexError.failure("Connect the watch first") }
        guard let payload = try JSONSerialization.jsonObject(with:JSONEncoder().encode(summary)) as? [String:Any] else { throw AnnexError.failure("Invalid summary") }
        try send(type:"PROFILE_SUMMARY",payload:payload)
    }
    func revokeSummary() throws { if state == .ready { try send(type:"PROFILE_SUMMARY",payload:["kind":"revoke_health_summary"]) } }
    func exportStatus(_ jobs: [ExportJob]) throws {
        guard state == .ready, let peerDeviceId else { return }
        for job in jobs.prefix(100) where job.record.sourceDeviceId == peerDeviceId {
            let key = job.record.id, value = "\(job.record.revision):\(job.state)"
            if sentStatuses[key] != value {
                if pendingStatuses.count >= 1000 && pendingStatuses[key] == nil { continue }
                pendingStatuses[key] = ["sourceDeviceId":job.record.sourceDeviceId,"recordId":job.record.recordId,"revision":job.record.revision,"state":job.state]
            }
        }
        try sendNextStatus()
    }
    private func sendNextStatus() throws {
        // Only seal low-priority status traffic when no control/ACK record is queued. Never reorder encrypted nonces.
        guard state == .ready,!writing,frames.isEmpty,!pendingStatuses.isEmpty else { return }
        let keys = pendingStatuses.keys.sorted().prefix(20), items = keys.compactMap { pendingStatuses[$0] }
        try send(type:"EXPORT_STATUS",payload:["items":items])
        for key in keys {
            if let item = pendingStatuses.removeValue(forKey:key),let revision = item["revision"] as? Int,let state = item["state"] as? String { sentStatuses[key] = "\(revision):\(state)" }
        }
        if sentStatuses.count > 1000 { sentStatuses.removeAll() }
    }
    private func send(type: String,payload: [String:Any]) throws {
        let bytes = try JSONSerialization.data(withJSONObject:["type":type,"payload":payload],options:[.sortedKeys])
        guard let authenticator else { throw AnnexError.failure("No session") }
        let body = try authenticator.call(2,input:bytes); try enqueue(number:tx,body:body); tx &+= 1
    }
    private func enqueue(number: UInt16,body: Data) throws {
        guard let peripheral,input != nil else { throw AnnexError.failure("Not connected") }
        // The watch rejects prepared writes. Cap acknowledged writes at one ATT packet.
        let packetLimit = min(512, peripheral.maximumWriteValueLength(for:.withResponse),
                              peripheral.maximumWriteValueLength(for:.withoutResponse))
        let fragments = try Framing.split(number:number,body:body,attBytes:packetLimit)
        guard frames.count + fragments.count <= 2048 else { throw AnnexError.failure("Write queue full") }
        frames.append(contentsOf:fragments); writeNext()
    }
    private func writeNext() {
        guard !writing, !frames.isEmpty, let peripheral,let input else { return }; writing = true
        peripheral.writeValue(frames.removeFirst(),for:input,type:.withResponse)
    }
    func peripheral(_ device: CBPeripheral, didWriteValueFor characteristic: CBCharacteristic, error: Error?) {
        guard peripheral === device, characteristic === input, writing else { return }; writing = false
        if error != nil { retryLink() }
        else {
            writeNext()
            finishIfIdle()
            do { try sendNextStatus() } catch { fail("Export status transfer interrupted; reconnect with fresh session keys") }
        }
    }
    private func deadline(_ seconds: UInt64,reason: String) {
        deadlineTask?.cancel(); deadlineTask = Task { try? await Task.sleep(nanoseconds:seconds*1_000_000_000); guard !Task.isCancelled else { return }; if pendingExpiry == nil { retryLink() } else { fail(reason) } }
    }
    private func retryLink() {
        guard pendingExpiry == nil, wantsConnection else { fail("Pairing interrupted. Scan a fresh QR."); return }
        let device = peripheral
        reconnect()
        if let device { manager.cancelPeripheralConnection(device) }
    }
    private var transfer: UIBackgroundTaskIdentifier = .invalid
    private var committing = 0
    private func beginTransfer() {
        committing += 1
        guard transfer == .invalid else { return }
        transfer = UIApplication.shared.beginBackgroundTask(withName:"Save watch readings") { [weak self] in
            self?.endTransfer()
        }
    }
    private func endTransfer() {
        guard transfer != .invalid else { return }
        UIApplication.shared.endBackgroundTask(transfer)
        transfer = .invalid
    }
    private func finishIfIdle() {
        if committing == 0 && !writing && frames.isEmpty { endTransfer() }
    }
    func prepareForSuspension() {
        // A Swift retry timer cannot wake a suspended app. Leave a filtered scan with iOS.
        if state == .backoff && wantsConnection && pendingExpiry == nil { scan() }
    }
    private func reconnect() {
        peripheral?.delegate = nil
        peripheral = nil
        resetSession()
        retryTask?.cancel()
        guard wantsConnection, material != nil, state != .needs_user_action, manager.state == .poweredOn else { return }
        if pendingExpiry == nil && UIApplication.shared.applicationState == .background {
            scan()
            return
        }
        guard let seconds = reconnectPolicy.nextDelay(at: ProcessInfo.processInfo.systemUptime) else {
            if pendingExpiry == nil {
                state = .backoff
                detail = "Waiting for watch. Retrying automatically."
                retryTask = Task {
                    try? await Task.sleep(nanoseconds:60_000_000_000)
                    guard !Task.isCancelled, wantsConnection, state == .backoff else { return }
                    reconnectPolicy = ReconnectPolicy()
                    scan()
                }
                return
            }
            wantsConnection = false
            state = .needs_user_action
            detail = "Connection kept dropping. Check that the watch bridge is running, then tap Connect / retry. Pairing is saved."
            if pendingExpiry != nil { detail = "Pairing interrupted. Scan a new QR on the watch." }
            return
        }
        if accessoryServices && reconnectPolicy.shouldPauseAccessories {
            accessoryServices = false
            fallbackActive = true
            trace("retrying sync alone")
        }
        // Leave a scan with Core Bluetooth while the process may be suspended.
        if pendingExpiry == nil && seconds == 2 {
            scan()
            return
        }
        state = .backoff
        detail = "Connection lost. Retrying in \(Int(seconds)) seconds. Pending watch data is retained."
        retryTask = Task {
            try? await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000))
            guard !Task.isCancelled, wantsConnection, state == .backoff else { return }
            scan()
        }
    }
    private func resetSession() {
        endTransfer()
        setup = .idle
        watchAccessory = nil
        authenticator = nil; assembler = Reassembler(); input = nil; output = nil; handshaken = false; tx = 0
        frames.removeAll(); writing = false; receiveQueue.removeAll(); peerDeviceId = nil; ancsAuthorized = false; deadlineTask?.cancel()
        pendingStatuses.removeAll(); sentStatuses.removeAll(); watchSettingsStatus = "Connect to change watch settings"
    }
    private func fail(_ message: String) { state = .needs_user_action; detail = message; if let peripheral { manager.cancelPeripheralConnection(peripheral) }; resetSession() }
    func disconnect(manual: Bool = true) {
        if manual { UserDefaults.standard.set(true,forKey:"manualDisconnect") }
        reconnectPolicy = ReconnectPolicy()
        wantsConnection = false
        retryTask?.cancel(); scanTask?.cancel(); manager.stopScan(); state = .idle
        if let peripheral { manager.cancelPeripheralConnection(peripheral) }; peripheral = nil; resetSession(); detail = "Disconnected. History retained."
    }
    func unpair() { disconnect(); material = nil; pendingExpiry = nil; PeerStore.revoke(); watchModel = DeviceLabels.watch(nil); UserDefaults.standard.removeObject(forKey:"pairedWatchModel"); UserDefaults.standard.removeObject(forKey:"peerDeviceId"); detail = "Trust revoked. History retained." }
}
