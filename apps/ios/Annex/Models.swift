import Foundation

enum JSONValue: Codable, Equatable {
    case string(String), number(Double), bool(Bool), object([String: JSONValue]), array([JSONValue]), null
    init(from decoder: Decoder) throws {
        let c = try decoder.singleValueContainer()
        if c.decodeNil() { self = .null }
        else if let v = try? c.decode(Bool.self) { self = .bool(v) }
        else if let v = try? c.decode(String.self) { self = .string(v) }
        else if let v = try? c.decode(Double.self) { self = .number(v) }
        else if let v = try? c.decode([String: JSONValue].self) { self = .object(v) }
        else { self = .array(try c.decode([JSONValue].self)) }
    }
    func encode(to encoder: Encoder) throws {
        var c = encoder.singleValueContainer()
        switch self {
        case .string(let v): try c.encode(v)
        case .number(let v): try c.encode(v)
        case .bool(let v): try c.encode(v)
        case .object(let v): try c.encode(v)
        case .array(let v): try c.encode(v)
        case .null: try c.encodeNil()
        }
    }
    var string: String? { if case .string(let v) = self { return v }; return nil }
    var number: Double? { if case .number(let v) = self { return v }; return nil }
}
struct Measurement: Codable, Identifiable, Equatable {
    var schemaVersion = 1
    var recordId: String
    var revision: Int
    var sourceDeviceId: String
    var sourceProvider: String
    var metric: String
    var startUtc: String
    var endUtc: String
    var value: Double?
    var unit: String
    var quality: String
    var origin: String
    var timezoneId: String
    var sourceBootId: String
    var sourceMonotonicNanos: String?
    var workoutId: String?
    var algorithmVersion: String?
    var timestampUncertaintyMs = 0
    var deleted = false
    var details: [String: JSONValue]?
    var id: String { "\(sourceDeviceId)/\(recordId)" }
    var date: Date? { WireDate.parse(endUtc) }
    var label: String { metric.replacingOccurrences(of: "_", with: " ").capitalized }
    var displayValue: String { value.map { $0.formatted(.number.precision(.fractionLength(0...2))) } ?? "—" }
    func data() throws -> Data { let e = JSONEncoder(); e.outputFormatting = [.sortedKeys]; return try e.encode(self) }
}
enum WireDate {
    static func parse(_ text: String) -> Date? {
        let f = ISO8601DateFormatter(); f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return f.date(from: text) ?? ISO8601DateFormatter().date(from: text)
    }
    static func string(_ date: Date) -> String { let f = ISO8601DateFormatter(); f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]; return f.string(from: date) }
}
struct AckItem: Codable {
    let sourceDeviceId: String, recordId: String
    let revision: Int
    let status: String
    let reason: String?
}
struct ExportJob: Identifiable { let record: Measurement; let state: String; let reason: String?; var id: String { record.id } }
struct HealthDeletionRequest { let device: String, id: String, type: String, syncIdentifier: String }
struct PhoneSummaryValue: Codable { let metric: String; let value: Double; let unit: String, observedAtUtc: String, providerLabel: String }
struct PhoneHealthSummary: Codable { var kind = "apple_health_summary"; let createdAtUtc: String; let values: [PhoneSummaryValue] }
enum AnnexError: LocalizedError {
    case failure(String)
    var errorDescription: String? { switch self { case .failure(let message): return message } }
}
enum ConnectionState: String { case idle, discovering, connecting, authenticating, ready, backoff, needs_user_action, bluetooth_off, unsupported }
struct FeatureStatus: Codable, Identifiable {
    var featureId: String, state: String, reason: String
    var reportedSupported: Bool?
    var verifiedWorking = false
    var testedAt: String?
    var id: String { featureId }
}

struct DailyMetric: Identifiable, Equatable {
    let id: String
    let record: Measurement
    let count: Int
    let low, high, intervalTotal: Double?
    static let priorities = ["steps","heart_rate","distance","floors","calories_daily_total"]
    var order: Int { Self.priorities.firstIndex(of:id) ?? 5 }
    var label: String {
        switch id {
        case "calories_daily_total": return "Calories"
        case "heart_rate": return "Heart rate"
        default: return id.replacingOccurrences(of:"_",with:" ").capitalized
        }
    }
    var symbol: String {
        switch id {
        case "steps": return "figure.walk"
        case "heart_rate": return "heart.fill"
        case "distance": return "point.topleft.down.to.point.bottomright.curvepath"
        case "floors": return "stairs"
        case "calories_daily_total": return "flame.fill"
        default: return "waveform.path.ecg"
        }
    }
    var value: Double? {
        if ["steps","distance","floors"].contains(id), record.metric == id { return intervalTotal }
        return record.value
    }
    var display: String {
        guard let value else { return record.unit == "structured" ? count.formatted() : "—" }
        let scaled = id == "distance" && value >= 1000 ? value/1000 : value
        return scaled.formatted(.number.precision(.fractionLength(0...(id=="distance" ? 2 : 1))))
    }
    var unit: String {
        if id == "distance", (value ?? 0) >= 1000 { return "km" }
        if record.unit == "structured" { return count == 1 ? "record" : "records" }
        return record.unit == "count" ? "" : record.unit
    }
}
