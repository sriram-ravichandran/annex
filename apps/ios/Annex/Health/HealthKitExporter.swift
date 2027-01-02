import Foundation
#if HEALTHKIT_ENABLED
import HealthKit
import CoreLocation

actor HealthKitExporter {
    private let store = HKHealthStore()
    private let repository: MeasurementRepository
    private var draining = false
    private struct Retry: Codable { var attempts: Int; var next: Date }
    static let identifiers: [HKQuantityTypeIdentifier] = [.stepCount,.heartRate,.oxygenSaturation,.bodyFatPercentage,.leanBodyMass,.bodyMass,.height]
    init(repository: MeasurementRepository) { self.repository = repository }
    var available: Bool { HKHealthStore.isHealthDataAvailable() }
    func authorizedSummary() async throws -> PhoneHealthSummary {
        guard available else { throw AnnexError.failure("Apple Health unavailable") }
        let definitions: [(String,HKQuantityTypeIdentifier,HKUnit,String)] = [("weight",.bodyMass,.gramUnit(with:.kilo),"kg"),("height",.height,.meter(),"m"),("heart_rate",.heartRate,HKUnit.count().unitDivided(by:.minute()),"bpm")]
        let types = Set<HKObjectType>(definitions.compactMap { HKObjectType.quantityType(forIdentifier:$0.1) })
        try await store.requestAuthorization(toShare:[],read:types)
        var values: [PhoneSummaryValue] = []
        for(metric,identifier,unit,wireUnit) in definitions {
            guard let type = HKObjectType.quantityType(forIdentifier:identifier) else { continue }
            let result: [HKSample] = try await withCheckedThrowingContinuation { continuation in
                let q = HKSampleQuery(sampleType:type,predicate:nil,limit:1,sortDescriptors:[NSSortDescriptor(key:HKSampleSortIdentifierEndDate,ascending:false)]) { _,samples,error in
                    if let error { continuation.resume(throwing:error) } else { continuation.resume(returning:samples ?? []) }
                }; store.execute(q)
            }
            if let sample = result.first as? HKQuantitySample {
                let value = sample.quantity.doubleValue(for:unit)
                if value.isFinite { values.append(PhoneSummaryValue(metric:metric,value:value,unit:wireUnit,observedAtUtc:WireDate.string(sample.endDate),providerLabel:String(sample.sourceRevision.source.name.prefix(128)))) }
            }
        }
        return PhoneHealthSummary(createdAtUtc:WireDate.string(Date()),values:values)
    }
    func authorize() async throws {
        guard available else { throw AnnexError.failure("Apple Health unavailable on this device") }
        var types = Set<HKSampleType>()
        let chosen = HealthMapping.enabledMetrics
        for (metric,identifier) in zip(HealthMapping.exportableMetrics.prefix(7),Self.identifiers) where chosen.contains(metric) { if let type = HKObjectType.quantityType(forIdentifier:identifier) { types.insert(type) } }
        if chosen.contains("sleep") { types.insert(HKObjectType.categoryType(forIdentifier:.sleepAnalysis)!) }
        if chosen.contains("workout") { types.insert(HKObjectType.workoutType()) }
        if chosen.contains("route") { types.insert(HKSeriesType.workoutRoute()); types.insert(HKObjectType.workoutType()) }
        if chosen.contains("water_intake"),let water = HKObjectType.quantityType(forIdentifier:.dietaryWater) { types.insert(water) }
        guard !types.isEmpty else { throw AnnexError.failure("Choose at least one export type in Settings") }
        try await store.requestAuthorization(toShare:types,read:Set<HKObjectType>(types.map { $0 as HKObjectType }))
        try await repository.retryPermissionJobs()
    }
    func drain(exportsEnabled: Bool = true) async {
        guard !draining, available else { return }; draining = true; defer { draining = false }
        do {
            try await processDeletions()
            for job in exportsEnabled ? try await repository.jobs(limit:10000,pendingOnly:true) : [] {
                let r = job.record
                guard try await repository.mayExport(r) else { continue }
                guard HealthMapping.enabledMetrics.contains(r.metric) else { try await repository.exportState(r,"waiting_permission","Disabled in Annex export settings"); continue }
                let retryKey = "export-retry.\(r.id).\(r.revision)"
                let retryData = try await repository.setting(retryKey)
                let retry = retryData.flatMap { try? JSONDecoder().decode(Retry.self,from:$0) }
                if let retry, retry.next > Date() { continue }
                if r.metric == "route" {
                    do { try await exportRoute(job) }
                    catch { try await repository.exportState(r,"waiting_dependency","Route query or location insertion deferred; retry when unlocked with route permission") }
                    continue
                }
                guard let start = WireDate.parse(r.startUtc), let end = WireDate.parse(r.endUtc) else { continue }
                var metadata: [String:Any] = [HKMetadataKeySyncIdentifier:HealthMapping.syncIdentifier(r),HKMetadataKeySyncVersion:r.revision,"AnnexSourceProvider":r.sourceProvider,"AnnexOrigin":r.origin]
                if r.origin == "entered" { metadata[HKMetadataKeyWasUserEntered] = true }
                let sample: HKSample
                if let m = HealthMapping.quantity(r), let type = HKQuantityType.quantityType(forIdentifier:HKQuantityTypeIdentifier(rawValue:m.identifier)) {
                    guard store.authorizationStatus(for:type) == .sharingAuthorized else { try await repository.exportState(r,"waiting_permission","Enable this type in Apple Health"); continue }
                    let device = HealthMapping.measuredOnWatch(r) ? HKDevice(name:"Annex watch",manufacturer:"Samsung",model:nil,hardwareVersion:nil,firmwareVersion:nil,softwareVersion:nil,localIdentifier:r.sourceDeviceId,udiDeviceIdentifier:nil) : nil
                    sample = HKQuantitySample(type:type,quantity:HKQuantity(unit:HKUnit(from:m.unit),doubleValue:m.value),start:start,end:end,device:device,metadata:metadata)
                } else if let workout = HealthMapping.workout(r) {
                    guard store.authorizationStatus(for:HKObjectType.workoutType()) == .sharingAuthorized else { try await repository.exportState(r,"waiting_permission"); continue }
                    let activities: [String:HKWorkoutActivityType] = ["walking":.walking,"running":.running,"running_treadmill":.running,"cycling":.cycling,"cycling_stationary":.cycling,"mountain_biking":.cycling,"swimming_pool":.swimming,"swimming_open_water":.swimming,"hiking":.hiking,"rowing":.rowing,"rowing_machine":.rowing,"yoga":.yoga,"elliptical":.elliptical,"strength_training":.traditionalStrengthTraining]
                    guard let activity = activities[workout.activity] else { try await repository.exportState(r,"unsupported_mapping"); continue }
                    var workoutMetadata = metadata
                    if ["running_treadmill","cycling_stationary","rowing_machine","swimming_pool","elliptical"].contains(workout.activity) { workoutMetadata[HKMetadataKeyIndoorWorkout] = true }
                    sample = HKWorkout(activityType:activity,start:start,end:end,duration:workout.duration,totalEnergyBurned:nil,totalDistance:workout.distance.map { HKQuantity(unit:.meter(),doubleValue:$0) },device:nil,metadata:workoutMetadata)
                } else if r.metric == "sleep",r.origin == "entered",let type = HKObjectType.categoryType(forIdentifier:.sleepAnalysis) {
                    guard store.authorizationStatus(for:type) == .sharingAuthorized else { try await repository.exportState(r,"waiting_permission"); continue }
                    sample = HKCategorySample(type:type,value:HKCategoryValueSleepAnalysis.asleepUnspecified.rawValue,start:start,end:end,metadata:metadata)
                } else { try await repository.exportState(r,"unsupported_mapping"); continue }
                do {
                    try await repository.prepareExport(r,uuid:sample.uuid.uuidString)
                    guard try await repository.mayExport(r) else { continue }
                    try await store.save(sample)
                    try await repository.exportReceipt(r,uuid:sample.uuid.uuidString)
                } catch {
                    let e = error as NSError
                    let state = e.domain == HKErrorDomain && e.code == HKError.Code.errorDatabaseInaccessible.rawValue ? "waiting_unlock" : e.domain == HKErrorDomain && e.code == HKError.Code.errorAuthorizationDenied.rawValue ? "waiting_permission" : "retryable_error"
                    try await repository.exportState(r,state,"HealthKit error \(e.code)")
                    if state == "retryable_error" {
                        let attempts = (retry?.attempts ?? 0) + 1
                        let next = attempts >= 8 ? Date.distantFuture : Date().addingTimeInterval(min(3600,pow(2,Double(attempts))*5)*Double.random(in:0.8...1.2))
                        try await repository.setting(retryKey,data:JSONEncoder().encode(Retry(attempts:attempts,next:next)))
                    }
                }
            }
            try await processDeletions()
        } catch { /* Database remains authoritative; retry on foreground or next permitted ingestion. */ }
    }
    private func objectType(_ metric: String) -> HKSampleType? {
        switch metric {
        case "workout": return HKObjectType.workoutType()
        case "sleep": return HKObjectType.categoryType(forIdentifier:.sleepAnalysis)
        case "route": return HKSeriesType.workoutRoute()
        case "water_intake": return HKObjectType.quantityType(forIdentifier:.dietaryWater)
        default:
            guard let index = HealthMapping.exportableMetrics.prefix(7).firstIndex(of:metric) else { return nil }
            return HKObjectType.quantityType(forIdentifier:Self.identifiers[index])
        }
    }
    func deleteExport(_ record: Measurement) async throws {
        guard let type = objectType(record.metric),HealthMapping.supports(record) else { throw AnnexError.failure("No Apple Health export exists for this metric") }
        try await repository.requestHealthDeletion(record,type:type.identifier)
        await drain(exportsEnabled:false)
    }
    private func processDeletions() async throws {
        for request in try await repository.pendingHealthDeletions() {
            let type: HKObjectType?
            if request.type == HKObjectType.workoutType().identifier { type = HKObjectType.workoutType() }
            else if request.type == HKSeriesType.workoutRoute().identifier { type = HKSeriesType.workoutRoute() }
            else if request.type == HKObjectType.categoryType(forIdentifier:.sleepAnalysis)?.identifier { type = HKObjectType.categoryType(forIdentifier:.sleepAnalysis) }
            else { type = HKObjectType.quantityType(forIdentifier:HKQuantityTypeIdentifier(rawValue:request.type)) }
            guard let type else { throw AnnexError.failure("Unrecognized pending deletion type") }
            let predicate = NSCompoundPredicate(andPredicateWithSubpredicates:[HKQuery.predicateForObjects(from:.default()),HKQuery.predicateForObjects(withMetadataKey:HKMetadataKeySyncIdentifier,allowedValues:[request.syncIdentifier])])
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void,Error>) in
                store.deleteObjects(of:type,predicate:predicate) { success,_,error in
                    if let error { continuation.resume(throwing:error) }
                    else if success { continuation.resume() }
                    else { continuation.resume(throwing:AnnexError.failure("Apple Health deletion deferred")) }
                }
            }
            try await repository.completeHealthDeletion(request)
        }
    }
    private func identityPredicate(_ record: Measurement) -> NSPredicate {
        NSCompoundPredicate(andPredicateWithSubpredicates:[HKQuery.predicateForObjects(from:.default()),
            HKQuery.predicateForObjects(withMetadataKey:HKMetadataKeySyncIdentifier,allowedValues:[HealthMapping.syncIdentifier(record)]),
            HKQuery.predicateForObjects(withMetadataKey:HKMetadataKeySyncVersion,allowedValues:[NSNumber(value:record.revision)])])
    }
    private func samples(type: HKSampleType,predicate: NSPredicate) async throws -> [HKSample] {
        try await withCheckedThrowingContinuation { continuation in
            let query = HKSampleQuery(sampleType:type,predicate:predicate,limit:2,sortDescriptors:nil) { _,samples,error in
                if let error { continuation.resume(throwing:error) } else { continuation.resume(returning:samples ?? []) }
            }; store.execute(query)
        }
    }
    private func exportRoute(_ job: ExportJob) async throws {
        let r = job.record, routeType = HKSeriesType.workoutRoute()
        guard HealthMapping.supports(r),store.authorizationStatus(for:routeType) == .sharingAuthorized else {
            try await repository.exportState(r,"waiting_permission","Enable workout routes in Apple Health"); return
        }
        if let existing = try await samples(type:routeType,predicate:identityPredicate(r)).first {
            try await repository.exportReceipt(r,uuid:existing.uuid.uuidString); return
        }
        if job.state == "waiting_reconciliation" || job.state == "route_saving" {
            // A missing read may mean denied read access. Never treat it as proof of deletion or retry a possibly deleted route.
            try await repository.exportState(r,"waiting_reconciliation","Route save outcome unknown. Review Apple Health/read permission, then explicitly re-export if wanted."); return
        }
        guard let workoutId = r.workoutId,let parent = try await repository.measurement(device:r.sourceDeviceId,id:workoutId),
              HealthMapping.workout(parent) != nil,HealthMapping.enabledMetrics.contains("workout"),try await repository.mayExport(parent),
              let workout = try await samples(type:HKObjectType.workoutType(),predicate:identityPredicate(parent)).first as? HKWorkout else {
            try await repository.exportState(r,"waiting_dependency","Waiting for the matching Annex workout and permitted HealthKit read access"); return
        }
        guard let entries = r.details?["points"],case .array(let points) = entries,(1...20).contains(points.count) else { throw AnnexError.failure("Invalid bounded route points") }
        var locations: [CLLocation] = []
        for point in points {
            guard case .object(let fields) = point,let lat = fields["latitude"]?.number,let lon = fields["longitude"]?.number,
                  let text = fields["atUtc"]?.string,let at = WireDate.parse(text),(-90...90).contains(lat),(-180...180).contains(lon),at >= workout.startDate,at <= workout.endDate else {
                try await repository.exportState(r,"unsupported_mapping","Route time lies outside its workout or coordinates are invalid"); return
            }
            guard let horizontal = fields["horizontalAccuracyMeters"]?.number,horizontal.isFinite,horizontal >= 0,horizontal <= 50 else {
                try await repository.exportState(r,"unsupported_mapping","Location accuracy absent or over 50 meters; original route retained locally"); return
            }
            let altitude = fields["altitudeMeters"]?.number
            let vertical = fields["verticalAccuracyMeters"]?.number
            locations.append(CLLocation(coordinate:CLLocationCoordinate2D(latitude:lat,longitude:lon),altitude:altitude ?? 0,horizontalAccuracy:horizontal,verticalAccuracy:altitude != nil ? vertical ?? -1 : -1,timestamp:at))
        }
        let builder = HKWorkoutRouteBuilder(healthStore:store,device:nil)
        try await builder.insertRouteData(locations)
        guard try await repository.mayExport(r),try await repository.mayExport(parent) else { return }
        try await repository.exportState(r,"route_saving","Durable route intent before HealthKit finish")
        do {
            let route = try await builder.finishRoute(with:workout,metadata:[HKMetadataKeySyncIdentifier:HealthMapping.syncIdentifier(r),HKMetadataKeySyncVersion:r.revision,"AnnexLocationAccuracy":"Not supplied by Health Services"])
            try await repository.exportReceipt(r,uuid:route.uuid.uuidString)
        } catch {
            try await repository.exportState(r,"waiting_reconciliation","Route finish outcome requires exact identity reconciliation before another save")
        }
    }
    func reconcileDeletions() async throws {
        // Anchored deletions avoid treating an empty read (possibly denied) as proof of deletion.
        var types: [HKSampleType] = Self.identifiers.compactMap { HKObjectType.quantityType(forIdentifier:$0) }
        types.append(HKObjectType.workoutType()); types.append(HKObjectType.categoryType(forIdentifier:.sleepAnalysis)!)
        types.append(HKSeriesType.workoutRoute())
        if let water = HKObjectType.quantityType(forIdentifier:.dietaryWater) { types.append(water) }
        for type in types {
            let key = "hk-anchor.\(type.identifier)"
            var anchor: HKQueryAnchor?
            if let data = try await repository.setting(key) { anchor = try NSKeyedUnarchiver.unarchivedObject(ofClass:HKQueryAnchor.self,from:data) }
            let result: ([HKDeletedObject],HKQueryAnchor?) = try await withCheckedThrowingContinuation { continuation in
                let q = HKAnchoredObjectQuery(type:type,predicate:HKQuery.predicateForObjects(from:.default()),anchor:anchor,limit:HKObjectQueryNoLimit) { _,_,deleted,newAnchor,error in
                    if let error { continuation.resume(throwing:error) } else { continuation.resume(returning:(deleted ?? [],newAnchor)) }
                }; store.execute(q)
            }
            for deleted in result.0 { try await repository.suppressDeletedSample(uuid:deleted.uuid.uuidString) }
            if let anchor = result.1 { try await repository.setting(key,data:NSKeyedArchiver.archivedData(withRootObject:anchor,requiringSecureCoding:true)) }
        }
    }
}
#else
actor HealthKitExporter {
    init(repository: MeasurementRepository) {}
    var available: Bool { false }
    func authorizedSummary() async throws -> PhoneHealthSummary { throw AnnexError.failure("Apple Health summaries need the HealthKit configuration") }
    func authorize() async throws { throw AnnexError.failure("This is the Local History configuration. Build AnnexHealth with a HealthKit-capable signing team to enable Apple Health.") }
    func drain(exportsEnabled: Bool = true) async {}
    func deleteExport(_ record: Measurement) async throws { throw AnnexError.failure("Apple Health unavailable in this configuration") }
    func reconcileDeletions() async throws {}
}
#endif
