use crate::MAX_RECORD;

pub const HEADER: usize = 7;
pub fn fragments(number: u16, body: &[u8], att_bytes: usize) -> Result<Vec<Vec<u8>>, &'static str> {
    if !(HEADER + 1..=512).contains(&att_bytes) || body.is_empty() || body.len() > MAX_RECORD {
        return Err("invalid_frame_size");
    }
    let capacity = att_bytes - HEADER;
    let count = body.len().div_ceil(capacity);
    Ok(body
        .chunks(capacity)
        .enumerate()
        .map(|(index, chunk)| {
            let mut frame = vec![1];
            frame.extend_from_slice(&number.to_le_bytes());
            frame.extend_from_slice(&(index as u16).to_le_bytes());
            frame.extend_from_slice(&(count as u16).to_le_bytes());
            frame.extend_from_slice(chunk);
            frame
        })
        .collect())
}

#[derive(Default)]
pub struct Reassembler {
    number: u16,
    count: u16,
    next: u16,
    started_ms: u64,
    body: Vec<u8>,
}
impl Reassembler {
    pub fn push(
        &mut self,
        frame: &[u8],
        now_ms: u64,
    ) -> Result<Option<(u16, Vec<u8>)>, &'static str> {
        let result = self.push_inner(frame, now_ms);
        if result.is_err() {
            *self = Self::default();
        }
        result
    }
    fn push_inner(
        &mut self,
        frame: &[u8],
        now_ms: u64,
    ) -> Result<Option<(u16, Vec<u8>)>, &'static str> {
        if frame.len() <= HEADER || frame.len() > 512 || frame[0] != 1 {
            return Err("invalid_fragment");
        }
        let n = u16::from_le_bytes([frame[1], frame[2]]);
        let index = u16::from_le_bytes([frame[3], frame[4]]);
        let count = u16::from_le_bytes([frame[5], frame[6]]);
        if count == 0 || count as usize > MAX_RECORD || index >= count {
            return Err("invalid_count");
        }
        if self.next == 0 {
            if index != 0 {
                return Err("out_of_order");
            }
            self.number = n;
            self.count = count;
            self.started_ms = now_ms;
        }
        if now_ms.saturating_sub(self.started_ms) > 15_000 {
            return Err("fragment_timeout");
        }
        if n != self.number || count != self.count || index != self.next {
            return Err("out_of_order");
        }
        if self.body.len() + frame.len() - HEADER > MAX_RECORD {
            return Err("record_too_large");
        }
        self.body.extend_from_slice(&frame[HEADER..]);
        self.next += 1;
        if self.next == self.count {
            let body = std::mem::take(&mut self.body);
            *self = Self::default();
            return Ok(Some((n, body)));
        }
        Ok(None)
    }
}
