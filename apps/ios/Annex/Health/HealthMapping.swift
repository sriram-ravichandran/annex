import Foundation

enum HealthMapping {
    static func measuredOnWatch(_ record: Measurement) -> Bool {
        record.origin == "measured" && ["wear_health_services", "samsung_sensor"].contains(record.sourceProvider)
    }
    static let exportableMetrics = ["steps","heart_rate","oxygen_saturation","body_fat_percentage","fat_free_mass","weight","height","sleep","workout","route","water_intake"]
    static var enabledMetrics: Set<String> { Set(UserDefaults.standard.stringArray(forKey:"enabledExportMetrics") ?? exportableMetrics) }
    struct Quantity { let identifier: String, unit: String; let value: Double }
    static func quantity(_ r: Measurement) -> Quantity? {
        guard !r.deleted, r.quality == "valid", r.workoutId == nil, let v = r.value, v.isFinite else { return nil }
        switch (r.metric,r.unit) {
        case ("steps","count"): return Quantity(identifier:"HKQuantityTypeIdentifierStepCount",unit:"count",value:v)
        case ("heart_rate","bpm"): return Quantity(identifier:"HKQuantityTypeIdentifierHeartRate",unit:"count/min",value:v)
        case ("oxygen_saturation","%") where (0...100).contains(v): return Quantity(identifier:"HKQuantityTypeIdentifierOxygenSaturation",unit:"%",value:v/100)
        case ("body_fat_percentage","%") where (0...100).contains(v): return Quantity(identifier:"HKQuantityTypeIdentifierBodyFatPercentage",unit:"%",value:v/100)
        case ("fat_free_mass","kg"): return Quantity(identifier:"HKQuantityTypeIdentifierLeanBodyMass",unit:"kg",value:v)
        case ("weight","kg") where r.origin == "entered": return Quantity(identifier:"HKQuantityTypeIdentifierBodyMass",unit:"kg",value:v)
        case ("height","m") where r.origin == "entered": return Quantity(identifier:"HKQuantityTypeIdentifierHeight",unit:"m",value:v)
        case ("water_intake","mL") where r.origin == "entered" && v > 0: return Quantity(identifier:"HKQuantityTypeIdentifierDietaryWater",unit:"mL",value:v)
        default: return nil
        }
    }
    static func workout(_ r: Measurement) -> (activity: String,duration: Double,distance: Double?)? {
        guard r.metric == "workout", r.sourceProvider == "wear_health_services",r.origin == "measured",r.quality == "valid",let details = r.details,
              let activity = details["activity"]?.string, ["walking","running","running_treadmill","cycling","cycling_stationary","mountain_biking","swimming_pool","swimming_open_water","hiking","rowing","rowing_machine","yoga","elliptical","strength_training"].contains(activity),
              let duration = details["activeDurationSeconds"]?.number,duration.isFinite,duration >= 0,
              let start = WireDate.parse(r.startUtc),let end = WireDate.parse(r.endUtc),duration <= end.timeIntervalSince(start) + 1 else { return nil }
        var distance: Double?
        if let reported = details["reportedTotals"],case .object(let totals) = reported,let meters = totals["distanceMeters"]?.number,meters.isFinite,meters >= 0 { distance = meters }
        return (activity,duration,distance)
    }
    static func supports(_ r: Measurement) -> Bool { quantity(r) != nil || workout(r) != nil || r.metric == "sleep" && r.origin == "entered" || r.metric == "route" && r.sourceProvider == "wear_health_services" && r.quality == "valid" && r.workoutId != nil }
    static func syncIdentifier(_ r: Measurement) -> String { "app.annex.\(r.sourceProvider).\(r.sourceDeviceId).\(r.recordId)" }
}
