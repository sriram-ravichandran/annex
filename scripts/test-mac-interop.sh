#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
T="$PWD/.local/interop"
mkdir -p "$T/headers" "$T/db"
cp protocol/include/annex_core.h "$T/headers/"
printf 'module AnnexCore { header "annex_core.h" export * }\n' > "$T/headers/module.modulemap"
cp tests/interop/{Phone.swift,Watch.java} "$T/"
cargo build --locked -p annex-core
bash apps/wear/gradlew -p apps/wear :core:jar
L="$PWD/target/debug"
(cd apps/ios/Annex && swiftc -swift-version 5 -I "$T/headers" Models.swift Health/*.swift Security/*.swift Protocol/*.swift Persistence/*.swift "$T/Phone.swift" -L "$L" -lannex_core -Xlinker -rpath -Xlinker "$L" -o "$T/Phone")
C="${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1"
CP="apps/wear/core/build/libs/core.jar:$T"
for f in "$C"/org.jetbrains.kotlin/kotlin-stdlib/2.1.21/*/*.jar "$C"/org.jetbrains.kotlinx/kotlinx-serialization-{core,json}-jvm/1.8.1/*/*.jar; do CP="$CP:$f"; done
javac -cp "$CP" "$T/Watch.java"
TMPDIR="$T/db" java -Djava.library.path="$L" -cp "$CP" Watch "$T/Phone"
