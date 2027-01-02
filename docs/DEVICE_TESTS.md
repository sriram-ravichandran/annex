# Physical acceptance checklist

Record physical results separately from unit tests. Record actual timestamp, device model, OS build, SDK, signing team, permissions, public-API configuration, exact status/error code and a redacted evidence file for every result. Use the report template and update capability rows only after observation. No notification bodies, health values, coordinates, QR contents, identifiers that are secrets, or full application databases belong in routine diagnostics.

## Gate A: installation and independence

- Record watch model, firmware, Android API, ABI and Health Services version with ADB/getprop; record iPhone model/iOS and Xcode/signing team on the Mac. Preserve existing Samsung setup.
- Install standalone APK and both relevant iOS configurations with normal signing. Local-history build must run without HealthKit entitlement. HealthKit build must validate its actual capability.
- Disconnect the existing Android companion. Launch watch app, collect a real baseline sample and turn the screen off. Confirm continued capture in local Room history/outbox and record gaps if not delivered.
- Check manifest/APK permissions: no INTERNET. Inspect for network SDK initialization. Do not install a mandatory third-party sync app.

## Gate B: independent paths

- Pair by two-minute QR. Wrong secret/expired QR/cancelled owner confirmation must fail. No health can pass before both encrypted READY messages.
- Restart the iPhone app with the watch bridge running. Check that a restored Bluetooth link completes a single fresh handshake and still transfers authenticated messages after a minute. Repeat with **Notifications and music** off, then on. Check for repeated disconnects, stale frames and duplicate subscriptions.
- Observe iPhone custom connection and explicit `ancsAuthorized` updates. List actually discovered watch-hosted and iPhone system services, separately.
- Check ANCS Data Source/Notification Source subscriptions, authorization/bonding behavior and actual notification reception. A service UUID or authorization alone does not pass the test.
- Test title/message emoji and long fragmentation, added/modified/removed events, removal while attributes are pending, reconnect pre-existing snapshots without duplicate haptics, quiet hours, disabled watch notification permission and DND/Focus.
- Test phone-side actions only with advertised flags/actual labels. Local dismissal must not fabricate a phone action. No typed reply UI exists.
- Test AMS initial/changed supported commands and truncated metadata. Use the actual chosen music players, local downloaded music, player switching, no player and headphones. Compare write delivery with actual playback-state feedback; never treat the write alone as execution proof.
- Commit a real authenticated health record and receive its per-item durable ACK. Interrupt ciphertext mid-record; reconnect must re-handshake and retransmit stable record IDs.
- If reverse GATT fails, record its exact status, close that experiment and test a documented alternate configuration. Do not loop on the same configuration or build a fake system notification server.

## Gate C: lifecycle/protected data

Test each path separately under: iPhone lock; app background; OS suspension; user force-quit; Bluetooth off/on; 30 minutes out of range; watch screen off; both reboots; battery saver; existing Android companion nearby. Record where manual reopening is necessary.

Reboot iPhone and test before first unlock versus locked after first unlock. Key/storage unavailability must leave watch records pending. HealthKit locked reads should wait without being called permission denial; ingestion/export status remains separate. Revoking Bluetooth/activity/heart/notification/location permission must not crash or erase history.

Reinstall either app only after exporting/preserving data and using an explicit test installation. Check new installation identity, repair/re-pair, retained replay and irrecoverable pruned history disclosure. Do not use `adb uninstall` or factory resets as a routine debugging shortcut on the owner's installation.

## Gate D: health census and correctness

- Query passive/measure/exercise support and capture one actual reading for each claimed capability. Keep SDK-reported support separate from verified measurement.
- Walk a measured step interval. Ensure delta steps are exported once, daily counters stay display-only, passive/workout additive overlap is not exported twice, and midnight/DST/timezone/reboot/reset behavior has visible gaps rather than negative or repeated totals.
- Check HR sensor availability/contact, timestamps/clock uncertainty and quality. There is no minimum-HR resting inference or unvalidated HRV export.
- Start a Samsung Health workout first: Annex must refuse to take over. Start another recorder during an Annex workout and verify actual ended/superseded reason. Test pause/resume, process recreation and reboot partial-session finalization.
- Enable location deliberately. Check local route points only while own route-enabled workout runs; deny precise location and confirm routes stop while other features remain available. HealthKit route export is disabled pending relationship/idempotence implementation and validation.
- Acquire/compile Samsung module, grant the appropriate permissions/policy/developer mode and run a capability census. Test real bounded SpO₂, temperature and heart/IBI sessions. For every other matrix tracker, record the SDK blocker or complete its tracker adapter and real readings before changing capability state. Skin temperature/body water/BMR/ECG remain local; do not force similar HealthKit types.
- Inspect Apple Health sample source/unit for every enabled mapping. Fractions, authentic lean mass, user-entry origin and manual sleep must retain semantics. Daily total calories never become active energy; raw ECG never becomes an HK ECG sample.
- Deny selected HealthKit types. Data must remain local with waiting-permission/unsupported status. Do not infer read denial from empty queries.

## Gate E: reliability and mixed workload

- Collect while out of range for 30 minutes; reconnect and verify each committed record transfers once. Drop an ACK, partially acknowledge a batch, reject one item, defer another and exhaust retry limits. No pending record may be silently deleted.
- Kill iPhone before/after SQLite commit and after HealthKit save but before local receipt. Verify receipt deduplication, UUID-before-save tracking and same sync identifier/version on retry. Test actual quantity/workout replacement semantics; do not generalize to routes.
- Delete an exported current record in Apple Health with authorized reconciliation. Confirm persistent suppression, then explicitly re-export that selected record. Deleting an old corrected revision must not suppress a newer revision. Local deletion/ACK replay must not recreate local history.
- Fill watch storage with synthetic test-owned data on a separate test installation. Warn at 80%, retain unacknowledged baseline records, halt affected collection at hard cap and later commit an explicit capture gap. Raw sessions are disabled in this build.
- Receive notifications and issue media commands while backlog and workouts run. Measure p95 latency, dropped samples and actual battery consumption. Targets from the blueprint remain targets until measured.
- Disable cellular/Wi-Fi on both devices, enable Bluetooth explicitly in airplane mode and use downloaded music. Local features must work after installation/authorization. External online notification delivery is outside this offline test.
- Run 24 hours, then a multi-day/overnight study including signing validity. Compare baseline battery with bridge and advanced sessions under similar use. Do not estimate endurance from simulator behavior.

Only mark a feature `verifiedWorking: true` with a timestamp and evidence path. Re-run affected tests after firmware, SDK, signing or topology changes. Keep failed attempts and exact blockers; “not tested” must never be rewritten as “unsupported.”
