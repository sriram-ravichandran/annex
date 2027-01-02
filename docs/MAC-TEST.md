# Test Annex on a Galaxy Watch and iPhone

## Watch

1. Keep your existing watch setup. Connect the Mac and watch to the same Wi-Fi network. On the watch, enable Developer options, ADB debugging and Wireless debugging.
2. In Finder, open the Annex folder, then open `scripts/Install Watch.command`. On the watch choose **Pair new device**. Enter the pairing address and port in Terminal, then the temporary code when ADB asks. Skip the pairing address if this Mac is already paired.
3. Return to the main Wireless debugging screen and enter its connection address and port. Check the model before you approve the installation. If Android refuses to replace a differently signed build and the alternate APK exists, the installer offers **Annex Test** as a separate app. It starts with empty storage. Stop the old bridge before pairing the test app. The installer never uninstalls the original app.
4. Turn off wireless debugging when done. The installed APK is `apps/wear/app/build/outputs/apk/baseline/debug/app-baseline-debug.apk`. Both debug variants use the same application ID. The proprietary Samsung sensor SDK is absent, so use the baseline build.

See [Google’s Wear OS debugging guide](https://developer.android.com/training/wearables/get-started/debugging).

### Test watch responsiveness

Build the optimized APK for on-device use after building the native libraries. This command uses the same application ID and local signing key as the regular debug build. It replaces the APK at the path above, runs R8 and disables debugger attachment. Omit `-PoptimizeWatch=true` to rebuild for debugging.

```sh
bash apps/wear/gradlew -p apps/wear :app:assembleBaselineDebug -PrequireNative=true -PoptimizeWatch=true
```

For a repeatable scroll test on the paired watch, install this APK and run the commands below. Set `WATCH` to the connected ADB address. The first command precompiles Annex on the watch. Between the last two commands, scroll the same menu up and down twice.

```sh
adb -s "$WATCH" shell cmd package compile -m speed -f app.annex.wear
adb -s "$WATCH" shell dumpsys gfxinfo app.annex.wear reset
adb -s "$WATCH" shell dumpsys gfxinfo app.annex.wear
```

## iPhone

Open Xcode once to finish setup with iOS support. Use `scripts/Build iPhone.command` to rebuild the native framework and both iPhone configurations. The script opens `apps/ios/Annex.xcodeproj` after building. These command-line builds are unsigned.

1. In Xcode, add your Apple Account. In **Annex → Signing & Capabilities**, select your team and a unique bundle identifier. Keep automatic signing enabled. XcodeGen regeneration can replace signing changes.
2. Start with the **Annex** scheme for local history. Connect and trust your iPhone, enable Developer Mode if prompted, choose it as the destination and press **Run**. Use **AnnexHealth** later with a team that supports HealthKit.
3. On the watch, open Annex → More → Settings → Permissions → Bluetooth. Under **More → Link** choose **Start bridge**, then **Pair iPhone**. On iPhone choose **Connect → Scan watch QR**. Confirm on the watch within two minutes.
4. Grant the desired watch permissions. Open **Health → Start tracking** to register passive collection. Granting permissions alone does not start capture. Use **Health → Heart rate** for a live reading, check the iPhone history and watch pending count, then disconnect and reconnect. Verify the same reading appears once. Test notifications and media separately using the [device checklist](DEVICE_TESTS.md).

See [Apple’s device setup guide](https://developer.apple.com/documentation/xcode/running-your-app-on-simulated-or-physical-devices).

## Reconnect a paired watch

Start the watch bridge if it stopped. On the iPhone, open **Connect → Connect / retry**. Look for **Connected** on the watch and **ready** on the iPhone. A normal reconnect uses the saved pairing. Only scan a new QR when setting up trust again.

If two authenticated sessions end in under a minute each, Annex tries syncing with **Notifications and music** paused. After four rapid retries, the iPhone waits one minute before trying again. A paired watch can be rediscovered after returning to range. Use Disconnect to stop automatic reconnection. Once the link is stable, use **Connect → Notifications and music** to try both services again. To display watch alerts, allow **Annex → More → Settings → Permissions → Notifications** on the watch.

## Rebuild from a fresh checkout

Install the dependencies in [Setup](SETUP.md) and use a Mac with Xcode and iOS support. Run these commands from the project root.

```sh
bash scripts/build-native-android.sh
bash apps/wear/gradlew -p apps/wear :app:assembleBaselineDebug
bash apps/wear/gradlew -p apps/wear -I "$PWD/scripts/alongside.gradle" :app:assembleBaselineDebug
bash scripts/test-mac-interop.sh
bash "scripts/Build iPhone.command"
```

The third command builds the optional parallel install for a watch that already has a differently signed APK. The local interop test uses synthetic data and the locked Kotlin dependency versions.
