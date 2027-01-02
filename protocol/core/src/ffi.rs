use crate::{health::Measurement, Session};
use std::{
    collections::HashMap,
    sync::{
        atomic::{AtomicU64, Ordering},
        Mutex, OnceLock,
    },
};
static SESSIONS: OnceLock<Mutex<HashMap<u64, Session>>> = OnceLock::new();
static NEXT: AtomicU64 = AtomicU64::new(1);
fn sessions() -> &'static Mutex<HashMap<u64, Session>> {
    SESSIONS.get_or_init(Default::default)
}
pub fn create(initiator: bool, secret: &[u8], pairing: &str) -> Result<u64, &'static str> {
    let session = Session::new(initiator, secret, pairing)?;
    let id = NEXT.fetch_add(1, Ordering::Relaxed);
    sessions()
        .lock()
        .map_err(|_| "internal_lock")?
        .insert(id, session);
    Ok(id)
}
pub fn call(id: u64, op: i32, input: &[u8]) -> Result<Vec<u8>, &'static str> {
    if op == 5 {
        if input.len() > 8192 {
            return Err("record_too_large");
        }
        let r: Measurement = serde_json::from_slice(input).map_err(|_| "invalid_record_json")?;
        r.validate()?;
        return Ok(b"valid".to_vec());
    }
    let mut guard = sessions().lock().map_err(|_| "internal_lock")?;
    let s = guard.get_mut(&id).ok_or("unknown_session")?;
    match op {
        0 => s.handshake_write(),
        1 => {
            s.handshake_read(input)?;
            Ok(vec![])
        }
        2 => s.seal(input),
        3 if input.len() >= 2 => s.open(u16::from_le_bytes([input[0], input[1]]), &input[2..]),
        4 => Ok(s.hash_hex().into_bytes()),
        _ => Err("unknown_operation"),
    }
}
/// Buffers must be valid for their lengths. Calls on one handle are serialized internally.
#[no_mangle]
pub unsafe extern "C" fn annex_create(
    initiator: i32,
    secret: *const u8,
    secret_len: usize,
    pairing: *const u8,
    pairing_len: usize,
) -> u64 {
    if secret.is_null() || pairing.is_null() || secret_len != 32 || pairing_len != 32 {
        return 0;
    }
    let secret = std::slice::from_raw_parts(secret, secret_len);
    let pairing = std::slice::from_raw_parts(pairing, pairing_len);
    std::str::from_utf8(pairing)
        .ok()
        .and_then(|p| create(initiator != 0, secret, p).ok())
        .unwrap_or(0)
}
#[no_mangle]
pub unsafe extern "C" fn annex_call(
    id: u64,
    op: i32,
    input: *const u8,
    len: usize,
    output: *mut u8,
    capacity: usize,
) -> isize {
    // Require full output capacity before advancing cipher state. Never retry encryption after a short buffer.
    if len > 16_386 || capacity < 16_384 || output.is_null() || (len > 0 && input.is_null()) {
        return -1;
    }
    let data = if len == 0 {
        &[]
    } else {
        std::slice::from_raw_parts(input, len)
    };
    let (data, ok) = match call(id, op, data) {
        Ok(v) => (v, true),
        Err(e) => (e.as_bytes().to_vec(), false),
    };
    if data.len() > capacity {
        return -1;
    }
    std::ptr::copy_nonoverlapping(data.as_ptr(), output, data.len());
    if ok {
        data.len() as isize
    } else {
        -(data.len() as isize) - 1
    }
}
#[no_mangle]
pub extern "C" fn annex_destroy(id: u64) {
    if let Ok(mut g) = sessions().lock() {
        g.remove(&id);
    }
}

use jni::{
    objects::{JByteArray, JClass, JString},
    sys::{jboolean, jbyteArray, jint, jlong},
    JNIEnv,
};
#[no_mangle]
pub extern "system" fn Java_app_annex_core_NativeNoise_create(
    mut env: JNIEnv,
    _: JClass,
    initiator: jboolean,
    secret: JByteArray,
    pairing: JString,
) -> jlong {
    let result = (|| {
        let bytes =
            zeroize::Zeroizing::new(env.convert_byte_array(secret).map_err(|_| "jni_bytes")?);
        let p: String = env.get_string(&pairing).map_err(|_| "jni_string")?.into();
        create(initiator != 0, &bytes, &p)
    })();
    match result {
        Ok(id) => id as jlong,
        Err(e) => {
            let _ = env.throw_new("java/lang/IllegalStateException", e);
            0
        }
    }
}
#[no_mangle]
pub extern "system" fn Java_app_annex_core_NativeNoise_call(
    mut env: JNIEnv,
    _: JClass,
    id: jlong,
    op: jint,
    input: JByteArray,
) -> jbyteArray {
    let result = env
        .convert_byte_array(input)
        .map_err(|_| "jni_bytes")
        .and_then(|b| call(id as u64, op, &b));
    match result {
        Ok(b) => env
            .byte_array_from_slice(&b)
            .map(|a| a.into_raw())
            .unwrap_or(std::ptr::null_mut()),
        Err(e) => {
            let _ = env.throw_new("java/lang/IllegalStateException", e);
            std::ptr::null_mut()
        }
    }
}
#[no_mangle]
pub extern "system" fn Java_app_annex_core_NativeNoise_destroy(_: JNIEnv, _: JClass, id: jlong) {
    annex_destroy(id as u64);
}
