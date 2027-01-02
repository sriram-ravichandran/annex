import SwiftUI

@MainActor final class AnnexDelegate: NSObject, UIApplicationDelegate {
    let model = AppModel()
    func application(_ application: UIApplication, didFinishLaunchingWithOptions options: [UIApplication.LaunchOptionsKey:Any]? = nil) -> Bool {
        // Restore Core Bluetooth even when iOS launches us without a visible scene.
        model.bootstrap()
        return true
    }
    func applicationProtectedDataDidBecomeAvailable(_ application: UIApplication) {
        model.bootstrap()
        model.transport?.resumeSavedLink()
    }
}

@main struct AnnexApp: App {
    @UIApplicationDelegateAdaptor(AnnexDelegate.self) private var delegate
    private var model: AppModel { delegate.model }
    @Environment(\.scenePhase) private var phase
    var body: some Scene {
        WindowGroup {
            RootView(model:model).preferredColorScheme(.dark)
                .task { await model.open() }
                // The watch pushes new records and drains its queue on reconnect.
                .onReceive(NotificationCenter.default.publisher(for: UIApplication.significantTimeChangeNotification)) { _ in
                    if phase == .active { Task { await model.refresh() } }
                }
                .onChange(of:phase) { _, value in if value == .background { model.transport?.prepareForSuspension() } else if value == .active { Task { await model.foreground() } } }
        }
    }
}
@MainActor final class AppModel: ObservableObject {
    @Published var transport: TransportSession?
    @Published var metrics = [DailyMetric]()
    @Published var today = Calendar.current.startOfDay(for:Date())
    @Published var updated = 0
    private var commitTask: Task<Void,Never>?
    @Published var exports: [ExportJob] = []
    @Published var error: String?
    @Published var healthAvailable = false
    @Published var capabilities: [FeatureStatus] = []
    private(set) var repository: MeasurementRepository?
    private var exporter: HealthKitExporter?
    func open() async {
        bootstrap()
        if let exporter { healthAvailable = await exporter.available }
        await refresh()
    }
    func bootstrap() {
        guard repository == nil else { return }
        do {
            let repository = try MeasurementRepository(); self.repository = repository
            let exporter = HealthKitExporter(repository:repository); self.exporter = exporter
            error = nil
            transport = TransportSession(ingestor:HealthIngestor(repository:repository))
            transport?.onCommitted = { [weak self] in self?.scheduleRefresh() }
            #if DEBUG
            transport?.startLinkTestIfRequested()
            #endif
            transport?.resumeSavedLink()
            if let url = Bundle.main.url(forResource:"capabilities",withExtension:"json"), let data = try? Data(contentsOf:url), let ledger = try? JSONDecoder().decode(CapabilityLedger.self,from:data) { capabilities = ledger.features }
        } catch { self.error = error.localizedDescription }
    }
    private func scheduleRefresh() {
        guard UIApplication.shared.applicationState == .active, commitTask == nil else { return }
        commitTask = Task { [weak self] in
            try? await Task.sleep(for:.seconds(1))
            self?.commitTask = nil
            await self?.foreground()
        }
    }
    func foreground() async {
        if repository == nil { await open() }
        transport?.resumeSavedLink()
        let exportEnabled = UserDefaults.standard.bool(forKey:"healthExportEnabled")
        if let exporter {
            // A deletion discovered during permitted execution is suppressed before new export retries.
            if exportEnabled { do { try await exporter.reconcileDeletions() } catch { /* Locked or unauthorized reads are deferred, never treated as empty history. */ } }
            await exporter.drain(exportsEnabled:exportEnabled)
        }
        await refresh()
    }
    func refresh() async {
        do {
            let day = Calendar.current.startOfDay(for: Date())
            let values = try await repository?.daily(day) ?? []
            today = day
            metrics = values
            updated &+= 1
            exports = try await repository?.jobs() ?? []
            if let device = transport?.peerDeviceId {
                let actual = try await repository?.capabilities(device:device) ?? []
                let ids = Set(actual.map { $0.featureId }); capabilities = actual + capabilities.filter { !ids.contains($0.featureId) }
            }
            if healthAvailable { try transport?.exportStatus(exports) }
        }
        catch { self.error = error.localizedDescription }
    }
    func saveWatchSettings(retentionDays: Int,budgetMiB: Int,quietEnabled: Bool) {
        do { try transport?.watchSettings(retentionDays:retentionDays,budgetMiB:budgetMiB,quietEnabled:quietEnabled) }
        catch { self.error = error.localizedDescription }
    }
    func sendHealthSummary() async {
        guard UserDefaults.standard.bool(forKey:"reverseSummaryEnabled"),let exporter,transport?.state == .ready else { error = "Enable summaries and connect the watch first"; return }
        do {
            let summary = try await exporter.authorizedSummary()
            guard UserDefaults.standard.bool(forKey:"reverseSummaryEnabled") else { return }
            try transport?.sendSummary(summary)
        } catch { self.error = error.localizedDescription }
    }
    func enableHealth() async {
        do { try await exporter?.authorize(); UserDefaults.standard.set(true,forKey:"healthExportEnabled"); await foreground() }
        catch { self.error = error.localizedDescription }
    }
    func healthExport() async -> URL? {
        do { return try await repository?.exportHealth() } catch { self.error = error.localizedDescription; return nil }
    }
    func rawExport(_ manifest: Measurement) async -> URL? {
        do { return try await repository?.exportRaw(manifest) } catch { self.error = error.localizedDescription; return nil }
    }
    func diagnosticsExport() -> URL? {
        let json: [String:Any] = ["product":"Annex","version":Bundle.main.object(forInfoDictionaryKey:"CFBundleShortVersionString") as? String ?? "unknown","os":UIDevice.current.systemVersion,"device":UIDevice.current.model,"timestamp":WireDate.string(Date()),"connection":transport?.state.rawValue ?? "idle","ancsAuthorized":transport?.ancsAuthorized ?? false,"services":transport?.serviceEvidence ?? [],"healthKitConfiguration":healthAvailable,"hardwareValidation":"not performed"]
        do {
            let url = FileManager.default.temporaryDirectory.appendingPathComponent("Annex-diagnostics.json")
            try JSONSerialization.data(withJSONObject:json,options:[.prettyPrinted,.sortedKeys]).write(to:url,options:[.atomic,.completeFileProtectionUntilFirstUserAuthentication]); return url
        } catch { self.error = "Diagnostics export failed"; return nil }
    }
    func deleteHistory() async {
        do { try await repository?.deleteLocalHistory(); await refresh() }
        catch { self.error = error.localizedDescription }
    }
    func deleteHealthExport(_ record: Measurement) async {
        do { try await exporter?.deleteExport(record); await refresh() }
        catch { self.error = error.localizedDescription }
    }
    func manual(metric: String,value: Double?,start: Date,end: Date) async {
        guard ["weight","height","sleep","water_intake","nutrition"].contains(metric),end >= start,value?.isFinite != false,
              metric == "sleep" || value.map({ $0 > 0 }) == true else { error = "Enter a positive finite value and valid interval"; return }
        let id = UserDefaults.standard.string(forKey:"installationId") ?? UUID().uuidString
        let structured = metric == "sleep" || metric == "nutrition"
        let details: [String:JSONValue]? = metric == "sleep" ? ["method":.string("manual"),"state":.string("asleep_unspecified")] : metric == "nutrition" ? ["method":.string("manual"),"dietaryEnergyKcal":.number(value!)] : nil
        let r = Measurement(recordId:UUID().uuidString,revision:1,sourceDeviceId:id,sourceProvider:"manual",metric:metric,startUtc:WireDate.string(start),endUtc:WireDate.string(end),value:structured ? nil : value,unit:structured ? "structured" : metric == "weight" ? "kg" : metric == "water_intake" ? "mL" : "m",quality:"valid",origin:"entered",timezoneId:TimeZone.current.identifier,sourceBootId:"manual",sourceMonotonicNanos:nil,details:details)
        do { try PeerAuthenticator.validate(r.data()); _ = try await repository?.ingest([r]); await foreground() }
        catch { self.error = error.localizedDescription }
    }
    func reExport(_ record: Measurement) async {
        do {
            try? await exporter?.reconcileDeletions()
            try await repository?.reExport(record)
            try await repository?.setting("export-retry.\(record.id).\(record.revision)",data:Data())
            await foreground()
        } catch { self.error = error.localizedDescription }
    }
    func exportMetricEnabled(_ metric: String) -> Bool { HealthMapping.enabledMetrics.contains(metric) }
    func setExportMetric(_ metric: String,enabled: Bool) {
        var chosen = HealthMapping.enabledMetrics
        if enabled { chosen.insert(metric) } else { chosen.remove(metric) }
        objectWillChange.send(); UserDefaults.standard.set(chosen.sorted(),forKey:"enabledExportMetrics")
        Task { do { try await repository?.retryPermissionJobs(); await foreground() } catch { self.error = error.localizedDescription } }
    }
}
private struct CapabilityLedger: Decodable { let features: [FeatureStatus] }
