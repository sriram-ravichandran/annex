# ADR 001: Watch-hosted custom health service; accessory clients remain experiments

Status: provisional, physical validation pending. Date: 2026-10-14.

The watch advertises Annex's service. iPhone uses Core Bluetooth as central, with `bluetooth-central` restoration enabled. The watch attempts a separate documented `BluetoothDevice.connectGatt` client from the incoming connection to discover the iPhone's system ANCS/AMS services. Every Android client operation is serialized; notification attributes use a bounded response queue. Extended AMS write/read pairs are protected together. Generic Service Changed uses indications when required.

This is an experiment, not a measured production topology. There was no ADB-connected watch or accessible iPhone/Mac during development. The firmware may prevent the reverse client connection, hide Apple's system services, or prevent coexistence. No fallback custom notification server is implemented. The iPhone app never reads other apps' notification databases and never uses an app media command center to control arbitrary players.

Gate B must independently record: custom connection; `ancsAuthorized`; successful ANCS subscriptions; actual notification received; AMS command written; subsequent actual player response; authenticated health payload committed. A successful custom health session cannot make the other statuses green. Neither OS authorization nor service discovery is delivery proof.

Next experiment: build the native core, install both apps, connect with `CBConnectPeripheralOptionRequiresANCS`, authorize sharing and inspect the watch's separate ANCS/AMS status. If reverse GATT is blocked, record exact stack status and test the foreground alternate topology with a separate spike before changing production roles. Do not promise iPhone peripheral background discovery to non-iOS scanners.

Reference: [Core Bluetooth background processing](https://developer.apple.com/library/archive/documentation/NetworkingInternetWeb/Conceptual/CoreBluetooth_concepts/CoreBluetoothBackgroundProcessingForIOSApps/PerformingTasksWhileYourAppIsInTheBackground.html), [ANCS](https://developer.apple.com/library/archive/documentation/CoreBluetooth/Reference/AppleNotificationCenterServiceSpecification/Specification/Specification.html), [AMS](https://developer.apple.com/library/archive/documentation/CoreBluetooth/Reference/AppleMediaService_Reference/Specification/Specification.html).
