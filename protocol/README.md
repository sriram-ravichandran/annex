# Annex protocol v1

The frozen UUIDs and limits are in `manifest.json`; `measurement.schema.json` and `metrics.json` define the interoperable health contract. Swift and Kotlin use native DTOs; Snow handles the actual security protocol in one Rust library. See [security ADR](../docs/adr/002-authenticated-channel.md) for selection/release gates.

## Establishing a session

The iPhone reads `INFO` once per session, checks the version and subscribes to the watch output. If iOS restored a subscription, the phone disables it and waits for confirmation before enabling it again. The first read at offset zero from the subscribed phone retires any previous session on that link. The watch discards incomplete frames and keeps pending records for retransmission. The phone starts a fresh handshake only after subscription succeeds.

The phone may include the boolean `accessoryServices` in its authenticated `SESSION_READY` payload. When false, the watch skips notification and media discovery for this session. Omission keeps the original behavior. These optional services start only after both peers have exchanged `SESSION_READY` and any required pairing confirmation has completed.

The watch can send an optional `accessory` object inside `CAPABILITIES` with an empty `features` array. It carries the notification and music service states and a boolean for watch alerts. Subscription and receipt are separate states. A notification already present on the phone can count as received. Player state alone cannot prove execution of a media command. These updates contain no notification content or track information. The phone clears them on disconnect and keeps health capability history separate.

## Records

Each BLE fragment has framing version u8, outer record number u16 LE, zero-based fragment index u16 LE, fragment count u16 LE, then bytes. Header size: 7. Sender uses the platform's actual write/notification limit minus this header. A 20-byte ATT payload carries 13 bytes; no assumed MTU is required. Maximum encrypted record is 16 KiB. Reassembly permits one in-order record per direction, bounds counts/total bytes, and rejects duplicate, inconsistent, out-of-order and expired fragments. Handshake records contain Noise bytes. Application records contain Noise ciphertext.

After handshake, every decrypted body repeats the outer number and exact length in the authenticated prefix, together with session hash, direction and sequence. Outer routing hints never authorize data or supply a security nonce. A 16-bit number may wrap after its previous record leaves reassembly; full Noise nonce/sequence state cannot reset within a session.

JSON envelope fields: `protocolVersion`, `sessionId`, decimal-string `sequence`, `messageId`, `sender`, `type`, `payload`. Types are enumerated in the manifest. Only READY may be the first encrypted message. Phone initiates the Noise handshake, regardless of GATT role. Health batch is at most 100 records or 8 KiB plaintext. Each record has a persistent device/record identity and increasing source revision; retries retain both.

Measurement timestamps are legal UTC RFC3339 strings; monotonic nanoseconds are **decimal strings**, not JSON numbers. Required provenance separates measured, entered, imported and derived values. Derived records require an algorithm version. Missing numeric values are null, never zero. Invalid sensor contact becomes a status, not a health sample. Structured routes/workouts/gaps preserve their original fields; disabled sources cannot fabricate a structured value merely to satisfy schema presence.

Application validators additionally enforce interval order, UTF-8 byte budgets, unsigned-64 range, sensor statuses and details length. JSON Schema alone cannot establish temporal semantics, medical provenance or genuine sensor origin. Clinical-looking but finite measured values are not rejected just for being outside an ordinary range.

## Acknowledgements

`DURABLE_ACK.payload.items` lists `sourceDeviceId`, `recordId`, `revision`, `status`, optional `reason`. Status is `stored`, `already_stored`, `retry_later` or `rejected`. Ingestion must commit before ACK. The watch updates only matching revisions, retains pending items, quarantines rejected records, and limits retry-later loops. Apple Health export status is independent.

`RESUME_QUERY` requests pending records again. Durable receipts make ACK-loss retransmission idempotent. Transport reconnect always creates fresh session keys; interrupted encrypted records are never rewound. Reverse summaries, settings patches and raw recording chunk transfer are reserved message boundaries, not a claim that all optional sources are implemented.

## Tests and fixtures

`tests/fixtures` contains only synthetic measurements, minimum-ATT framing examples and a published Noise vector. Kotlin tests exercise actual parser/validator/framer implementations. Rust tests cover Snow and the C/JNI-backed core's session invariants. Swift tests exercise the Swift binding, framing, mapping and local repository. Node validates the schema and executes the actual SQLite migrations extracted from the Swift source; it does not certify Core Bluetooth or HealthKit behavior.
