# ClassicBridge — complete build blueprint

Version 2.0

Target hardware: a configured Wear OS watch and an iPhone. Verify OS versions and Bluetooth capabilities for each device pair.

### What changed after review

This revision adds explicit ANCS authorization APIs, an exercise-ownership rule, connection and export state machines, precise retry/retention behavior, protected-data handling, build variants and a measurable capability ledger. It replaces the underspecified custom cryptographic handshake with a standard protocol selection gate. The actual device pair has not been tested; this document is an implementation specification, not a compatibility certification.

### Scope and delivery priorities

| Priority | Deliverable | Completion meaning |
|---|---|---|
| P0 | Notifications, music control, reliable local connection, baseline health capture and iPhone history | Core daily use; must be physically tested |
| P1 | Apple Health export, workouts, all advanced sensor metrics supported by this watch/SDK | Required expansion after P0; local-only storage when no correct Apple Health mapping exists |
| P2 | Reverse summaries, manual logs, experimental derivations, Android history extension | Explicitly optional; must not delay P0/P1 or introduce a third-device requirement |

“Every possible health metric” means every accessible, permitted measurement in the matrix, not every value displayed by Samsung Health. A sensor reading, a stored Samsung record and an inferred score are three different capabilities. User-facing screens must keep that distinction clear. Third-party libraries may be used inside our applications; the owner should not need to install a third-party sync application.

## 1. Instructions for Codex

Build a personal, local-first companion system with two native applications: a Kotlin Wear OS application and a Swift iOS application. Deliver real implementations, runnable projects, automated protocol tests, device-test instructions and honest feature-status reporting.

The required experience is: iPhone notifications appear on the watch; the watch controls the iPhone's active music player; health measurements collected by our watch app transfer to the iPhone and, where supported, Apple Health. Capture every accessible metric in the capability matrix below. Preserve metrics without a valid Apple Health destination in the iPhone app itself.

Start with the hardware feasibility gates in section 4. Do not spend the first milestone building a polished dashboard. Do not substitute generated data for device measurements, treat simulator results as hardware proof, fabricate unavailable SDK calls, or silently reduce the project to steps and heart rate. Simulated providers belong only in tests and clearly labeled demo builds.

Use public APIs and documented SDKs. No root, jailbreak, private entitlements, Samsung database scraping, accessibility scraping, notification screenshots/OCR, background audio tricks, cloud relay or subscription. Existing Android pairing may be necessary for initial watch setup; this project does not replace Samsung's setup firmware.

Implement all features demonstrated to be available. For blocked features, deliver the adapter boundary, a precise explanation and a next action; never show them as working. Continue independent work when a hardware gate is blocked. Do not claim successful connection tests unless both physical devices were tested.

## 2. Product contract and costs

### Runtime contract

- No product account, login, server, telemetry, advertising, purchase, subscription or mandatory internet connection.
- Bluetooth Low Energy is the runtime transport. The devices do not need to share Wi-Fi.
- Operation is nearby only. When out of range, health collection continues locally and transfers after reconnection. Notifications missed while disconnected cannot be promised as a recoverable history.
- Music can control locally playing/downloaded content offline. Streaming apps and delivery of online notifications retain their own internet requirements.
- The bridge does not upload data. Apple Health/iCloud and Samsung services may have independent system settings; never describe their behavior as controlled by this app.
- Default deployment uses only these two devices after setup. An optional Android history adapter is a separate extension, disabled by default.

### Setup and distribution exceptions

Toolchain downloads, SDK acquisition, signing/provisioning, initial watch setup, app installation and OS updates may need internet. A Mac with supported Xcode is needed for the normal iOS build/sign/install workflow. Wear OS development uses Android Studio/Gradle and physical watch debugging.

Apple's free Personal Team installs have seven-day provisioning limits [S11]. HealthKit requires the appropriate signing capability; validate it on the actual signing team before promising a free HealthKit-enabled deployment [S12]. A paid Apple Developer Program membership may be needed for capabilities or practical distribution; that is separate from a ClassicBridge subscription. Do not hard-code a fee or promise permanent free sideloading. Samsung advanced sensor SDK testing can use its documented developer mode; public distribution requires Samsung partnership approval [S6].

## 3. Architecture

### Application responsibilities

**Watch / Kotlin / Compose for Wear OS**

Own BLE discovery/connection experiments, ANCS client, AMS client, local notification presentation, health collection, workouts, sensor capability checks, persistent health outbox and watch UI. Use Room for storage, coroutines/Flow for state and a single serialized GATT operation coordinator per connection.

**iPhone / Swift / SwiftUI**

Own setup, Core Bluetooth transport, authenticated health ingestion, local history, HealthKit export, optional authorized Apple Health summaries back to the watch, settings and diagnostics. Use SQLite with versioned migrations and an actor-based ingestion/export pipeline. Keep connection callbacks short and commit data before acknowledging it.

**Protocol / language-neutral**

Own message schemas, unit definitions, compatibility negotiation and golden test vectors shared between Swift and Kotlin. Prefer small Codable/serialization DTOs over a cross-platform UI framework. Keep Samsung SDK code in an optional watch module so the baseline build succeeds without the proprietary SDK artifact.

### Three separate paths

1. iOS system notification service → watch ANCS client. The iPhone app is not a general reader of other apps' notifications.
2. Watch AMS client → iOS system media service → active player. Do not use MPRemoteCommandCenter as if it remotely controls arbitrary iOS apps; it is primarily for an app's own media integration.
3. Watch health collectors → custom authenticated BLE service → iPhone database → HealthKit where a valid write mapping exists.

ANCS/AMS support in Apple's specification is evidence that these accessory paths exist, not proof that an ordinary app on this exact Samsung firmware can keep them alive. That proof is mandatory.

## 4. Mandatory feasibility gates

Create a capability report containing hardware model, OS build, SDK versions, signing team class, permissions, service discovery results, test timestamps and pass/fail evidence. Do not include notification text, secrets or full health records in diagnostic logs.

### Gate A — installation and watch independence

- Install a standalone watch APK and iPhone app. Record whether initial Samsung setup requires a compatible Android phone [S1]. If the watch is already configured, preserve its setup and data.
- Verify the watch app can launch, collect baseline health data, advertise BLE and survive screen-off while its existing Android companion is absent.
- Verify iOS Bluetooth entitlement/background configuration and HealthKit signing capability. If HealthKit cannot be signed, local health history must still work, with export shown as unavailable.

### Gate B — bidirectional BLE and Apple's accessory services

Prototype the simplest viable topology: watch advertises a custom GATT service; iPhone Core Bluetooth acts as central and connects. Separately verify the watch can discover and consume the iPhone's system ANCS/AMS services as a GATT client. Android GAP roles, GATT roles and Samsung connection ownership must be tested rather than equated.

On the iPhone, test `CBCentralManager.connect(_:options:)` with `CBConnectPeripheralOptionRequiresANCS: true`. Observe `CBPeripheral.ancsAuthorized` and `centralManager(_:didUpdateANCSAuthorizationFor:)` rather than inferring authorization from a successful BLE connection [S17]. Treat this as an explicit test path, not a guarantee that Samsung's stack supports it. Record separate evidence for transport connected, OS notification sharing authorized, ANCS subscribed and an actual notification received. Do not simulate or reimplement Apple's system ANCS server in the iPhone app.

A candidate experiment is to obtain the iPhone's BluetoothDevice from an incoming watch GATT-server connection and attempt documented client service discovery. Do not assume this creates a usable reverse connection. If needed, test the alternate watch-central/iPhone-peripheral topology in the foreground. Apple's background peripheral advertisements restrict discoverability for non-iOS scanners [S4]; do not choose that topology for production unless screen-off/reconnect tests pass.

Verify whether custom data transport and system-service clients coexist on one physical link, require two logical connections, or are blocked by firmware. Store addresses only as session hints; do not use a randomized MAC as identity.

Required results: authorization/bonding behavior; service discovery; notification reception while locked; media command delivery; custom health payload exchange. No result means the feature remains unverified.

### Gate C — lifecycle reliability

Test iPhone lock, app backgrounding, OS suspension, force-quit, Bluetooth off/on, range loss, watch screen-off, both reboots and an existing Android pairing nearby. Record where manual reopening is necessary. Core Bluetooth restoration is useful, but does not guarantee recovery after every user force-quit or reboot [S4].

### Gate D — health capability census

Query Health Services passive, measure and exercise capabilities and Samsung tracker capabilities. Run real readings for every reported advanced tracker. Distinguish hardware unavailable, permission denied, SDK policy blocked, tracker busy, no contact, and temporarily unavailable.

### Gate E — mixed workload

Receive notifications and issue music commands while health backlog sync and workout tracking run. Measure latency, dropped samples and battery consumption. Select the connection topology only after this gate.

Deliver an architecture decision record with the measured topology. If system services are inaccessible, ship the working custom health path and a clear limitation; cloud forwarding would not solve general notification access. Do not claim the whole requested experience is finished.

### Capability evidence contract

Write `docs/capabilities.json` with one row per feature: feature ID, priority, source API, device/OS/SDK, permission state, SDK-reported support, measured result, last test time, blocker and evidence file. Keep `reportedSupported` separate from `verifiedWorking`. Re-run affected checks after an OS, SDK or signing change. “Not tested” is never “unsupported.”

For each failed gate, record attempted public-API configurations, exact error codes and a reproducible test. Stop repeatedly trying the same configuration. A gate is closed only by evidence or by a clearly documented blocker; asking the owner to perform a specific hardware step is valid when remote device access is absent.

## 5. Full health capability matrix

Collection means new data obtained by our app. Historical Samsung Health data is a different source. All Apple Health writes require per-type authorization and a supported write API [S9]. The mappings below are implementation targets, to be validated against the selected SDK; they are not blanket guarantees.

| Metric | Watch source | Destination | Requirements / restrictions |
|---|---|---|---|
| Steps | Health Services passive steps/daily steps | HealthKit stepCount + app | Non-overlapping increments; never repeatedly insert cumulative totals |
| Walking/running distance | Passive distance; exercise distance for workouts | distanceWalkingRunning + app | Classify activity and prevent overlapping passive/workout duplication |
| Heart rate | Passive, MeasureClient, ExerciseClient | heartRate + app | Preserve sampling times and quality; cadence varies |
| Floors climbed | Capability-supported floors | flightsClimbed + app | Units and fractional values require mapping validation |
| Elevation gain/loss | Capability-supported passive/exercise metrics | Workout metadata + app | Retain original values even without an exact quantity mapping |
| Calories: daily total | Health Services daily calories | App first | Includes resting metabolism; never export as activeEnergyBurned |
| Calories: workout total | ExerciseClient | Workout/app | Export active/basal energy only when an authentic split exists |
| Workouts | ExerciseClient session owned by our app | HKWorkout + app | Activity, start/end, pauses, duration and available samples |
| GPS route | Watch exercise/location permission | HKWorkoutRoute + app | Only during explicitly enabled route recording |
| Speed, pace, cadence | Exercise metrics where supported | Valid activity-specific quantities or workout metadata + app | No guessed activity mapping |
| Swim laps/strokes; repetitions | Exercise capabilities | Valid workout fields + app | Only for supported exercise types |
| Blood oxygen / SpO₂ | Samsung SPO2_ON_DEMAND | oxygenSaturation + app | User starts measurement; percentage → HealthKit fraction |
| Body fat percentage | Samsung BIA | bodyFatPercentage + app | Percentage → fraction; successful measurement only |
| Fat-free mass | Samsung BIA | leanBodyMass + app | Use actual fat-free mass, not skeletal muscle mass |
| Body fat mass | Samsung BIA | App | Preserve kg; no forced mismatched HealthKit type |
| Skeletal muscle mass/ratio | Samsung BIA | App | Distinct from lean mass |
| Total body water | Samsung BIA | App | Liters; not dietaryWater intake |
| Estimated BMR | Samsung BIA | App | An estimate/rate is not a measured basal-energy interval |
| Impedance magnitude/phase; other BIA outputs | Samsung BIA | App | Preserve SDK field, unit and provenance |
| Skin and ambient temperature | Samsung temperature tracker | App | Skin temperature is not core bodyTemperature; do not masquerade as Apple's wrist-temperature metric |
| Inter-beat intervals | Samsung heart-rate tracker | App; evaluated HRV export | Preserve valid intervals and signal status |
| HRV | Derived from validated inter-beat intervals | heartRateVariabilitySDNN if validated + app | RMSSD stays separate; never relabel RMSSD as SDNN |
| Raw PPG / accelerometer | Samsung available trackers | Optional local recordings | Development/research mode, storage and battery budget; not routine Apple Health samples |
| Raw ECG | Samsung ECG_ON_DEMAND | App waveform/export only | HealthKit ECG samples are read-only [S10]; no diagnosis or Samsung ECG report import |
| Sweat-loss estimate | Samsung tracker if supported | App | Capability-gated; no invented substitute if unavailable |
| Basic sleep interval | Manual log or validated own detector / available state events | sleepAnalysis where legitimate + app | Label manual/estimated; coarse asleep events are not sleep stages |
| Samsung sleep stages/history | Optional Android history source | sleepAnalysis + app where semantics match | No direct two-device source established |
| Samsung stress, sleep/energy scores | Optional verified external history source | App where accessible | Proprietary outputs; never fabricate or equate to HRV |
| Resting heart rate | Verified source or explicitly validated derivation | restingHeartRate + app | Not minimum heart rate; omit unvalidated inference |
| Weight, height, BMI | User entry or authorized iPhone HealthKit read | App/watch display; authorized HealthKit writes for user entries | Watch BIA requires weight input; it does not weigh the user |
| Water, nutrition, other user logs | Optional user entry / authorized HealthKit read | App/watch display; exact supported write mappings | Not measured by the watch |
| Blood pressure/glucose, VO₂ max, sleep-apnea/AFib results | No baseline source established | Disabled unless a documented genuine source is added | Do not derive from unrelated sensors or claim clinical feature parity |

Health Services provides baseline activity/exercise metrics [S5]. Advanced raw and processed trackers, foreground on-demand constraints and model differences are documented separately [S7]. BIA field definitions come from [S8]. An older watch does not gain newer hardware features because they appear in a newer SDK. Check sensor support on each model.

### Sleep and Samsung history strategy

Offer manual sleep logging as an optional local feature; it is not a replacement for the requested automatic sensor sync and must not delay it. A basic detector is an optional experimental project with separate validation and battery results; do not invent REM/deep/core stages from wrist movement alone. Do not include an unvalidated algorithm merely to tick a scope box.

Define an optional AndroidHistoryProvider for future import from Samsung Health Data SDK or another documented Android health store. It needs a compatible Android phone receiving watch history [S13], separate authorization, and a separately tested local transfer route. It is not part of the two-device default and cannot be silently required. Imported records must retain original source IDs so they do not duplicate our collectors.

Do not confuse Wear Health Services (sensor/exercise collection), Samsung Health Sensor SDK (advanced tracking), Samsung Health Data SDK (stored Samsung records) and Health Connect (a separate health store). The old Health Platform API v1 is deprecated; its long list of historical data types does not prove that those records are accessible on a given watch [S20]. Any newly discovered direct history route needs a documented API, owner permission and a real record-read test before inclusion.

### Reverse health direction

Optionally read owner-approved HealthKit metrics on iPhone and transmit summaries to display in our watch app. This does not insert records into Samsung Health or change Samsung's system profile. Never echo these summaries back as new watch measurements. Keep source and import direction explicit.

## 6. Notification requirements

Implement Apple's ANCS specification [S2], including authorization, service-change handling, fragmented responses and session-scoped IDs. Support added/modified/removed events. Retrieve app/title/message attributes needed for display; use bounded requests and cache app labels per session. Enable actions only when advertised and show actual action labels. Retire stale records when a session ends. ANCS is not a complete history-sync API.

Present notifications through the watch's notification UI with vibration, readable text, app label and grouping. Respect watch DND, quiet hours, notification permission and user app filters. Suppress repeated haptics on modifications and initial reconnect snapshots. Allow local dismissal independently from supported phone-side actions. No arbitrary typed message replies.

Use a dedicated notification manager to map session identity to Android notification IDs. Set bounded content lengths and handle emoji/UTF-8 safely. Offline status must not look like an empty but connected inbox. Default notification content retention is memory/session only; content must be absent from logs and diagnostic exports.

Tests: burst arrivals, updates/removals while attributes are in flight, app label unavailable, previews hidden, delayed responses, malformed fragmentation, reconnection, iPhone Focus and watch DND. Protocol parsing must follow official field layouts, not this document's informal descriptions.

## 7. Music requirements

Implement Apple Media Service [S3]. Subscribe to supported command changes and metadata updates. Offer play/pause, next/previous and volume changes only when supported. Display title, artist, player and playback state; request full metadata when truncated. A successful write means delivery, not proof that the player acted, so reconcile with subsequent state or show uncertainty.

Provide a watch screen and optional tile for quick access. Disable controls when disconnected; never queue a next-track command to execute minutes later. Expire metadata and mark it stale after link loss. Test with the owner's actual music apps, including downloaded content, player switching, no active player, headphones and locked iPhone. Do not promise album artwork or every third-party player's full behavior.

## 8. BLE service and wire protocol

### Service ownership

Freeze the service-host side after section 4; preferred custom host is the watch, with iPhone central for background discoverability. Generate new app-owned 128-bit UUIDs once and commit them to the protocol manifest. Never reuse Apple system-service UUIDs for custom data. Publish this characteristic contract:

| Characteristic | Operations | Purpose |
|---|---|---|
| ProtocolInfo | Read | Protocol versions, size limits, capability flags; no personal data |
| ClientToHost | Write with response | Handshake, requests, acknowledgements |
| HostToClient | Notify / indication as supported | Handshake responses and payloads |

Direction refers to GATT role, not phone/watch. Use an envelope field for sender role. ANCS and AMS remain separate standard services. Handle CCCD subscriptions, negotiated MTU, service reset and backpressure. Queue GATT work; do not launch overlapping descriptor/characteristic operations indiscriminately.

### Application pairing and security

OS BLE bonding and app ownership are separate. Never use Just Works bonding alone as the identity proof. For the custom channel, an explicit pairing session displays a QR code containing a new 32-byte CSPRNG secret, a random pairing ID and protocol version. iPhone scans it. The watch accepts that pending secret for at most two minutes, then invalidates it unless pairing completes. Do not advertise the secret over BLE or copy it into logs. After authenticated completion and owner confirmation, store it as the paired secret and remove the QR from view. Re-pairing revokes the previous app peer; it does not silently delete its health history.

Use an existing reviewed protocol implementation, not a newly composed HMAC/HKDF handshake. The design candidate is `Noise_NNpsk0_25519_AESGCM_SHA256` with the QR-provisioned secret [S21]. Before adopting it, verify maintained interoperable Swift/Kotlin libraries (or one audited shared native implementation), licenses, platform support and official test vectors; commit the choice in a security ADR. No claim is made that a particular library has already been selected or audited. Do not write a homemade Noise implementation if suitable dependencies are absent; record that blocker and evaluate another reviewed authenticated channel design.

For the candidate protocol, phone is handshake initiator and watch responder regardless of GATT role. Bind the app protocol version and pairing ID into the prologue. Send no health data during the handshake. Exchange encrypted READY messages with device IDs and capabilities before enabling application traffic. A fresh handshake on each connection creates new session keys. Retain protocol-defined directional cipher states and nonce sequencing; on authentication, ordering or decryption failure close the session and restart, never skip counters to make decryption succeed. Discard session keys on disconnect; keep only the paired secret in protected storage.

Put application session ID, sequence, message ID, sender and type inside the authenticated payload. Limit allocations before decryption. Keychain/Keystore protect pairing material; a six-digit UI code is only a confirmation aid, never the cryptographic secret. Apple system-service security remains OS-managed: custom channel authentication does not authorize ANCS/AMS or protect their contents itself. Verify system notification sharing separately and identify the paired watch clearly.

### Framing and messages

Use bounded binary transport records containing encrypted UTF-8 JSON application envelopes. Handshake frames carry the selected protocol's bytes, not JSON substitutes for its cryptographic fields. Start with a maximum encrypted record of 16 KiB and a health batch of at most 100 records or 8 KiB of plaintext, whichever limit is reached first. These conservative application limits fit below Noise's message limit and can be tuned after measurement.

Define a BLE fragment header that fits even the minimum tested ATT payload: framing version (1 byte), connection-local message number (2 bytes), fragment index (2 bytes), fragment count (2 bytes), then fragment bytes; all multibyte integers are little-endian. The encrypted body repeats the message number plus total body length and session identity for integrity checks. Reassembly is bounded to one record per direction, at most 16 KiB, and a configurable initial timeout of 15 seconds. Outer routing fields are untrusted hints until authentication succeeds. Reject inconsistent counts/lengths before allocation and close on authenticated-body mismatch. A 16-bit outer message number may wrap only after its previous use has left reassembly; it is never the security nonce or persistent record identity.

Deliver cipher records in order. No parallel sends into the same cipher state. Queue whole application messages before encryption; reconnect/re-handshake after an ambiguous interrupted encrypted record rather than rewinding a cipher counter. Use actual platform write/notification payload limits; calculate fragment body size as available ATT bytes minus header bytes. Do not hard-code an MTU of 185, 247 or 517. Revalidate framing and limits if the security ADR selects a different protocol.

Required application messages: SESSION_READY, CAPABILITIES, SETTINGS_PATCH, HEALTH_BATCH, DURABLE_ACK, EXPORT_STATUS, RESUME_QUERY, PROFILE_SUMMARY, ERROR and optional CLOCK_ESTIMATE. Control traffic has queue priority. Custom transport receipts do not change the standard ANCS/AMS protocols. Bulk raw recordings use independently identified, hashed chunks with resumable offsets and quotas; never a single unlimited JSON array.

### Connection state machine

Use `idle → discovering → connecting → authenticating → ready`, with explicit `backoff`, `needs_user_action`, `bluetooth_off` and `unsupported` states. Keep ANCS subscription, AMS subscription and health readiness as separate sub-states; do not let failure of one erase the others. Retry transient radio failures using capped exponential backoff with jitter; start at 1 second and cap at 60 seconds while permitted by the OS. Stop retry loops for denied permissions, revoked trust or unavailable hardware until a relevant event or user action. Capture transition reason and elapsed time without sensitive payloads.

### Health record schema

```json
{
  "schemaVersion": 1,
  "recordId": "persistent-source-record-id",
  "revision": 1,
  "sourceDeviceId": "installation-identity",
  "sourceProvider": "wear_health_services",
  "metric": "heart_rate",
  "startUtc": "2026-10-14T06:00:00.000Z",
  "endUtc": "2026-10-14T06:00:00.000Z",
  "value": 72.0,
  "unit": "bpm",
  "quality": "valid",
  "origin": "measured",
  "workoutId": null,
  "timezoneId": "America/Chicago",
  "sourceBootId": "boot-identity",
  "sourceMonotonicNanos": "123456789",
  "algorithmVersion": null
}
```

Fields are illustrative. Final JSON Schema must define required/optional fields, bounded strings, enums, finite numbers, legal timestamps, arrays and special structured records for workouts/BIA/routes/IBI. Preserve measured, entered, imported and derived origin. No default zero for absent measurements. Validate source units before conversion.

Encode 64-bit monotonic timestamps/counters as decimal strings in the interoperable JSON schema (including `sourceMonotonicNanos`), so intermediate tooling cannot round values above 2^53. Include schema version, provenance, timestamp uncertainty and collection-gap records. Treat clinical-looking abnormal values as data with quality/provenance, not automatically invalid solely because they fall outside a typical range; rejection must follow representation or sensor-status rules.

Assign stable IDs at first local ingestion and retain them across retries. Use platform source IDs when trustworthy; otherwise persist an ID and a deduplication key using provider/boot identity/type/source timestamp/interval. Allow multiple samples with the same timestamp when the SDK does. Record revisions for corrections and tombstones for app-owned deletion; never reconstruct record identity from rounded display values.

## 9. Persistence, synchronization and health correctness

### Logical tables

Watch: paired_peer, capability_snapshot, user_settings, measurement, workout, workout_segment, route_point, raw_recording, outbox, sync_checkpoint, collector_checkpoint.

iPhone: paired_peer, capability_snapshot, measurement, workout, route_point, raw_recording, ingestion_receipt, healthkit_export_job, healthkit_export_receipt, imported_source_checkpoint, settings and deletion_tombstone.

Use transactional migrations and foreign keys. Each measurement key is (sourceDeviceId, recordId); revisions are monotonic. Keep collector deduplication distinct from transport deduplication. Store HealthKit sample identifiers/relationships and export status per record revision.

On iPhone, explicitly choose and test database/WAL file protection and Keychain accessibility for background operation after the first unlock. A candidate is complete-until-first-user-authentication storage with after-first-unlock, device-only pairing keys; document the privacy tradeoff. Before the first unlock after reboot, leave records queued on the watch if keys/storage are unavailable. Do not acknowledge an in-memory copy as persisted. Apply the protection policy to exports and sidecar files as well as the main database. Exclude app-managed sensitive history and keys from automatic cloud backup where supported; document that Apple Health's own sync is controlled separately by the owner.

### Reliable transfer

1. Watch commits a measurement and its outbox entry in one transaction.
2. Authenticated session selects a bounded batch, prioritizing recent useful data while avoiding backlog starvation.
3. iPhone validates and commits accepted records plus ingestion receipts in one transaction.
4. Only then send DURABLE_ACK listing accepted IDs/revisions and rejected items/reasons.
5. Watch marks receipts and retains data according to policy. A BLE write response is not a durable ingestion receipt.
6. iPhone performs HealthKit export independently. A transport ACK never implies HealthKit success.
7. Reconnect resumes by IDs/checkpoints. Lost ACKs cause harmless retransmission. Persistent receipts prevent duplicates after crashes.

Use bounded retries with jitter and exponential backoff; prioritize notification/music operations over bulk data. Do not poll continuously. Permission errors wait for a relevant settings change; permanent mapping failures are visible rather than retried forever.

Each item in an acknowledgement has a status: `stored`, `already_stored`, `retry_later` or `rejected` with a machine-readable reason. A rejected record is quarantined locally for inspection/export; it is not silently purged. Retain pending per-item state even when a batch is partially accepted. Use transport sequence numbers for a session and database record IDs for durable identity; never interchange them.

Export states are `pending → saving → exported`, with `waiting_permission`, `waiting_unlock`, `retryable_error`, `unsupported_mapping`, `deleted` and `user_suppressed` branches. Report ingestion success and Apple Health success separately. On reinstall, an unrecognized new database/identity requires repair or explicit re-pairing; do not pretend an old cursor proves the new installation has data. Provide an owner-triggered replay of retained records. Data already pruned from both devices cannot be promised recoverable without an explicit backup.

### Counters and overlapping sources

Prefer genuine delta samples for additive metrics. Keep daily cumulative counters as display/checkpoint data, not repeated samples. If only cumulative values are available, compute documented non-overlapping differences with reset/day/timezone handling and mark estimated intervals; no silent reset-to-zero that loses data.

Midnight, DST, timezone changes and reboot must not create negative steps or duplicated days. Keep UTC timestamps plus source timezone and the provider's reset identity. Health Services monotonic time needs a boot-specific wall-clock mapping; record uncertainty after clock changes. A display day is not a globally unique source interval.

The passive stream may already include workout steps. Export each additive interval once. Do not attach a second overlapping step/distance sample to a workout merely because the workout total exists. Keep aggregate workout statistics available without double-counting them as new independent measurements.

### HealthKit export policy

Use exact type/unit mappings and HKDevice provenance. Stable HKMetadataKeySyncIdentifier and increasing HKMetadataKeySyncVersion support correction/retry identity [S14]. Implement crash recovery for the window between HealthKit save completion and local receipt commit. Route/workout relationships need their own resumable export state.

Derive sync identifiers from a stable provider namespace plus source device and record ID. Retry the same revision with the same sync version; only a real source correction increments it. A timeout must not create a new revision. Verify replacement/idempotency for each exported object type in device tests instead of assuming quantity-sample behavior applies to routes and workouts. If the owner deletes an exported item from Apple Health, do not routinely recreate it; when authorized, reconcile source-owned deletions and persist suppression, with an explicit “re-export selected history” action to override it.

HealthKit queries can fail while iPhone is locked, although saving is supported [S19]. Do not require a read-before-write query for every batch or treat a locked-store error as permission denial. Queue reconciliation/reverse-summary reads until accessible. Preserve same-ID retry behavior across the save-success/local-crash window.

Only write types the owner enabled. Use the supported sample/workout/route APIs of the selected SDK. Never equate unsupported custom fields with similar Apple metrics. Permission-denied data remains in app storage with a useful status. HealthKit read authorization cannot always be inferred; an empty query is not proof of denial [S9].

Display source selection guidance for overlapping iPhone and watch measurements. ClassicBridge prevents its own duplicates; it does not delete another app's records or guarantee Apple Health's aggregation priorities. Do not promise Apple Watch activity-ring parity.

### Advanced collection policy

Passive baseline monitoring is the default. On-demand SpO₂/BIA/ECG requires explicit user initiation, correct sensor contact and SDK foreground constraints. Retain valid completed measurements only; interrupted/error readings are statuses, not health values.

High-frequency heart/IBI, temperature and raw sensor sessions are opt-in with duration/storage limits. For HRV, save quality-filtered IBI, method, window length, exclusions and algorithm version. Export SDNN only after semantic and numeric validation; keep experimental outputs in the app. Follow documented SDK measurement instructions rather than inventing positioning or contraindication rules.

### Workout ownership and sensor arbitration

Before starting ExerciseClient, query current exercise ownership. If Samsung Health or another application owns an active exercise, show “Another app is recording a workout” and do not start, stop or take it over automatically. If ClassicBridge owns it after process recreation, reconnect to its state. Handle superseded/ended events by finalizing the partial session with the real reason [S18]. An ExerciseClient session records workouts started in ClassicBridge; it does not import arbitrary Samsung workouts.

Use a SensorSessionCoordinator to prevent incompatible on-demand operations and competing high-frequency sessions. Check SDK restrictions before combining continuous and on-demand trackers. Suspend or reject optional sessions with a clear reason; keep valid passive collection where supported. Capability support does not imply every tracker combination is simultaneously usable.

### Retention

Suggested configurable defaults: watch retains 30 days of baseline data plus all pending records within a storage budget; iPhone retains baseline history until owner deletion; raw sessions default to short retention and are opt-in. Never silently delete unacknowledged records. When space is low, notify the owner, stop optional raw collection first and report collection gaps. Deletion can remove our local records and explicitly selected app-owned HealthKit records; it cannot erase other providers' data.

Set an initial watch database budget of 100 MiB and an independent opt-in raw-recording budget of 25 MiB, adjustable after measuring the actual device. Warn at 80%; stop new optional raw recordings at 90%; preserve pending baseline data before any acknowledged-history pruning. If the hard cap prevents further writes, report an explicit capture gap and stop affected collection instead of silently dropping or claiming success. Thirty days is a target, not a guarantee independent of sampling rate. A durable iPhone receipt allows watch pruning; HealthKit export failure must not force indefinite retention on the watch when the iPhone has the authoritative stored copy.

## 10. Background behavior and battery

iOS: declare appropriate Core Bluetooth background mode for the measured topology, enable state restoration and restore delegates promptly. Persist critical work before suspension. Do not rely on permanent timers, background sockets, HealthKit observer delivery to trigger arbitrary BLE work or a fake audio session. Resume export on permitted execution or app foreground. Explain force-quit recovery in the actual product if device testing requires reopening.

Watch: use Health Services passive listener service, appropriate foreground-service lifecycle for ongoing connected/workout work and current OS permissions. Validate supported foreground-service types; WorkManager is not a permanent connection engine. Respect reboot constraints and sensor permission changes. Request exemptions only when evidence shows a real need and platform rules allow it.

Avoid aggressive scan loops, permanent one-second health streaming and constant keepalives. Use OS-supported connection callbacks, bounded reconnect scans, event-based collectors, batch transfer and lower work under battery saver. At low battery stop raw sessions, reduce sync frequency and report gaps honestly. User notification/music responsiveness takes precedence over backlog throughput.

## 11. UX specification

### iPhone

Setup: identify watch → Bluetooth/QR trust → notification-sharing authorization where available → select health permissions → run connection self-test → show supported/blocked metrics.

Home: separate status for Notifications, Music, Health transport and Apple Health export; last successful sync; queue count; latest readings with timestamps; watch battery if custom transport exposes it.

Health: daily activity, heart-rate timeline, workouts, advanced readings and local-only metrics. Every reading has time, unit and source; derived/entered values are visibly labeled. Show missing data as a gap.

Settings: app notification filters, quiet hours, health capture/export toggles, optional Apple Health summaries to watch, retention, raw recording budgets, disconnect/unpair and explicit deletion/export. Unpairing does not imply deleting history.

Diagnostics: device/build versions, capability census, service availability, recent error codes and last lifecycle test. Redact notification bodies, precise locations, biometric values and all secrets from diagnostic export by default. Provide separate owner-requested health export.

### Watch

Screens: connection status, notification list/detail, music controls, today's activity, start/pause/end workout, measure heart rate/SpO₂/BIA, advanced session controls and settings. Keep round-screen layouts and rotary input usable on round watches with rotating bezels. Include a compact music tile and health summary tile where appropriate.

Blocked features show reasons such as “Not supported on this watch,” “Needs permission,” “Samsung SDK access unavailable,” or “Requires an Android history source.” Hide raw developer diagnostics from normal health flows.

## 12. Permissions and configuration

Inventory permissions by actual watch OS and target SDK rather than copying a universal manifest. Cover Bluetooth scan/connect/advertise, watch notification presentation, activity recognition, foreground services, heart/body-sensor access, background health access and location for routes. Android health permissions vary by API level [S15]. Request each feature's permissions when enabled, and handle denial/revocation without crashing.

iOS: Bluetooth usage explanation, HealthKit capability, health read/write descriptions, camera permission only for QR scanning and Core Bluetooth background modes that match the selected topology. App notification permission is separate from the iPhone's authorization to share system notifications with a Bluetooth accessory.

Default baseline Android manifest must not request INTERNET. Check dependencies for network initialization; do not ship analytics/crash-upload SDKs. iOS has no general internet permission toggle, so verify code/dependency behavior and offline operation. No secrets in configuration files. Keep proprietary SDK distribution terms respected; provide acquisition instructions rather than illegally committing binaries.

## 13. Repository and implementation boundaries

```text
ClassicBridge/
  README.md
  apps/ios/                 # SwiftUI, CoreBluetooth, persistence, HealthKit
  apps/wear/                # Kotlin, Compose, Health Services, Room
  apps/wear/samsung/        # optional advanced tracker adapter/build flavor
  protocol/                 # schemas, wire format, golden vectors, crypto transcript
  docs/                     # setup, architecture decisions, capabilities, testing
  tests/fixtures/           # synthetic boundary cases, no personal data
  scripts/                  # local build/test/export tooling
```

Required abstractions: TransportSession, PeerAuthenticator, GattOperationQueue, NotificationProvider, MediaProvider, HealthCollector, CapabilityRegistry, MeasurementRepository, HealthOutbox, HealthIngestor, HealthKitExporter and optional AndroidHistoryProvider. Keep DTO validation and conversion pure/testable. Expose a FeatureStatus model with available, needs_permission, unavailable_hardware, blocked_sdk, unverified and temporarily_unavailable; reason and evidence timestamp accompany status.

Choose currently compatible stable tools at implementation time. Pin all dependencies and commit lockfiles/wrapper. Record minimum OS targets based on the physical devices and APIs selected. Do not assume a model marketing name implies an API level. Do not write an Apple Watch/watchOS companion: the watch runs Wear OS.

### Build and handoff contract

Create baseline and Samsung-enabled watch variants; missing proprietary artifacts must not break baseline compilation. Create iOS local-history and HealthKit-enabled configurations if signing requires it. Do not compile a fake HealthKit adapter into a build labeled as Apple Health enabled.

Provide a `Makefile` or equivalent with `check-protocol`, `test-wear`, `build-wear`, `test-ios` and `build-ios`; document which require macOS, downloaded SDKs and real devices. Include reproducible project generation if used. The default build must not require cloud credentials. Test fixtures use synthetic values and never write to the owner's real HealthKit store; installation tests use an explicit test procedure and clean up only test-owned records.

At every milestone update `docs/STATUS.md` with implemented, automated-tested, device-tested and blocked lists. Add exact install/debug steps, known limitations, capability evidence and the next test for the owner. Disabled adapters need a reason and real interface, not hundreds of lines of placeholder code. Do not install experimental changes over the owner's data without preserving migration compatibility.

## 14. Execution milestones and completion criteria

| Milestone | Deliverable | Exit criteria |
|---|---|---|
| M0: bootstrap | Runnable projects, device census, signing test | Apps installed; actual capabilities recorded |
| M1: feasibility | Minimal BLE/ANCS/AMS/health spike and topology ADR | Physical-device evidence or explicit blockers for each path |
| M2: transport | Authenticated custom protocol, persistence, resume | Loss/duplicate/crash/replay cases pass |
| M3: daily companion | Notifications and music UI | Locked-phone and screen-off behavior measured; player tests pass |
| M4: baseline health | Steps, heart rate, distance, supported floors, honest calories | Local offline collection and permission-aware export work |
| M5: workouts | Real session recording and route export | Pause/resume/reboot cases handled; no additive duplication |
| M6: advanced health | Every supported tracker from matrix | Capability-gated real readings; valid mappings; local-only history |
| M7: optional sources | Manual sleep, profile display, reverse summaries; history adapter if feasible | No invented Samsung stages/scores; clear origin |
| M8: hardening | Battery/lifecycle/offline study and handoff | Acceptance matrix completed, gaps disclosed |

This is the complete target scope, not a promise to finish every optional research feature in the first release. Do not stop after M4 if M6 capabilities are available. Estimate delivery effort only after M1; driver/lifecycle failures can change it substantially.

## 15. Verification and acceptance tests

### Automated tests

Protocol: cross-language golden vectors, UTF-8 boundaries, fragmented payloads, maximum lengths, unknown versions, malformed JSON, duplicate fragments, out-of-order frames, timeouts and backpressure.

Security: incorrect peer secret, transcript mutation, altered ciphertext, replay, sequence reset, expired pairing QR and nonce/key reuse guards.

Health: percentage/fraction and units; midnight/DST/timezone/reset; cumulative versus delta; same-time distinct samples; invalid contacts; overlapping passive/workout readings; HRV algorithm fixtures; imported-record echo prevention.

Persistence: kill before/after commit, ACK loss, save-success/receipt-crash window, duplicate batch, outbox migration, deleted records, denied permissions, storage exhaustion and resumable workout routes.

### Physical-device matrix

- Notification delivery with phone locked, app backgrounded, watch screen off and long messages; removal/update and reconnect without duplicate haptics.
- Music on the actual chosen players, supported command changes and screen-off reconnect.
- Steps walk test, actual heart-rate readings, real supported advanced measurements, route recording and Apple Health sample/source inspection.
- Airplane mode with Bluetooth explicitly re-enabled; cellular and Wi-Fi off on both devices. Core local features must function after valid installation/authorization. Use downloaded music; external message delivery is not part of this test.
- Thirty minutes out of range with health collection, then reconnect: pending valid records transfer once and failed export remains visible.
- Twenty-four hours of normal wear with screen locks, range changes and backgrounding; then a multi-day study that includes overnight wear and signing validity.
- Compare baseline watch battery consumption against companion enabled and advanced sessions enabled under comparable usage. Report measurements, not guessed endurance.
- Force-quit, OS restart, existing Android companion nearby, Bluetooth revocation, health permission revocation, battery saver and low storage.
- Start a Samsung Health workout before opening ClassicBridge: existing recording must remain undisturbed. Start another exercise while ClassicBridge records: reconcile its actual ended/superseded state.
- iPhone reboot before first unlock versus locked after first unlock: database receipts, pairing keys and export/reconciliation behave according to their distinct accessibility rules.
- Remove an exported HealthKit record, reinstall either application, partially acknowledge a batch and exhaust the watch quota: verify suppression, repair/replay and visible collection gaps.
- Execute all selected security protocol vectors in both languages and interoperate with real encrypted BLE traffic, including minimum payload size and forced disconnect mid-record.

Suggested engineering targets, subject to M1 measurements: notification arrival-to-watch display p95 under three seconds on a stable connection; music command feedback within one second when player responds; no lost durably committed health records within documented storage limits; no duplicate app-owned HealthKit samples across retries; backlog progresses without starving interactive commands. These are test targets, not platform guarantees.

### Definition of done

Runnable source/build instructions; successful local builds where toolchains exist; protocol/security tests; actual device capability report; per-feature physical test evidence; signing/setup instructions; migration/retention behavior; no product network dependency; every matrix row either implemented with evidence or explicitly blocked with cause. A polished simulator video is not completion evidence.

## 16. Risks and decisions Codex must not gloss over

| Risk | Required response |
|---|---|
| Samsung official iOS pairing absent | Preserve initial setup; prove custom path on this firmware |
| ANCS/AMS inaccessible from app | Record blocker early; no fake generic iOS notification reader |
| Dual-role BLE conflict | Compare actual topologies and commit measured ADR |
| iOS suspension / user force-quit | Persist/resume work; document necessary reopening |
| Samsung advanced SDK restrictions | Baseline builds independently; capabilities and signing visible |
| Sleep/history unavailable locally | Manual/experimental option or optional Android adapter; no fabricated history |
| Data has no correct HealthKit type | Keep it in local history with original units |
| Signing cost/expiry | Document deployment choices before promising maintenance-free use |
| Health counters overlap | Use provenance and interval deduplication |

## 17. Official references

Consult current documentation during implementation. These sources establish platform behavior; architecture, protocol, UI, retention and performance targets in this document are proposed design decisions. Availability on this device pair remains a hardware-test question.

- [S1 — Samsung watch/phone compatibility](https://www.samsung.com/us/support/answer/ANS10004668/)
- [S2 — Apple Notification Center Service specification](https://developer.apple.com/library/archive/documentation/CoreBluetooth/Reference/AppleNotificationCenterServiceSpecification/Specification/Specification.html)
- [S3 — Apple Media Service specification](https://developer.apple.com/library/archive/documentation/CoreBluetooth/Reference/AppleMediaService_Reference/Specification/Specification.html)
- [S4 — Core Bluetooth background processing](https://developer.apple.com/library/archive/documentation/NetworkingInternetWeb/Conceptual/CoreBluetooth_concepts/CoreBluetoothBackgroundProcessingForIOSApps/PerformingTasksWhileYourAppIsInTheBackground.html)
- [S5 — Wear Health Services compatibility and metric semantics](https://developer.android.com/health-and-fitness/health-services/compatibility)
- [S6 — Samsung Sensor SDK access, capabilities and FAQ](https://developer.samsung.com/health/sensor/faq.html)
- [S7 — Samsung sensor data specifications](https://developer.samsung.com/health/sensor/guide/data-specifications.html)
- [S8 — Samsung BIA field definitions](https://developer.samsung.com/health/sensor/api-reference/com/samsung/android/service/health/tracking/data/ValueKey.BiaSet.html)
- [S9 — HealthKit authorization](https://developer.apple.com/documentation/healthkit/authorizing-access-to-health-data)
- [S10 — HealthKit ECG type is read-only](https://developer.apple.com/documentation/healthkit/hkelectrocardiogramtype)
- [S11 — Apple developer account and Personal Team limits](https://developer.apple.com/help/account/basics/about-your-developer-account)
- [S12 — Apple supported iOS capabilities](https://developer.apple.com/help/account/reference/supported-capabilities-ios)
- [S13 — Samsung Health Data SDK and Android history route](https://developer.samsung.com/health/data/overview.html)
- [S14a — HealthKit sync identifier](https://developer.apple.com/documentation/healthkit/hkmetadatakeysyncidentifier)
- [S14b — HealthKit sync version](https://developer.apple.com/documentation/healthkit/hkmetadatakeysyncversion)
- [S15 — Wear Health Services permissions](https://developer.android.com/health-and-fitness/health-services/permissions)
- [S16 — Wear OS Data Layer availability](https://developer.android.com/training/wearables/data/overview)
- [S17a — Core Bluetooth ANCS connection option](https://developer.apple.com/documentation/corebluetooth/cbconnectperipheraloptionrequiresancs)
- [S17b — ANCS authorization state](https://developer.apple.com/documentation/corebluetooth/cbperipheral/ancsauthorized)
- [S18 — ExerciseClient ownership and supersession](https://developer.android.com/reference/androidx/health/services/client/ExerciseClient)
- [S19 — HealthKit database accessibility](https://developer.apple.com/documentation/healthkit/hkerror/errordatabaseinaccessible)
- [S20 — Deprecated Health Platform API](https://developer.android.com/health-and-fitness/health-services/health-platform)
- [S21 — Noise Protocol Framework](https://noiseprotocol.org/noise.html)

## 18. Copy-and-paste starting instruction

> Build ClassicBridge using this blueprint as the project specification. Start by inspecting the workspace and toolchains, scaffolding native iOS and Wear OS projects, and implementing the M0/M1 hardware spikes. Use public APIs only and keep the default runtime Bluetooth-only, local and subscription-free. Do not assume ANCS/AMS access, permanent background execution, Samsung history access, free signing capabilities or advanced tracker support. Implement every verified feature and expose truthful status for every remaining capability. Continue through the complete milestone plan, including supported advanced health data. Deliver source, build/install steps, tests, capability evidence and a concise list of physical tests requiring my devices. If you cannot access the devices or a Mac, implement and test all independent components, provide exact hardware test steps and do not claim device validation. Do not add a cloud service to work around a platform restriction.
