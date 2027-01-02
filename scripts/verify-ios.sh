#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
[[ "$(uname -s)" == Darwin ]] || { echo 'Run this verification on a Mac with Xcode.'; exit 1; }
command -v xcodegen >/dev/null || { echo 'Install XcodeGen (minimum 2.44.1), then rerun.'; exit 1; }
bash scripts/build-native-ios.sh
(cd apps/ios && xcodegen generate)
simulator_id=$(xcrun simctl list devices available -j | python3 -c 'import sys,json; devices=json.load(sys.stdin)["devices"]; phones=[d for values in devices.values() for d in values if d.get("isAvailable") and "iPhone" in d["name"]]; assert phones, "Install an iOS Simulator runtime in Xcode"; print(phones[0]["udid"])')
destination="platform=iOS Simulator,id=$simulator_id"
result=".local/AnnexTests-$(date +%s).xcresult"
for configuration in Debug HealthKitDebug; do
  xcodebuild -project apps/ios/Annex.xcodeproj -scheme Annex -configuration "$configuration" -destination "$destination" -derivedDataPath .local/DerivedData CODE_SIGNING_ALLOWED=NO build
done
xcodebuild -project apps/ios/Annex.xcodeproj -scheme Annex -configuration Debug -destination "$destination" -derivedDataPath .local/DerivedData -resultBundlePath "$result" CODE_SIGNING_ALLOWED=NO test
echo "XCTest results: $result"
echo 'Simulator verification does not establish signing, physical BLE, sensors or HealthKit availability.'
