# Annex

Connect a Galaxy Watch to an iPhone over Bluetooth. Annex saves new health readings on your phone, shows iPhone notifications on your watch, and lets you control supported music players. No Annex account or cloud service is required.

**Download the public preview** from **Releases** on this repository’s GitHub page. Open the newest preview and expand **Assets** for the APK, IPA, checksums and licenses.

| Device | File | Installation |
| --- | --- | --- |
| Wear OS | Signed APK | Install with Android Platform Tools over Wi-Fi. |
| iPhone | Unsigned IPA | Sign with your own Apple Account using a compatible sideloading tool. |

Neither package requires compiling source. You’ll need a computer for setup. Once installed, skip to [Pairing](#pairing). For local builds, follow the Mac instructions below.

[Build from source](#build-from-source) · [Pairing](#pairing) · [Daily use](#daily-use) · [Troubleshooting](#troubleshooting)

## Build from source

### Requirements

| What you need | Details |
| --- | --- |
| Galaxy Watch | An already configured Wear OS watch with an ARM processor and Android API 30 or later. Annex does not replace initial Samsung setup, which may require an Android phone. |
| iPhone | iOS 17 or later, Bluetooth, a camera for pairing, and a cable to connect to your Mac. |
| Mac | Xcode with support for your iPhone’s iOS version, an Apple Account for signing, and the build tools below. |
| Network | Internet access for downloads and signing. Put the Mac and watch on the same Wi-Fi network for installation. |

**Device labels.** After pairing, Annex shows the watch model in Overview and the phone model under Link. The apps exchange hardware model labels over their authenticated connection. Unknown models may display a generic label or a manufacturer model code. Sensor availability varies.

### 1. Prepare your Mac

1. Install [Xcode](https://developer.apple.com/xcode/), open it once, and finish installing iOS support. Add your Apple Account in **Xcode → Settings → Accounts**.
2. Install [XcodeGen](https://github.com/yonaskolb/XcodeGen) 2.44.1 or later, [Rust via rustup](https://rustup.rs/), [JDK 17](https://adoptium.net/temurin/releases/?version=17), and [Python 3](https://www.python.org/downloads/macos/). The repository pins Rust 1.96.1. The build scripts add the required Rust targets.
3. Install [Android Studio](https://developer.android.com/studio). In **SDK Manager → SDK Tools**, install **Android SDK Command-line Tools (latest)**. Note the Android SDK location.
4. Copy the HTTPS clone URL from **Code** on GitHub. Open Terminal and run the commands below. If your SDK is elsewhere, change the first line. Review the Android licenses when prompted.

```bash
export ANDROID_HOME="$HOME/Library/Android/sdk"
export JAVA_HOME="$(/usr/libexec/java_home -v 17)"
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"

sdkmanager "platform-tools" "platforms;android-36" "build-tools;35.0.0" "ndk;27.2.12479018"
printf "Paste the repository HTTPS URL and press Return: "
read -r ANNEX_URL
git clone "$ANNEX_URL" annex
cd annex
```

Keep this Terminal window open. Run the remaining commands from the repository root. If you start a new shell, repeat the three `export` lines and return to the `annex` directory.

### 2. Install Annex on the watch

Build the shared Bluetooth security library first, then the optimized Wear OS app. The baseline build works without the optional Samsung sensor SDK.

```bash
bash scripts/build-native-android.sh
bash apps/wear/gradlew -p apps/wear :app:assembleBaselineDebug -PrequireNative=true -PoptimizeWatch=true
```

Wait for **BUILD SUCCESSFUL** before continuing.

1. On the watch, open **Settings → About watch → Software information** and tap **Software version** repeatedly until Developer options appear. Menu names vary by watch. See the [Wear OS debugging guide](https://developer.android.com/training/wearables/get-started/debugging).
2. In **Developer options**, enable **ADB debugging** and **Wireless debugging**. Connect the watch and Mac to the same Wi-Fi network.
3. Run the installer in Terminal.

   ```bash
   bash "scripts/Install Watch.command"
   ```

4. On the watch, choose **Wireless debugging → Pair new device**. Enter the **pairing IP address and port** in Terminal, then the temporary code when prompted. If this Mac is already paired, press Return at the pairing address prompt.
5. Go back to the main **Wireless debugging** screen. Enter its **connection IP address and port** in Terminal. The port usually differs from the pairing port.
6. Check the model shown by the installer and type `y` to install. Once Annex opens, turn off wireless debugging.

This pairs your Mac with the watch for installation only. You’ll pair the two Annex apps separately below.

### 3. Install Annex on the iPhone

Connect your unlocked iPhone to the Mac and trust the computer when prompted. Run the following command to build the native framework, generate the Xcode project, and open it.

```bash
bash "scripts/Build iPhone.command"
```

The script checks both configurations without signing them. Finish installation in Xcode.

1. Select the **Annex** project, then the **Annex** app target. Open **Signing & Capabilities**.
2. Enable **Automatically manage signing**, choose your team, and enter a unique bundle identifier such as `com.yourname.annex`. Replace `yourname` with your own identifier.
3. Select the **Annex** scheme for local history and choose your physical iPhone as the destination. Click **Run** or press **⌘R**.
4. If prompted, enable **Settings → Privacy & Security → Developer Mode** on the iPhone. Complete any restart and run again. If iOS asks you to trust the developer, go to **Settings → General → VPN & Device Management** and verify your own developer account.
5. Open Annex and allow Bluetooth access. Allow camera access when scanning the watch QR code.

For help, see [Apple’s device setup guide](https://developer.apple.com/documentation/xcode/running-your-app-on-simulated-or-physical-devices). The optional **AnnexHealth** scheme requires a signing team with HealthKit support. The default **Annex** scheme stores readings in the app’s local history.

## Pairing

Keep the devices nearby with Bluetooth enabled. Leave both apps open during first pairing.

| Step | Device | Action |
| --- | --- | --- |
| 1 | Watch | Open **More → Settings → Permissions → Bluetooth** and grant access. |
| 2 | Watch | Open **More → Link → Start bridge**, then tap **Pair iPhone**. |
| 3 | iPhone | Open **Connect → Scan watch QR** and scan the code on the watch. |
| 4 | Watch | Tap **Confirm this iPhone** within two minutes. |
| 5 | Both | Look for **Connected** on the watch and **Health transport → ready** in the iPhone’s **Overview**. |

Keep the QR code private. If it expires, generate a fresh one. You don’t need a new QR code for normal reconnections.

## Daily use

### Start health tracking

**Granting permissions alone does not start tracking.** Complete these steps on the watch.

1. In **More → Settings → Permissions**, allow **Activity**. For heart rate, allow **Heart rate** first, then **Background health**.
2. In **Health → Tracking options**, select **Steps**, **Distance**, **Floors**, **Heart rate**, and **Daily calories** as desired. The watch supplies only the metrics it supports.
3. Return to **Health** and tap **Start tracking**. If a permission prompt interrupts the action, grant access and tap it again. **Stop tracking** appears when tracking is enabled.
4. Wear the watch and tap **Health → Heart rate** for a first reading. Check **Recent readings** on the watch, then **Overview** and **Health** on the iPhone.

Annex collects new readings. It does not import your existing Samsung Health history. Passive readings arrive in batches, so the two screens may update at different times.

### Sync with the iPhone locked

Leave the watch bridge running and Bluetooth enabled on both devices. You can lock the iPhone or switch apps. Avoid swiping Annex away in the app switcher. After restarting the phone, unlock it once.

If you leave Bluetooth range, the watch queues pending readings. Annex attempts to reconnect and send them when you return. Timing depends on the watch sensors and iOS background scheduling. **Settings → Disconnect** on the iPhone pauses automatic reconnection.

### Notifications and music

1. On iPhone, enable **Connect → Notifications and music** and approve the system sharing prompts.
2. On the watch, allow **More → Settings → Permissions → Notifications**.
3. Send a test notification to the iPhone and check **Inbox** on the watch. Start playback on the iPhone and open **Music** on the watch to try the controls.

Health sync can work even when notification sharing or music controls are unavailable.

## Troubleshooting

| Symptom | What to try |
| --- | --- |
| The watch installer cannot connect | Check Wi-Fi and reopen Wireless debugging. Use the current connection port, which can change. Use the pairing port only for the initial code exchange. |
| The watch reports a missing native library | Rebuild the Android native library, then rebuild and reinstall the APK using step 2. |
| Android rejects an update with a signing mismatch | Use the original signing key. Uninstalling can erase local history. See [Mac installation notes](docs/MAC-TEST.md) for a separate test installation. |
| iOS cannot verify or launch the app | Check internet access, Developer Mode, and signing in Xcode. If provisioning has expired, run the app again with the same team and bundle identifier. |
| The watch stays disconnected | Check **More → Link** and start the bridge if stopped. On iPhone, tap **Connect → Connect / retry**. Try pausing **Notifications and music** to isolate health sync. |
| Health history is empty | Check tracking is active, review permissions and selected metrics, and take a new heart-rate reading. Check for **ready** on iPhone and allow time for the next batch. |

## Development and privacy

Annex uses SwiftUI on iPhone, Kotlin and Compose on Wear OS, and a shared Rust core for authenticated Bluetooth communication. Health records stay on your devices unless you choose to export them. Keep health files, pairing codes, notification contents, and signing credentials out of public issues.

- [Build options and optional Samsung SDK](docs/SETUP.md)
- [Device test checklist](docs/DEVICE_TESTS.md)
- [Bluetooth protocol](protocol/README.md) and [architecture decisions](docs/adr/001-bluetooth-topology.md)
- [MIT license](LICENSE) and [third-party notices](THIRD_PARTY_NOTICES.md)
