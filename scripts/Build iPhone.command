#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
export PATH="$HOME/.cargo/bin:$HOME/.local/bin:/opt/homebrew/bin:/usr/local/bin:$PATH"
if [[ -z "${DEVELOPER_DIR:-}" && -d /Applications/Xcode.app/Contents/Developer ]]; then
    export DEVELOPER_DIR=/Applications/Xcode.app/Contents/Developer
fi
if ! xcrun --sdk iphoneos --show-sdk-path; then
    echo "Finish installing Xcode and open it once to complete setup with iOS support."
    exit 1
fi
bash scripts/build-native-ios.sh
# Keep the owner's signing selections in a project already configured in Xcode.
if [[ ! -f apps/ios/Annex.xcodeproj/project.pbxproj ]]; then
    (cd apps/ios && xcodegen generate)
fi
for configuration in Debug HealthKitDebug; do
    xcodebuild -project apps/ios/Annex.xcodeproj -scheme Annex -configuration "$configuration" \
        -destination 'generic/platform=iOS' -derivedDataPath .local/DerivedData \
        CODE_SIGNING_ALLOWED=NO build
done
echo "Device builds succeeded. In Xcode select the Annex target and set your team"
echo "and unique bundle ID in Signing & Capabilities. Select your iPhone and press Run."
open apps/ios/Annex.xcodeproj
