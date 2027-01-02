# Third-party components

Annex's dependency manifests and lockfiles identify the exact versions. Build tools may need internet to download dependencies; application runtime has no networking implementation or mandatory cloud service.

| Component | Use | License/source |
|---|---|---|
| Snow 0.10.0 | Shared Noise protocol implementation | MIT OR Apache-2.0, [upstream](https://github.com/mcginty/snow) |
| Serde / serde_json | Native-core DTO parsing | MIT OR Apache-2.0 |
| RustCrypto primitives / ring | Snow's crypto backends/transitive dependencies | Consult exact package licenses in Cargo.lock registry metadata |
| zeroize | Secret buffer cleanup | MIT OR Apache-2.0 |
| time | Strict UTC timestamp parsing | MIT OR Apache-2.0 |
| jni | Android native binding | MIT OR Apache-2.0 |
| Kotlin / kotlinx coroutines / serialization | Wear app and DTOs | Apache-2.0 |
| AndroidX Compose/Wear/Room/Health Services | Native UI, storage, public health API | Apache-2.0 |
| ZXing | Private watch QR generation | Apache-2.0 |
| Gradle wrapper/tooling | Reproducible Android builds | Apache-2.0 |
| AJV / ajv-formats | Development-only schema checks | MIT |
| Apple platform frameworks | iPhone native APIs | Provided by the platform/Xcode under Apple's terms |

The synthetic Noise fixture is extracted from Snow 0.10.0's distributed Cacophony vectors and retains its protocol/key/payload/ciphertext data. It is a test-only artifact, not an owner pairing key. Snow explicitly has no formal audit; Annex does not imply otherwise.

Samsung Health Sensor SDK is optional, proprietary, excluded from default compilation and not redistributed in this repository. The owner obtains it under Samsung's applicable terms. Its artifact, device developer mode and distribution policy are separate from Annex's own source and build dependencies.

Before distributing mobile binaries, retain all dependency license notices required by the exact resolved packages and complete the open security/signing/distribution gates in `docs/STATUS.md`.
