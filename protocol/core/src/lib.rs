pub mod ffi;
pub mod framing;
pub mod health;
pub mod session;
pub use session::Session;
pub const MAX_RECORD: usize = 16 * 1024;
pub const MAX_BATCH_BYTES: usize = 8 * 1024;
