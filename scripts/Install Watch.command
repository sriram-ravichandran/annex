#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
export PATH="${ANDROID_HOME:-$HOME/Library/Android/sdk}/platform-tools:$PATH"
apk=apps/wear/app/build/outputs/apk/baseline/debug/app-baseline-debug.apk
python3 scripts/assert-native-apk.py "$apk"
command -v adb >/dev/null || { echo "Install Android platform-tools first."; exit 1; }

echo "Connect your watch and Mac to the same Wi-Fi. On the watch, open"
echo "Developer options → Wireless debugging → Pair new device."
echo "Enter the pairing address with its port, e.g. 192.0.2.10:34567."
read -r -p "Pairing address (Return if already paired): " pair
address='^[0-9]{1,3}(\.[0-9]{1,3}){3}:[0-9]{1,5}$'
if [[ -n "$pair" ]]; then
    [[ "$pair" =~ $address ]] || { echo "Expected IPv4:port."; exit 1; }
    adb pair "$pair"
fi
echo "Return to the watch's Wireless debugging screen. Use its main address"
echo "and connection port, which is usually different from the pairing port."
read -r -p "Connection address (IPv4:port): " watch
[[ "$watch" =~ $address ]] || { echo "Expected IPv4:port."; exit 1; }
adb connect "$watch"
for i in {1..15}; do
    if [[ "$(adb -s "$watch" get-state 2>/dev/null)" == device ]]; then break; fi
    sleep 1
done
if [[ "$(adb -s "$watch" get-state 2>/dev/null)" != device ]]; then
    echo "Watch unavailable. Check Wi-Fi and the connection port."
    exit 1
fi
features=$(adb -s "$watch" shell pm list features)
[[ "$features" == *"feature:android.hardware.type.watch"* ]] || { echo "This device is not a watch."; exit 1; }
model=$(adb -s "$watch" shell getprop ro.product.model)
read -r -p "Install Annex on $model at $watch? [y/N] " answer
[[ "$answer" == y || "$answer" == Y ]] || exit 0
package=app.annex.wear
if ! result=$(adb -s "$watch" install -r "$apk" 2>&1); then
    echo "$result"
    alternate=.local/mac/alongside-build/outputs/apk/baseline/debug/app-baseline-debug.apk
    if [[ "$result" != *INSTALL_FAILED_UPDATE_INCOMPATIBLE* || ! -f "$alternate" ]]; then
        echo "Install failed. Keep any existing installation and its data."
        exit 1
    fi
    echo "This build cannot replace the old one. Annex Test uses separate storage"
    echo "and leaves your old app and history in place. Stop the old bridge before pairing."
    read -r -p "Install Annex Test alongside it? [y/N] " answer
    [[ "$answer" == y || "$answer" == Y ]] || exit 0
    python3 scripts/assert-native-apk.py "$alternate"
    adb -s "$watch" install -r "$alternate"
    package=app.annex.wear.mactest
fi
adb -s "$watch" shell am start -n "$package/app.annex.wear.MainActivity"
echo "In Annex, open More → Link and start the bridge. Choose Pair iPhone only for first setup."
echo "Wireless debugging can now be turned off."
