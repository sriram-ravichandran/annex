use crate::{MAX_BATCH_BYTES, MAX_RECORD};
use serde_json::{json, Value};
use snow::{Builder, HandshakeState, TransportState};
use zeroize::Zeroizing;

const PREFIX: usize = 47;
pub struct Session {
    handshake: Option<HandshakeState>,
    transport: Option<TransportState>,
    initiator: bool,
    hash: [u8; 32],
    tx: u64,
    rx: u64,
    sent_ready: bool,
    received_ready: bool,
    failed: bool,
}
impl Session {
    pub fn new(initiator: bool, secret: &[u8], pairing_id: &str) -> Result<Self, &'static str> {
        if secret.len() != 32
            || pairing_id.len() != 32
            || !pairing_id.bytes().all(|b| b.is_ascii_hexdigit())
        {
            return Err("invalid_pairing_material");
        }
        let prologue = format!("Annex/v1/{pairing_id}");
        let mut psk = Zeroizing::new([0u8; 32]);
        psk.copy_from_slice(secret);
        let b = Builder::new(
            "Noise_NNpsk0_25519_AESGCM_SHA256"
                .parse()
                .map_err(|_| "noise_parameters")?,
        )
        .prologue(prologue.as_bytes())
        .map_err(|_| "noise_prologue")?
        .psk(0, &psk)
        .map_err(|_| "noise_psk")?;
        let handshake = if initiator {
            b.build_initiator()
        } else {
            b.build_responder()
        }
        .map_err(|_| "noise_init")?;
        drop(psk);
        Ok(Self {
            handshake: Some(handshake),
            transport: None,
            initiator,
            hash: [0; 32],
            tx: 0,
            rx: 0,
            sent_ready: false,
            received_ready: false,
            failed: false,
        })
    }
    fn finish(&mut self) -> Result<(), &'static str> {
        if self
            .handshake
            .as_ref()
            .is_some_and(|h| h.is_handshake_finished())
        {
            let h = self.handshake.take().ok_or("no_handshake")?;
            self.hash.copy_from_slice(h.get_handshake_hash());
            self.transport = Some(h.into_transport_mode().map_err(|_| "noise_split")?);
        }
        Ok(())
    }
    pub fn handshake_write(&mut self) -> Result<Vec<u8>, &'static str> {
        if self.failed {
            return Err("session_closed");
        }
        let mut out = vec![0u8; 256];
        let len = self
            .handshake
            .as_mut()
            .ok_or("no_handshake")?
            .write_message(&[], &mut out)
            .map_err(|_| "handshake_write")?;
        out.truncate(len);
        self.finish()?;
        Ok(out)
    }
    pub fn handshake_read(&mut self, input: &[u8]) -> Result<(), &'static str> {
        if self.failed || input.len() > 256 {
            self.failed = true;
            return Err("invalid_handshake");
        }
        let mut out = [0u8; 256];
        match self
            .handshake
            .as_mut()
            .ok_or("no_handshake")?
            .read_message(input, &mut out)
        {
            Ok(0) => self.finish(),
            _ => {
                self.failed = true;
                Err("handshake_authentication_failed")
            }
        }
    }
    pub fn hash_hex(&self) -> String {
        self.hash.iter().map(|b| format!("{b:02x}")).collect()
    }
    pub fn seal(&mut self, input: &[u8]) -> Result<Vec<u8>, &'static str> {
        if self.failed {
            return Err("session_closed");
        }
        if input.len() > MAX_RECORD - PREFIX - 1024 {
            return Err("message_too_large");
        }
        let message: Value = serde_json::from_slice(input).map_err(|_| "invalid_json")?;
        validate_message(&message)?;
        let ready = message["type"] == "SESSION_READY";
        if !self.sent_ready && !ready
            || self.sent_ready && !self.received_ready
            || ready && self.sent_ready
        {
            return Err("not_ready");
        }
        let seq = self.tx;
        let number = seq as u16;
        let envelope = json!({"protocolVersion":1,"sessionId":self.hash_hex(),"sequence":seq.to_string(),"messageId":format!("{}-{seq}", self.hash_hex()),"sender":if self.initiator {"phone"} else {"watch"},"type":message["type"],"payload":message["payload"]});
        let json = serde_json::to_vec(&envelope).map_err(|_| "invalid_json")?;
        let mut body = Vec::with_capacity(PREFIX + json.len());
        body.extend_from_slice(&number.to_le_bytes());
        body.extend_from_slice(&((PREFIX + json.len()) as u32).to_le_bytes());
        body.extend_from_slice(&self.hash);
        body.extend_from_slice(&seq.to_le_bytes());
        body.push(if self.initiator { 0 } else { 1 });
        body.extend_from_slice(&json);
        if body.len() + 16 > MAX_RECORD
            || message["type"] == "HEALTH_BATCH" && body.len() > MAX_BATCH_BYTES
        {
            return Err("message_too_large");
        }
        let mut out = vec![0; body.len() + 16];
        let n = self
            .transport
            .as_mut()
            .ok_or("no_transport")?
            .write_message(&body, &mut out)
            .map_err(|_| "encrypt_failed")?;
        out.truncate(n);
        self.tx = self.tx.checked_add(1).ok_or("sequence_exhausted")?;
        self.sent_ready |= ready;
        Ok(out)
    }
    pub fn open(&mut self, number: u16, input: &[u8]) -> Result<Vec<u8>, &'static str> {
        let result = self.open_inner(number, input);
        if result.is_err() {
            self.failed = true;
            self.transport = None;
        }
        result
    }
    fn open_inner(&mut self, number: u16, input: &[u8]) -> Result<Vec<u8>, &'static str> {
        if self.failed || input.len() > MAX_RECORD || input.len() < PREFIX + 16 {
            return Err("invalid_ciphertext");
        }
        let mut out = vec![0u8; input.len()];
        let n = self
            .transport
            .as_mut()
            .ok_or("no_transport")?
            .read_message(input, &mut out)
            .map_err(|_| "authentication_failed")?;
        out.truncate(n);
        if n < PREFIX
            || out[..2] != number.to_le_bytes()
            || out[2..6] != (n as u32).to_le_bytes()
            || out[6..38] != self.hash
            || out[38..46] != self.rx.to_le_bytes()
            || out[46] != if self.initiator { 1 } else { 0 }
        {
            return Err("authenticated_envelope_mismatch");
        }
        let envelope: Value = serde_json::from_slice(&out[PREFIX..]).map_err(|_| "invalid_json")?;
        if envelope["protocolVersion"] != 1
            || envelope["sessionId"] != self.hash_hex()
            || envelope["sequence"] != self.rx.to_string()
            || envelope["messageId"] != format!("{}-{}", self.hash_hex(), self.rx)
            || envelope["sender"] != if self.initiator { "watch" } else { "phone" }
        {
            return Err("envelope_mismatch");
        }
        validate_message(&envelope)?;
        if envelope["type"] == "HEALTH_BATCH" && n > MAX_BATCH_BYTES {
            return Err("batch_too_large");
        }
        let ready = envelope["type"] == "SESSION_READY";
        if !self.received_ready && !ready
            || self.received_ready && !self.sent_ready
            || ready && self.received_ready
        {
            return Err("not_ready");
        }
        self.received_ready |= ready;
        self.rx = self.rx.checked_add(1).ok_or("sequence_exhausted")?;
        Ok(out[PREFIX..].to_vec())
    }
}
pub fn validate_message(message: &Value) -> Result<(), &'static str> {
    let kind = message["type"].as_str().ok_or("missing_type")?;
    let payload = &message["payload"];
    if !payload.is_object() {
        return Err("invalid_payload");
    }
    if ![
        "SESSION_READY",
        "CAPABILITIES",
        "SETTINGS_PATCH",
        "HEALTH_BATCH",
        "DURABLE_ACK",
        "EXPORT_STATUS",
        "RESUME_QUERY",
        "PROFILE_SUMMARY",
        "ERROR",
        "CLOCK_ESTIMATE",
    ]
    .contains(&kind)
    {
        return Err("unknown_message_type");
    }
    if kind == "SESSION_READY"
        && !payload["deviceId"]
            .as_str()
            .is_some_and(|s| !s.is_empty() && s.len() <= 128)
    {
        return Err("missing_device_id");
    }
    if kind == "HEALTH_BATCH" {
        let records = payload["records"].as_array().ok_or("invalid_batch")?;
        if records.is_empty()
            || records.len() > 100
            || serde_json::to_vec(message)
                .map_err(|_| "invalid_json")?
                .len()
                > MAX_BATCH_BYTES
        {
            return Err("batch_too_large");
        }
        // Individual invalid records are rejected by the ingestor with per-record receipts.
    }
    Ok(())
}
