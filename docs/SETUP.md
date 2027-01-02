# Build and install Annex

Preserve the owner's existing watch setup, pairing and health data. Do not factory-reset, uninstall to work around signing errors, clear databases, or install over a differently signed application without an explicit data-preservation plan.

## Android development host

Required: JDK 17, Android command-line tools/Studio, platform 36, build-tools 35.0.0, NDK 27.2.12479018 for the shared core, Rust 1.96.1, Node 22.16+ for development checks. Gradle 8.13, AGP 8.13.2, Kotlin 2.1.21 and individual dependencies are pinned; lockfiles and wrapper JAR are committed. Choose the Rust toolchain independently of the physical watch's Android API level.

On Windows, set JAVA_HOME to the JDK 17 installation and ANDROID_HOME to the Android SDK directory before running these commands.

```powershell
& "$env:ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager.bat" 'platforms;android-36' 'build-tools;35.0.0' 'ndk;27.2.12479018'
apps/wear/gradlew.bat -p apps/wear :core:test :app:assembleBaselineDebug :app:lintBaselineDebug
```

For encrypted transport, run `scripts/build-native-android.ps1` on a permitted host, or `bash scripts/build-native-android.sh` on Linux/macOS. Both build arm64-v8a and armeabi-v7a; inspect the actual watch's ABI instead of assuming one from its marketing name. Include both native libraries for authenticated sync.

After native build:

```powershell
apps/wear/gradlew.bat -p apps/wear :app:assembleBaselineDebug
& "$env:ANDROID_HOME/platform-tools/adb.exe" devices -l
& "$env:ANDROID_HOME/platform-tools/adb.exe" -s WATCH_SERIAL shell getprop ro.product.model
& "$env:ANDROID_HOME/platform-tools/adb.exe" -s WATCH_SERIAL shell getprop ro.build.version.sdk
& "$env:ANDROID_HOME/platform-tools/adb.exe" -s WATCH_SERIAL shell getprop ro.product.cpu.abilist
& "$env:ANDROID_HOME/platform-tools/adb.exe" -s WATCH_SERIAL install -r apps/wear/app/build/outputs/apk/baseline/debug/app-baseline-debug.apk
```

Replace WATCH_SERIAL with the explicitly selected watch serial. Enable the watch's documented developer/debug options; initial watch setup may still require a compatible Android phone. This project does not replace Samsung setup firmware. ADB-over-Wi-Fi is installation/debugging only; runtime remains Bluetooth.

Open Annex on the watch. In Settings grant Bluetooth, activity and notification permissions when enabling each feature. Heart rate is separate; background heart capture requests the additional background grant separately after the foreground grant. API 36 uses granular health permissions; API 35 and below use legacy body sensors. Routes require precise location and are opt-in. Approximate-only location keeps route recording unavailable while other workouts remain usable.

Enable passive capture, run the capability census and perform a real heart measurement. Without the native library, these local operations work but **Start bridge** reports the missing security core. No readings are generated to fill the history screen.

## Optional Samsung variant

Acquire Samsung Health Sensor SDK v1.4.1 through [Samsung's official page](https://developer.samsung.com/health/sensor/overview.html) under its applicable terms. Put the API jar at:

`apps/wear/samsung/libs/samsung-health-sensor-api-1.4.1.jar`

The artifact is intentionally ignored and not redistributed. The optional module has not been compiled here because the artifact was not supplied. Check the SDK's actual jar name and API against the adapter before device testing.

```powershell
apps/wear/gradlew.bat -p apps/wear -PenableSamsungSdk=true :app:assembleSamsungDebug --write-locks
```

Without that property, **both** baseline and SamsungDebug packaging remain buildable and show the SDK as unavailable. A Samsung-named flavor alone never claims a real adapter was included. With it, the optional module deliberately errors clearly if the artifact is absent. Samsung developer mode/policy authorization is a device step; public distribution has separate partnership requirements. No policy exception is silently assumed.

The current optional adapter enables bounded SpO₂, temperature and heart/IBI sessions only. BIA needs profile input and tracker-specific collection; raw streams need the disabled raw-recording/chunk pipeline; sweat loss needs the SDK's workout/profile contract. Those are explicit unfinished adapters, not unsupported hardware claims.

## iPhone / macOS

Use a Mac with Xcode supporting the actual installed iOS version, Rust and XcodeGen 2.44.1 (project's pinned generation version/minimum). The selected iOS API floor is 17.0. Install the named XcodeGen release from its official repository or use a compatible reviewed newer version and record that change.

```sh
cargo test --workspace --locked
bash scripts/build-native-ios.sh
cd apps/ios
xcodegen generate
open Annex.xcodeproj
```

The native script builds a device arm64 library and a universal arm64/x86_64 simulator library, then creates AnnexCore.xcframework with its C module. Generated frameworks and Xcode projects are ignored; regeneration is reproducible from source. Existing generated frameworks are moved to `.local` instead of recursively removed.

Select your signing team and unique bundle ID. **Annex** uses local history with no HealthKit entitlement; its export UI explains the configuration. **AnnexHealth** uses the actual HealthKit adapter and entitlement. Enable HealthKit on the signing team and test installation before promising it. Apple free Personal Team provisioning expires and capability availability varies; paid membership may be needed. Signing cost is separate from Annex (which has no subscription). See the blueprint's official signing references.

To build without signing or run simulator tests:

```sh
make build-ios
xcodebuild -project apps/ios/Annex.xcodeproj -scheme Annex -showdestinations
make test-ios  # default destination is iPhone 16; edit/override for an installed simulator
```

Simulator tests never request authorization or write to a real HealthKit store. Native interoperability tests use synthetic keys. SQLite tests create isolated temporary databases.

## Pair and perform the first hardware experiment

1. Build native libraries, install both applications and record actual devices/OS/signing/capabilities in `docs/hardware-test-report.json` (copy the template).
2. On the watch grant Bluetooth permissions, tap Start bridge and Pair iPhone. On iPhone open Connect and scan the private QR. Keep the watch pairing screen visible. QR expires after two minutes.
3. Confirm the iPhone on the watch when prompted. Only after authenticated confirmation should health transport become ready. Reject/cancel must never send health data.
4. Authorize iOS notification sharing when the OS offers it. The phone's ANCS authorization result is separate from watch subscriptions and delivery. Check watch Notifications and Music statuses independently.
5. Enable watch passive capture/measure a real value. Confirm the iPhone stores it and the watch outbox acknowledges it. Disconnect/reconnect and ensure the same ID/revision is not duplicated.
6. In AnnexHealth choose Health permissions explicitly. Inspect each record's export state and source in Apple Health. Local history works when a type is denied or has no exact mapping.
7. Complete [device tests](DEVICE_TESTS.md). Stop claiming compatibility if any critical gate remains open. Reopen either app manually when required; force-quit/reboot recovery is not guaranteed by source code or restoration identifiers.

## Data operations

iPhone Settings offers separate redacted diagnostics and an owner-requested health JSON file. Health export streams all retained nondeleted measurements; the on-screen history is the latest 500. Keep health exports private. Local deletion preserves transport receipts and tombstones so lost-ACK replay cannot resurrect the deletion; it does not delete Apple Health records. Unpairing retains history and revokes app trust, while OS Bluetooth bonds/sharing are removed separately in system Settings.

Watch Settings can replay retained acknowledged data after repairing a new iPhone database. Records already pruned from both devices cannot be recovered without an owner-managed export. No cloud backup or recovery service is implied.
