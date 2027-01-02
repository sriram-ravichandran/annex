use annex_core::{
    framing::{fragments, Reassembler},
    health::Measurement,
    Session,
};
use serde_json::json;

const PAIRING: &str = "0123456789abcdef0123456789abcdef";
fn pair() -> (Session, Session) {
    let mut p = Session::new(true, &[7; 32], PAIRING).unwrap();
    let mut w = Session::new(false, &[7; 32], PAIRING).unwrap();
    w.handshake_read(&p.handshake_write().unwrap()).unwrap();
    p.handshake_read(&w.handshake_write().unwrap()).unwrap();
    let ready = br#"{"type":"SESSION_READY","payload":{"deviceId":"synthetic"}}"#;
    w.open(0, &p.seal(ready).unwrap()).unwrap();
    p.open(0, &w.seal(ready).unwrap()).unwrap();
    (p, w)
}
#[test]
fn ready_and_authenticated_roundtrip() {
    let (mut p, mut w) = pair();
    assert_eq!(p.hash_hex(), w.hash_hex());
    let ciphertext = p.seal(br#"{"type":"RESUME_QUERY","payload":{}}"#).unwrap();
    let envelope: serde_json::Value =
        serde_json::from_slice(&w.open(1, &ciphertext).unwrap()).unwrap();
    assert_eq!(envelope["sender"], "phone");
    assert_eq!(envelope["sequence"], "1");
}
#[test]
fn wrong_secret_fails_handshake() {
    let mut p = Session::new(true, &[7; 32], PAIRING).unwrap();
    let mut w = Session::new(false, &[8; 32], PAIRING).unwrap();
    assert!(w.handshake_read(&p.handshake_write().unwrap()).is_err());
}
#[test]
fn prologue_mutation_fails() {
    let mut p = Session::new(true, &[7; 32], PAIRING).unwrap();
    let mut w = Session::new(false, &[7; 32], "1123456789abcdef0123456789abcdef").unwrap();
    assert!(w.handshake_read(&p.handshake_write().unwrap()).is_err());
}
#[test]
fn transcript_mutation_fails() {
    let mut p = Session::new(true, &[7; 32], PAIRING).unwrap();
    let mut w = Session::new(false, &[7; 32], PAIRING).unwrap();
    let mut h = p.handshake_write().unwrap();
    h[0] ^= 1;
    assert!(w.handshake_read(&h).is_err());
}
#[test]
fn tamper_replay_and_sequence_reset_close_session() {
    for mode in 0..3 {
        let (mut p, mut w) = pair();
        let mut c = p.seal(br#"{"type":"RESUME_QUERY","payload":{}}"#).unwrap();
        match mode {
            0 => {
                c[16] ^= 1;
                assert!(w.open(1, &c).is_err());
            }
            1 => {
                w.open(1, &c).unwrap();
                assert!(w.open(1, &c).is_err());
            }
            _ => {
                assert!(w.open(0, &c).is_err());
            }
        }
        assert!(w.open(1, &c).is_err());
    }
}
#[test]
fn fresh_connections_have_fresh_keys() {
    let (p, _) = pair();
    let (q, _) = pair();
    assert_ne!(p.hash_hex(), q.hash_hex());
}
#[test]
fn health_cannot_precede_ready() {
    let mut p = Session::new(true, &[7; 32], PAIRING).unwrap();
    assert!(p
        .seal(br#"{"type":"HEALTH_BATCH","payload":{"records":[{}]}}"#)
        .is_err());
}
#[test]
fn minimum_att_utf8_golden_and_wrap() {
    let text = "🙂 café 日本語 ".repeat(400).into_bytes();
    let mut a = Reassembler::default();
    let mut completed = None;
    for (i, f) in fragments(65535, &text, 20).unwrap().iter().enumerate() {
        completed = a.push(f, i as u64).unwrap();
    }
    assert_eq!(completed.unwrap(), (65535, text));
    assert_eq!(
        fragments(0x1234, b"abc", 20).unwrap()[0],
        hex::decode("01341200000100616263").unwrap()
    );
}
#[test]
fn malformed_fragment_cases() {
    let f = fragments(0, &[0; 30], 20).unwrap();
    let mut a = Reassembler::default();
    assert!(a.push(&f[1], 0).is_err());
    a.push(&f[0], 0).unwrap();
    assert!(a.push(&f[0], 1).is_err());
    a.push(&f[0], 0).unwrap();
    assert!(a.push(&f[1], 15001).is_err());
    assert!(fragments(1, &[0; 16385], 20).is_err());
}
fn measurement() -> Measurement {
    serde_json::from_value(json!({
    "schemaVersion":1,"recordId":"synthetic-1","revision":1,"sourceDeviceId":"test-watch","sourceProvider":"wear_health_services",
    "metric":"heart_rate","startUtc":"2026-10-14T06:00:00.000Z","endUtc":"2026-10-14T06:00:00.000Z","value":72.0,"unit":"bpm",
    "quality":"valid","origin":"measured","timezoneId":"America/Chicago","sourceBootId":"boot1","sourceMonotonicNanos":"18446744073709551615"
})).unwrap()
}
#[test]
fn valid_abnormal_and_large_timestamp() {
    let mut r = measurement();
    r.validate().unwrap();
    r.value = Some(250.0);
    r.validate().unwrap();
}
#[test]
fn unit_contact_and_origin_guards() {
    let mut r = measurement();
    r.unit = "%".into();
    assert!(r.validate().is_err());
    let mut r = measurement();
    r.quality = "invalid_contact".into();
    assert!(r.validate().is_err());
    let mut r = measurement();
    r.origin = "derived".into();
    assert!(r.validate().is_err());
}
#[test]
fn only_exact_healthkit_mappings() {
    let mut r = measurement();
    r.metric = "oxygen_saturation".into();
    r.unit = "%".into();
    r.value = Some(98.0);
    assert_eq!(r.healthkit_mapping(), Some(("oxygenSaturation", 0.98)));
    for (metric, unit) in [
        ("calories_daily_total", "kcal"),
        ("body_water", "L"),
        ("skin_temperature", "degC"),
        ("hrv_rmssd", "ms"),
        ("skeletal_muscle_mass", "kg"),
    ] {
        r.metric = metric.into();
        r.unit = unit.into();
        assert!(r.healthkit_mapping().is_none());
    }
}
#[test]
fn published_noise_vector() {
    let vector: serde_json::Value =
        serde_json::from_str(include_str!("../../../tests/fixtures/noise-nnpsk0.json")).unwrap();
    let psk: [u8; 32] = hex::decode(vector["init_psks"][0].as_str().unwrap())
        .unwrap()
        .try_into()
        .unwrap();
    let prologue = hex::decode(vector["init_prologue"].as_str().unwrap()).unwrap();
    let ie = hex::decode(vector["init_ephemeral"].as_str().unwrap()).unwrap();
    let re = hex::decode(vector["resp_ephemeral"].as_str().unwrap()).unwrap();
    let params = vector["protocol_name"].as_str().unwrap().parse().unwrap();
    let mut initiator = snow::Builder::new(params)
        .prologue(&prologue)
        .unwrap()
        .psk(0, &psk)
        .unwrap()
        .fixed_ephemeral_key_for_testing_only(&ie)
        .build_initiator()
        .unwrap();
    let mut responder =
        snow::Builder::new(vector["protocol_name"].as_str().unwrap().parse().unwrap())
            .prologue(&prologue)
            .unwrap()
            .psk(0, &psk)
            .unwrap()
            .fixed_ephemeral_key_for_testing_only(&re)
            .build_responder()
            .unwrap();
    let mut output = [0u8; 65535];
    let mut plain = [0u8; 65535];
    for (index, message) in vector["messages"]
        .as_array()
        .unwrap()
        .iter()
        .take(2)
        .enumerate()
    {
        let payload = hex::decode(message["payload"].as_str().unwrap()).unwrap();
        let expected = hex::decode(message["ciphertext"].as_str().unwrap()).unwrap();
        let (sender, receiver) = if index == 0 {
            (&mut initiator, &mut responder)
        } else {
            (&mut responder, &mut initiator)
        };
        let n = sender.write_message(&payload, &mut output).unwrap();
        assert_eq!(&output[..n], expected);
        let len = receiver.read_message(&output[..n], &mut plain).unwrap();
        assert_eq!(&plain[..len], payload);
    }
    let mut initiator = initiator.into_transport_mode().unwrap();
    let mut responder = responder.into_transport_mode().unwrap();
    for (index, message) in vector["messages"]
        .as_array()
        .unwrap()
        .iter()
        .enumerate()
        .skip(2)
    {
        let payload = hex::decode(message["payload"].as_str().unwrap()).unwrap();
        let expected = hex::decode(message["ciphertext"].as_str().unwrap()).unwrap();
        let (sender, receiver) = if index % 2 == 0 {
            (&mut initiator, &mut responder)
        } else {
            (&mut responder, &mut initiator)
        };
        let n = sender.write_message(&payload, &mut output).unwrap();
        assert_eq!(&output[..n], expected);
        let n = receiver.read_message(&output[..n], &mut plain).unwrap();
        assert_eq!(&plain[..n], payload);
    }
}
