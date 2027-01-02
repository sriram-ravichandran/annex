.PHONY: check-protocol test-wear build-wear test-ios build-ios generate-ios native-wear verify-ios
IOS_DESTINATION ?= platform=iOS Simulator,name=iPhone 16
check-protocol:
	npm ci --ignore-scripts
	npm test
	npm run check
	cargo test --workspace --locked
test-wear:
	cd apps/wear && ./gradlew :core:test :app:testBaselineDebugUnitTest
native-wear:
	bash scripts/build-native-android.sh
build-wear: native-wear
	cd apps/wear && ./gradlew :app:assembleBaselineDebug
generate-ios:
	bash scripts/build-native-ios.sh
	cd apps/ios && xcodegen generate
test-ios: generate-ios
	xcodebuild -project apps/ios/Annex.xcodeproj -scheme Annex -destination '$(IOS_DESTINATION)' test CODE_SIGNING_ALLOWED=NO
build-ios: generate-ios
	xcodebuild -project apps/ios/Annex.xcodeproj -scheme Annex -destination 'generic/platform=iOS' build CODE_SIGNING_ALLOWED=NO
verify-ios:
	bash scripts/verify-ios.sh
