# Annex implementation status

See [setup](SETUP.md) for build requirements and [device tests](DEVICE_TESTS.md) for hardware verification. Keep device-specific results private.

## Implemented in source

- Native Wear OS Compose application and reproducible Gradle wrapper, pinned dependencies/locks, baseline and Samsung flavors that compile without proprietary artifacts.
- Native SwiftUI iPhone source and XcodeGen configuration, distinct local-history and HealthKit configurations, protected SQLite migrations, local history, real-sample charts, manual weight/height/sleep, full-history JSON export, redacted diagnostics and owner-controlled local deletion/unpairing.
- Watch GATT custom host and iPhone central/restoration, explicit ANCS OS authorization probe, minimum-ATT fragmentation, bounded reassembly, guarded permission revocation and independent path statuses.
- Shared Snow-backed Noise library, JNI/C ABI, owner-confirmed expiring QR trust, Keystore/Keychain storage, ordered authenticated READY/session/sequence handling. Independent security review remains open.
- ANCS event/attribute/app-label parsing, added/modified/removed session semantics, bounded queues, phone actions with real labels, local dismissal, initial-snapshot haptic suppression, quiet hours, mute-current-app/unmute UI and persisted app filters.
- AMS supported commands, player/track state, truncated metadata write/read serialization, stale state on disconnect and no deferred media command replay.
- Health Services passive/measure/exercise census and supported-metric capture, source-labeled daily totals, bounded heart measurement, transactional local measurements/outbox, per-item ACK/quarantine/retries, retained replay, migration 1→2, capture/retention/budget controls, default 100 MiB storage/gap behavior and persisted boot-specific UTC mapping with clock-change gaps.
- App-owned walking/running workout capture with foreground lifecycle, current-owner checks, unknown-owner refusal, pause/resume/end, partial-ended reasons, reported active duration and explicitly enabled local GPS points. Workout totals are not independently exported as overlapping additive samples.
- Independent HealthKit quantity/manual-sleep/workout source adapter, source sync identities/versions, durable attempt UUID before save, per-revision jobs/receipts, protected-store deferral, bounded retry backoff and anchored deletion suppression/selected re-export.
- Optional Samsung adapter source for actual documented SpO₂, temperature and heart/IBI trackers. Separate module is excluded by default and has not been compiled without the proprietary artifact.
- One capability row for every registered metric and notification/media/transport/lifecycle/optional path, with SDK-reported support separate from measured working state.

## Verification and remaining work

Run the repository checks and the [cross-platform tests](MAC-TEST.md) before distributing a build. Check native packaging and signing separately. Validate notification delivery, background reconnection, sensor coverage and battery use on each target device pair. Automated checks cannot establish hardware compatibility.

Review native dependencies and authentication before production deployment. Test data migrations, storage exhaustion, crash recovery, replay and deletion. Validate HealthKit mappings and advanced Samsung sensors separately with the relevant entitlements and SDK. Keep unverified trackers disabled.
