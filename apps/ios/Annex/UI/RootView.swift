import SwiftUI
import Charts

private let accent = Color(red:0.72,green:0.94,blue:0.42)
private let surface = Color(red:0.10,green:0.12,blue:0.11)
struct RootView: View {
    @ObservedObject var model: AppModel
    var body: some View {
        Group {
            if let transport = model.transport {
                TabView {
                    NavigationStack { HomeView(model:model,transport:transport) }.tabItem { Label("Overview",systemImage:"circle.hexagongrid") }
                    NavigationStack { HistoryView(model:model) }.tabItem { Label("Health",systemImage:"waveform.path.ecg") }
                    NavigationStack { SetupView(model:model,transport:transport) }.tabItem { Label("Connect",systemImage:"antenna.radiowaves.left.and.right") }
                    NavigationStack { SettingsView(model:model,transport:transport) }.tabItem { Label("Settings",systemImage:"slider.horizontal.3") }
                }.tint(accent)
            } else {
                VStack(spacing:20) { Text("ANNEX").font(.largeTitle.weight(.semibold)); Text(model.error ?? "Opening protected local history…").foregroundStyle(.secondary); Button("Try again") { Task { await model.open() } } }.padding()
            }
        }.alert("Annex",isPresented:Binding(get:{ model.error != nil },set:{ if !$0 { model.error = nil } })) { Button("OK") { model.error = nil } } message: { Text(model.error ?? "") }
    }
}
private struct HomeView: View {
    @ObservedObject var model: AppModel
    @ObservedObject var transport: TransportSession
    var body: some View {
        ScrollView {
            VStack(alignment:.leading,spacing:24) {
                HStack(spacing: 9) {
                    Image("AnnexMark").renderingMode(.original).resizable().scaledToFit()
                        .frame(width: 26, height: 26).accessibilityHidden(true)
                    Text("ANNEX").font(.system(size:17,weight:.bold,design:.monospaced)).tracking(4)
                    Spacer()
                }
                VStack(alignment:.leading,spacing:14) {
                    HStack { Image(systemName:"applewatch").font(.title); Text(transport.watchModel).font(.headline).lineLimit(1).minimumScaleFactor(0.75); Spacer(); Circle().fill(transport.state == .ready ? accent : .orange).frame(width:9,height:9) }
                    Text(transport.detail).font(.subheadline).foregroundStyle(.secondary)
                    Divider()
                    StatusLine(title:"Health transport",detail:transport.state.rawValue.replacingOccurrences(of:"_",with:" "),active:transport.state == .ready)
                    StatusLine(title:"Notification sharing",detail:transport.notificationLabel,active:transport.watchAccessory?.notifications == .received && transport.watchAccessory?.alertsEnabled == true)
                    StatusLine(title:"Music control",detail:transport.musicLabel,active:transport.watchAccessory?.music == .received)
                    StatusLine(title:"Apple Health",detail:model.healthAvailable ? "\(model.exports.filter { $0.state == "exported" }.count) exported · see Health for status" : "Local History configuration",active:model.healthAvailable)
                }.card()
                HStack { Text("TODAY").font(.caption.weight(.semibold)).tracking(2).foregroundStyle(.secondary); Spacer() }
                if model.metrics.isEmpty {
                    EmptyState(symbol:"waveform.path.ecg",title:"Ready for your first reading",message:"On the watch, open Health → Start tracking.")
                } else {
                    LazyVGrid(columns:[GridItem(.flexible()),GridItem(.flexible())],spacing:12) {
                        ForEach(model.metrics.filter { $0.order < 5 || $0.value != nil }.prefix(6)) { metric in
                            NavigationLink { MetricHistory(model:model,day:model.today,metric:metric) } label: {
                                MetricCard(metric:metric)
                            }.buttonStyle(.plain)
                        }
                    }
                }
            }.padding(22)
        }.background(Color.black).toolbar(.hidden,for:.navigationBar).refreshable { await model.foreground() }
    }
}
private struct StatusLine: View {
    let title: String,detail: String; let active: Bool
    var body: some View { HStack(alignment:.top) { Text(title).font(.subheadline); Spacer(); Text(detail).font(.caption).foregroundStyle(active ? accent : .secondary).multilineTextAlignment(.trailing).frame(maxWidth:180,alignment:.trailing) } }
}
private struct ReadingCard: View {
    let record: Measurement
    var body: some View {
        VStack(alignment:.leading,spacing:8) { Text(record.label).font(.caption).foregroundStyle(.secondary); HStack(alignment:.firstTextBaseline,spacing:4) { Text(record.displayValue).font(.system(size:28,weight:.medium,design:.rounded)); Text(record.unit == "structured" ? "" : record.unit).font(.caption).foregroundStyle(accent) }; Text(record.date?.formatted(date:.abbreviated,time:.shortened) ?? record.endUtc).font(.caption2).foregroundStyle(.secondary); Text(record.origin.capitalized).font(.caption2).foregroundStyle(accent) }.frame(maxWidth:.infinity,alignment:.leading).card()
    }
}
private struct MetricValue: View {
    let metric: DailyMetric
    var body: some View {
        HStack(alignment:.firstTextBaseline,spacing:4) {
            Text(metric.display).font(.system(.title3,design:.rounded).weight(.semibold)).monospacedDigit()
            if !metric.unit.isEmpty { Text(metric.unit).font(.caption).foregroundStyle(.secondary) }
        }.lineLimit(1).minimumScaleFactor(0.65)
    }
}
private struct MetricCard: View {
    let metric: DailyMetric
    var body: some View {
        VStack(alignment:.leading,spacing:10) {
            Label(metric.label,systemImage:metric.symbol).font(.subheadline.weight(.medium))
                .foregroundStyle(metric.id == "heart_rate" ? Color.pink : accent)
            MetricValue(metric:metric)
            if let date = metric.record.date { Text(date,style:.time).font(.caption2).foregroundStyle(.secondary) }
        }.frame(maxWidth:.infinity,alignment:.leading).card()
    }
}
private struct HistoryView: View {
    @ObservedObject var model: AppModel
    @State private var search = ""
    @State private var entry = false
    @State private var selected: Date?
    @State private var past = [DailyMetric]()
    private var day: Date { selected ?? model.today }
    private var metrics: [DailyMetric] { selected == nil ? model.metrics : past }
    var body: some View {
        List {
            HStack {
                Button { move(-1) } label: { Image(systemName:"chevron.left") }.accessibilityLabel("Previous day")
                Spacer()
                DatePicker("Date",selection:Binding(get:{day},set:{ select($0) }),in:...Date.now,displayedComponents:.date).labelsHidden()
                Spacer()
                Button { move(1) } label: { Image(systemName:"chevron.right") }.disabled(selected == nil).accessibilityLabel("Next day")
            }.buttonStyle(.borderless).tint(accent)
            Section(selected == nil ? "Today" : day.formatted(date:.abbreviated,time:.omitted)) {
                let filtered = metrics.filter { search.isEmpty || $0.label.localizedCaseInsensitiveContains(search) }
                if filtered.isEmpty { Text(search.isEmpty ? "No readings for this day" : "No matching metrics").foregroundStyle(.secondary) }
                ForEach(filtered) { metric in
                    NavigationLink {
                        MetricHistory(model:model,day:day,metric:metric)
                    } label: {
                        HStack(spacing:12) {
                            Image(systemName:metric.symbol).foregroundStyle(metric.id == "heart_rate" ? Color.pink : accent).frame(width:24)
                            VStack(alignment:.leading,spacing:4) {
                                Text(metric.label)
                                if let date = metric.record.date { Text(date,style:.time).font(.caption).foregroundStyle(.secondary) }
                            }
                            Spacer()
                            MetricValue(metric:metric)
                        }.padding(.vertical,5)
                    }
                }
            }
        }.navigationTitle("Health").searchable(text:$search,prompt:"Find a metric")
        .toolbar { Button("Add entry",systemImage:"plus") { entry = true }.tint(accent) }
        .refreshable { await model.foreground() }
        .task(id: selected) { await loadPast() }
        .onChange(of:model.updated) { _,_ in Task { await loadPast() } }
        .sheet(isPresented:$entry) { ManualEntryView(model:model) }
    }
    private func move(_ offset:Int) {
        if let date = Calendar.current.date(byAdding:.day,value:offset,to:day) { select(date) }
    }
    private func select(_ date:Date) {
        past = []
        selected = Calendar.current.isDateInToday(date) ? nil : Calendar.current.startOfDay(for:date)
    }
    private func loadPast() async {
        guard let selected else { return }
        do {
            let values = try await model.repository?.daily(selected) ?? []
            if self.selected == selected { past = values }
        } catch { model.error = error.localizedDescription }
    }
}
private struct MetricHistory: View {
    @ObservedObject var model: AppModel
    let day: Date
    let metric: DailyMetric
    @State private var rows = [Measurement]()
    @State private var limit = 50
    var body: some View {
        List {
            if metric.id == "heart_rate", let low = metric.low, let high = metric.high {
                Section("Daily range") {
                    Text("\(Int(low.rounded())) – \(Int(high.rounded())) bpm").font(.title2)
                    Chart(rows) { record in
                        if let date = record.date, let value = record.value {
                            PointMark(x:.value("Time",date),y:.value("bpm",value)).foregroundStyle(accent)
                        }
                    }.frame(height:150).accessibilityLabel("Displayed heart rate samples")
                }
            }
            Section("Readings · \(metric.count)") {
                ForEach(rows) { r in
                    NavigationLink { RecordDetail(model:model,record:r,job:model.exports.first { $0.record.id == r.id }) } label: {
                        VStack(alignment:.leading) {
                            if let date = r.date { Text(date.formatted(date:.omitted,time:.standard)) }
                            Text(r.metric.hasSuffix("_daily") || r.metric == "calories_daily_total" ? "Daily total" : r.origin.capitalized)
                                .font(.caption).foregroundStyle(.secondary)
                        }
                        Spacer()
                        Text(r.displayValue).foregroundStyle(accent)
                    }
                }
                if rows.count < metric.count { Button("Show more") { limit += 50 } }
            }
        }.navigationTitle(metric.label).navigationBarTitleDisplayMode(.inline)
        .task(id:"\(limit)-\(model.updated)-\(day)") {
            do {
                let values = try await model.repository?.samples(day:day,metric:metric.id,limit:limit) ?? []
                if !Task.isCancelled { rows = values }
            } catch { model.error = error.localizedDescription }
        }
    }
}
private struct RecordDetail: View {
    @ObservedObject var model: AppModel
    let record: Measurement; let job: ExportJob?
    @State private var deletingHealth = false
    @State private var rawFile: URL?
    var body: some View {
        List {
            Section { ReadingCard(record:record) }
            Section("Provenance") { LabeledContent("Provider",value:record.sourceProvider); LabeledContent("Origin",value:record.origin); LabeledContent("Quality",value:record.quality); LabeledContent("Unit",value:record.unit); LabeledContent("Started",value:record.startUtc); LabeledContent("Ended",value:record.endUtc); LabeledContent("Timezone",value:record.timezoneId); LabeledContent("Revision",value:String(record.revision)); LabeledContent("Clock uncertainty",value:"\(record.timestampUncertaintyMs) ms") }
            Section("Apple Health") { Text(job?.state.replacingOccurrences(of:"_",with:" ") ?? "Local only"); if let reason = job?.reason { Text(reason).font(.caption).foregroundStyle(.secondary) }; if model.healthAvailable && HealthMapping.supports(record) { Button("Re-export this reading") { Task { await model.reExport(record) } } } }
            if model.healthAvailable && HealthMapping.supports(record) { Section { Button("Remove this Annex export from Apple Health",role:.destructive) { deletingHealth = true } } }
            if record.metric.hasPrefix("raw_"),record.details?["kind"]?.string == "manifest" {
                Section("Raw session") {
                    Text("Every chunk and the complete recording checksum must match before sharing. Raw ECG stays local and has no clinical interpretation.").font(.caption)
                    Button("Prepare verified raw JSONL export") { Task { rawFile = await model.rawExport(record) } }
                    if let rawFile { ShareLink(item:rawFile) { Label("Share raw recording",systemImage:"square.and.arrow.up") } }
                }
            }
            if let details = record.details,let data = try? JSONEncoder().encode(details) { Section("Original structured data") { Text(String(decoding:data,as:UTF8.self)).font(.system(.caption,design:.monospaced)).textSelection(.enabled) } }
        }.navigationTitle(record.label).navigationBarTitleDisplayMode(.inline)
            .confirmationDialog("Remove this reading's Annex exports from Apple Health? Local history is kept and automatic re-export is suppressed.",isPresented:$deletingHealth,titleVisibility:.visible) {
                Button("Remove from Apple Health",role:.destructive) { Task { await model.deleteHealthExport(record) } }
            }
    }
}
private struct SetupView: View {
    @ObservedObject var model: AppModel; @ObservedObject var transport: TransportSession
    @State private var scanning = false
    var body: some View {
        List {
            Section { Text("Connect once. Keep it local.").font(.title2.weight(.semibold)); Text("On the watch, open Link under More. Start the bridge and select Pair iPhone.").foregroundStyle(.secondary) }
            Section("1 · Establish trust") { Button("Scan watch QR",systemImage:"qrcode.viewfinder") { scanning = true }; Text("Confirm on the watch after scanning. The QR secret expires after two minutes and is never advertised over Bluetooth.").font(.caption).foregroundStyle(.secondary) }
            Section("2 · Connect and authorize") {
                Button("Connect / retry",systemImage:"antenna.radiowaves.left.and.right") { transport.resume() }
                LabeledContent("Transport", value: transport.state.rawValue.replacingOccurrences(of:"_",with:" "))
                Text(transport.detail).font(.caption)
                Toggle("Notifications and music", isOn: Binding(
                    get: { transport.accessoryServices }, set: { transport.setAccessories($0) }
                )).tint(accent)
                if transport.fallbackActive {
                    Text("Two connections dropped. Annex is trying sync alone. Turn this on to retry notifications and music.").font(.caption)
                } else if transport.accessoryServices {
                    LabeledContent("Notification sharing", value:transport.notificationLabel)
                    LabeledContent("Music control", value:transport.musicLabel)
                    if let report = transport.watchAccessory {
                        LabeledContent("Watch alerts", value:report.alertsEnabled ? "Enabled" : "Off")
                        if !report.alertsEnabled {
                            Text("On the watch, open Annex → More → Settings → Permissions → Notifications. Check the iPhone notifications channel in watch settings too.").font(.caption)
                        } else if report.notifications == .subscribed {
                            Text("The watch is subscribed. Waiting for a notification to confirm delivery.").font(.caption)
                        }
                    }
                } else {
                    Text("Your watch can sync readings without connecting to notification and music services.").font(.caption)
                }
            }
            Section("3 · Check the watch") { Text("Enable activity capture and the permissions you want. Send a real iPhone notification and test a music command on the watch. Authorization alone does not prove delivery.").font(.subheadline) }
            Section("4 · Apple Health (optional)") { Button("Choose Apple Health permissions") { Task { await model.enableHealth() } }; Text(model.healthAvailable ? "Per-type permission and export results remain separate from Bluetooth ingestion." : "This configuration stores local history. HealthKit export needs the AnnexHealth build and appropriate signing capability.").font(.caption).foregroundStyle(.secondary) }
        }.navigationTitle("Connect").sheet(isPresented:$scanning) { QRScanner { result in scanning = false; do { try transport.pair(qr:result) } catch { model.error = error.localizedDescription } } }
    }
}
private struct SettingsView: View {
    @ObservedObject var model: AppModel; @ObservedObject var transport: TransportSession
    @AppStorage("healthExportEnabled") private var enabled = false
    @AppStorage("reverseSummaryEnabled") private var summaries = false
    @State private var export: URL?
    @State private var deleting = false
    @State private var watchRetention = 30
    @State private var watchBudget = 100
    @State private var watchQuiet = false
    var body: some View {
        List {
            Section("Apple Health") { Toggle("Export enabled types",isOn:$enabled).disabled(!model.healthAvailable); Button("Review permissions") { Task { await model.enableHealth() } }; Button("Retry exports") { Task { await model.foreground() } } }
            Section("Types to export") { ForEach(HealthMapping.exportableMetrics,id:\.self) { metric in Toggle(metric.replacingOccurrences(of:"_",with:" ").capitalized,isOn:Binding(get:{ model.exportMetricEnabled(metric) },set:{ model.setExportMetric(metric,enabled:$0) })).disabled(!model.healthAvailable) } }
            Section("Watch settings") {
                Picker("Acknowledged history",selection:$watchRetention) { Text("7 days").tag(7); Text("30 days").tag(30); Text("90 days").tag(90) }
                Picker("Watch storage",selection:$watchBudget) { Text("50 MiB").tag(50); Text("100 MiB").tag(100); Text("200 MiB").tag(200) }
                Toggle("Quiet hours 22:00–07:00",isOn:$watchQuiet)
                Button("Save on watch") { model.saveWatchSettings(retentionDays:watchRetention,budgetMiB:watchBudget,quietEnabled:watchQuiet) }.disabled(transport.state != .ready)
                Text(transport.watchSettingsStatus).font(.caption).foregroundStyle(.secondary)
            }
            Section("Your data") { Button("Export local health history",systemImage:"square.and.arrow.up") { Task { export = await model.healthExport() } }; Button("Export redacted diagnostics",systemImage:"doc.text") { export = model.diagnosticsExport() }; if let export { ShareLink(item:export) { Label("Share export file",systemImage:"square.and.arrow.up") } }; Button("Delete local history",role:.destructive) { deleting = true } }
            Section("Connection") { Button("Disconnect") { transport.disconnect() }; Button("Unpair watch",role:.destructive) { transport.unpair() }; Text("Unpairing revokes app trust and keeps health history. OS Bluetooth bonding and notification sharing are managed separately in iPhone Settings.").font(.caption).foregroundStyle(.secondary) }
            Section("Body composition") { NavigationLink("Send current BIA inputs") { BiaProfileView(model:model,transport:transport) } }
            Section("Apple Health summaries on watch") {
                Toggle("Allow selected summary reads",isOn:$summaries).disabled(!model.healthAvailable).onChange(of:summaries) { _, value in if !value { try? transport.revokeSummary() } }
                Button("Authorize and refresh latest weight, height and heart rate") { Task { await model.sendHealthSummary() } }.disabled(!summaries || transport.state != .ready)
                Text("Explicit refresh only. The watch labels the source and time, keeps the summary in memory for 30 minutes, and discards it on disconnect. Nothing is inserted into Samsung Health. Empty reads do not imply zero values or denied permission.").font(.caption).foregroundStyle(.secondary)
            }
            Section { NavigationLink("Capabilities and limitations") { CapabilityView(model:model) }; LabeledContent("Version",value:Bundle.main.object(forInfoDictionaryKey:"CFBundleShortVersionString") as? String ?? "unknown"); Text("Annex has no account, server, telemetry or internet transport. Apple Health and system cloud-sync settings remain under your control.").font(.caption).foregroundStyle(.secondary) }
        }.navigationTitle("Settings").confirmationDialog("Delete Annex history on this iPhone? Apple Health records are preserved. Pending watch data and receipts are preserved.",isPresented:$deleting,titleVisibility:.visible) { Button("Delete local history",role:.destructive) { Task { await model.deleteHistory() } } }
    }
}
private struct BiaProfileView: View {
    @ObservedObject var model: AppModel; @ObservedObject var transport: TransportSession
    @State private var height = ""
    @State private var weight = ""
    @State private var age = ""
    @State private var sex = -1
    @State private var sent = false
    var body: some View {
        Form {
            Section("Explicit inputs for Samsung BIA") {
                TextField("Height in cm",text:$height).keyboardType(.decimalPad)
                TextField("Weight in kg",text:$weight).keyboardType(.decimalPad)
                TextField("Age in years",text:$age).keyboardType(.numberPad)
                Picker("Samsung sex input",selection:$sex) { Text("Choose").tag(-1); Text("Female (SDK code 0)").tag(0); Text("Male (SDK code 1)").tag(1) }
            }
            Section {
                Text("The Samsung SDK requires these inputs. They are entered values; the watch does not measure your weight. Inputs expire after 15 minutes and are discarded on disconnect. Start BIA explicitly on the watch after reviewing the values.").font(.caption)
                Button("Send inputs to watch") {
                    guard let h = Double(height),let w = Double(weight),let a = Int(age) else { model.error = "Enter height, weight and age"; return }
                    do { try transport.sendBiaProfile(heightCm:h,weightKg:w,age:a,sexCode:sex); sent = true } catch { model.error = error.localizedDescription }
                }.disabled(transport.state != .ready)
                Button("Clear watch inputs") { do { try transport.revokeBiaProfile(); sent = false } catch { model.error = error.localizedDescription } }.disabled(transport.state != .ready)
                if sent { Text("Inputs sent. Review and start BIA on your watch.").foregroundStyle(.secondary) }
            }
        }.navigationTitle("BIA inputs")
    }
}
private struct CapabilityView: View {
    @ObservedObject var model: AppModel
    var body: some View {
        List {
            Section { Text("Hardware validation is pending. “Not tested” does not mean “unsupported.”").font(.subheadline) }
            ForEach(model.capabilities) { f in Section(f.featureId.replacingOccurrences(of:"_",with:" ").capitalized) { Text(f.state.replacingOccurrences(of:"_",with:" ")).foregroundStyle(accent); Text(f.reason).font(.caption).foregroundStyle(.secondary) } }
        }.navigationTitle("Capabilities")
    }
}
private struct ManualEntryView: View {
    @ObservedObject var model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State private var metric = "weight"
    @State private var value = ""
    @State private var start = Date().addingTimeInterval(-8*3600)
    @State private var end = Date()
    var body: some View {
        NavigationStack { Form {
            Picker("Metric",selection:$metric) { Text("Weight (kg)").tag("weight"); Text("Height (m)").tag("height"); Text("Sleep interval").tag("sleep"); Text("Drinking water (mL)").tag("water_intake"); Text("Food energy (kcal, local)").tag("nutrition") }
            if metric == "sleep" { DatePicker("Sleep start",selection:$start); DatePicker("Sleep end",selection:$end) }
            else { TextField("Value in \(metric == "weight" ? "kg" : metric == "water_intake" ? "mL" : metric == "nutrition" ? "kcal" : "m")",text:$value).keyboardType(.decimalPad) }
            Text("Saved as a manual entry. No sleep stage or sensor measurement is inferred.").font(.caption).foregroundStyle(.secondary)
            Button("Save manual entry") { guard metric == "sleep" || Double(value) != nil else { model.error = "Enter a numeric value"; return }; Task { await model.manual(metric:metric,value:metric == "sleep" ? nil : Double(value),start:metric == "sleep" ? start : end,end:end); if model.error == nil { dismiss() } } }
        }.navigationTitle("Manual entry").toolbar { Button("Cancel") { dismiss() } } }
    }
}
private struct EmptyState: View {
    let symbol: String,title: String,message: String
    var body: some View { VStack(alignment:.leading,spacing:12) { Image(systemName:symbol).font(.title).foregroundStyle(accent); Text(title).font(.headline); Text(message).font(.subheadline).foregroundStyle(.secondary) }.frame(maxWidth:.infinity,alignment:.leading).card() }
}
private extension View { func card() -> some View { self.padding(18).background(surface,in:RoundedRectangle(cornerRadius:20)) } }
