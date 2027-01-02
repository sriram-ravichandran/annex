#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
[[ "$(uname -s)" == Darwin ]] || { echo 'iOS build requires macOS and Xcode.'; exit 1; }
if [[ -z "${DEVELOPER_DIR:-}" && -d /Applications/Xcode.app/Contents/Developer ]]; then
  export DEVELOPER_DIR=/Applications/Xcode.app/Contents/Developer
fi
xcrun --sdk iphoneos --show-sdk-path >/dev/null
export IPHONEOS_DEPLOYMENT_TARGET=17.0
rustup target add aarch64-apple-ios aarch64-apple-ios-sim x86_64-apple-ios
for target in aarch64-apple-ios aarch64-apple-ios-sim x86_64-apple-ios; do
  cargo rustc --locked --release -p annex-core --target "$target" --crate-type staticlib
done
mkdir -p .local/ios-sim .local/ios-headers apps/ios/Native
cp protocol/include/annex_core.h .local/ios-headers/
printf 'module AnnexCore { header "annex_core.h" export * }\n' > .local/ios-headers/module.modulemap
lipo -create target/aarch64-apple-ios-sim/release/libannex_core.a target/x86_64-apple-ios/release/libannex_core.a -output .local/ios-sim/libannex_core.a
# xcodebuild refuses to overwrite. Remove only this generated framework inside this checkout.
if [[ -d apps/ios/Native/AnnexCore.xcframework ]]; then
  mv apps/ios/Native/AnnexCore.xcframework ".local/AnnexCore-$(date +%s).xcframework"
fi
xcodebuild -create-xcframework -library target/aarch64-apple-ios/release/libannex_core.a -headers .local/ios-headers -library .local/ios-sim/libannex_core.a -headers .local/ios-headers -output apps/ios/Native/AnnexCore.xcframework
