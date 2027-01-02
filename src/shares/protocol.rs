//! Wire framing and message types for `artifact-share/v1`.
//!
//! All messages travel inside Tendril Wire v2 `AppData` frames. Every frame
//! starts with a one-byte tag:
//! - `0x01`: UTF-8 JSON control message (inbound capped at 512 bytes)
//! - `0x02`: `[seq: u32_be][raw_bytes]` chunk (up to 32,759 payload bytes)
//! - `0x03`: UTF-8 JSON `{"v":1,"op":"done"}`

use std::time::Duration;

use serde::{Deserialize, Serialize};

/// Protocol version carried in every control frame.
pub const PROTOCOL_VERSION: u8 = 1;

/// Frame tag for JSON control messages.
pub const TAG_CONTROL: u8 = 0x01;

/// Frame tag for raw artifact byte chunks.
pub const TAG_CHUNK: u8 = 0x02;

/// Frame tag for the terminal completion marker.
pub const TAG_DONE: u8 = 0x03;

/// Maximum permitted size of an inbound control frame JSON payload.
pub const MAX_INBOUND_CONTROL_BYTES: usize = 512;

/// Maximum raw artifact bytes carried in one chunk frame.
///
/// `1` (tag) + `4` (seq) + `32,759` (payload) + `4` (Wire v2 padded header)
/// equals `32,768`, fitting exactly in Tendril's 32 KiB padding bucket.
pub const CHUNK_MAX_BYTES: usize = 32_759;

/// Maximum artifact size served over a public share link (50 MiB).
pub const MAX_ARTIFACT_BYTES: u64 = crate::limits::ARTIFACT_BYTES_MAX as u64;

/// Maximum wait after session establishment for the single `fetch` request.
pub const PRE_FETCH_IDLE_TIMEOUT: Duration = Duration::from_secs(10);

/// Maximum wall-clock duration for a complete fetch and transfer.
pub const TRANSFER_DEADLINE: Duration = Duration::from_secs(120);

/// Maximum concurrent artifact blob streams across the share host.
pub const TRANSFER_CONCURRENCY: usize = 6;

/// Inbound fetch request sent once per share session.
#[derive(Debug, Clone, Deserialize, PartialEq, Eq)]
#[serde(deny_unknown_fields)]
pub struct FetchRequest {
    pub v: u8,
    pub op: String,
    #[serde(default)]
    pub if_none_match_sha256: Option<String>,
}

/// Outbound metadata control frame sent before chunk frames.
#[derive(Debug, Clone, Serialize, PartialEq)]
pub struct MetaResponse {
    pub v: u8,
    pub op: &'static str,
    pub title: String,
    pub description: String,
    pub kind: String,
    pub version: i64,
    pub live_tracking: bool,
    pub protected: bool,
    pub envelope: Option<serde_json::Value>,
    pub size_bytes: i64,
    pub sha256: String,
    pub chunks: u32,
    pub updated_at: String,
}

/// Outbound response when `if_none_match_sha256` matches the resolved version.
#[derive(Debug, Clone, Serialize, PartialEq, Eq)]
pub struct NotModifiedResponse {
    pub v: u8,
    pub op: &'static str,
    pub version: i64,
    pub sha256: String,
}

/// Outbound error control frame sent before closing the session.
#[derive(Debug, Clone, Serialize, PartialEq, Eq)]
pub struct ErrorResponse {
    pub v: u8,
    pub op: &'static str,
    pub code: &'static str,
    pub message: &'static str,
}

/// Outbound completion marker body carried inside `TAG_DONE` frames.
#[derive(Debug, Clone, Serialize, PartialEq, Eq)]
pub struct DoneResponse {
    pub v: u8,
    pub op: &'static str,
}

/// Parse and validate the single inbound `0x01` `fetch` control frame.
pub fn parse_fetch_request(frame: &[u8]) -> Result<FetchRequest, &'static str> {
    let (&tag, payload) = frame.split_first().ok_or("empty frame")?;
    if tag != TAG_CONTROL {
        return Err("unexpected frame tag");
    }
    if payload.len() > MAX_INBOUND_CONTROL_BYTES {
        return Err("control frame exceeds 512 bytes");
    }
    let req: FetchRequest = serde_json::from_slice(payload).map_err(|_| "invalid control json")?;
    if req.v != PROTOCOL_VERSION {
        return Err("unsupported protocol version");
    }
    if req.op != "fetch" {
        return Err("unsupported op");
    }
    if let Some(ref hex) = req.if_none_match_sha256
        && !is_valid_sha256_hex(hex)
    {
        return Err("invalid if_none_match_sha256");
    }
    Ok(req)
}

/// Encode a JSON control message prefixed with [`TAG_CONTROL`].
pub fn encode_control<T: Serialize>(msg: &T) -> Vec<u8> {
    let payload = serde_json::to_vec(msg).expect("control message serializes to JSON");
    let mut frame = Vec::with_capacity(1 + payload.len());
    frame.push(TAG_CONTROL);
    frame.extend_from_slice(&payload);
    frame
}

/// Encode one artifact chunk prefixed with [`TAG_CHUNK`] and big-endian `seq`.
pub fn encode_chunk(seq: u32, data: &[u8]) -> Vec<u8> {
    debug_assert!(data.len() <= CHUNK_MAX_BYTES);
    let mut frame = Vec::with_capacity(1 + 4 + data.len());
    frame.push(TAG_CHUNK);
    frame.extend_from_slice(&seq.to_be_bytes());
    frame.extend_from_slice(data);
    frame
}

/// Encode the terminal [`TAG_DONE`] frame.
pub fn encode_done() -> Vec<u8> {
    let payload = serde_json::to_vec(&DoneResponse {
        v: PROTOCOL_VERSION,
        op: "done",
    })
    .expect("done message serializes to JSON");
    let mut frame = Vec::with_capacity(1 + payload.len());
    frame.push(TAG_DONE);
    frame.extend_from_slice(&payload);
    frame
}

/// Number of chunk frames required to transfer `size_bytes`.
pub fn chunk_count(size_bytes: u64) -> u32 {
    u32::try_from(size_bytes.div_ceil(CHUNK_MAX_BYTES as u64)).unwrap_or(u32::MAX)
}

/// Return `(capability, canonical_path)` for an artifact share target.
pub fn expected_capability(artifact_id: &str, pinned_version: Option<i64>) -> (String, String) {
    let path = match pinned_version {
        None => format!("/{artifact_id}/latest"),
        Some(version) => format!("/{artifact_id}/v{version}"),
    };
    let cap = format!("artifact.read:{path}");
    (cap, path)
}

/// Return `true` when `s` is exactly 64 lowercase ASCII hexadecimal characters.
pub fn is_valid_sha256_hex(s: &str) -> bool {
    s.len() == 64 && s.bytes().all(|b| matches!(b, b'0'..=b'9' | b'a'..=b'f'))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn control_frame(json: &[u8]) -> Vec<u8> {
        let mut frame = Vec::with_capacity(1 + json.len());
        frame.push(TAG_CONTROL);
        frame.extend_from_slice(json);
        frame
    }

    #[test]
    fn chunk_aligns_with_wire_v2_32k_bucket() {
        assert_eq!(1 + 4 + CHUNK_MAX_BYTES + 4, 32_768);
        assert_eq!(MAX_ARTIFACT_BYTES, 52_428_800);
    }

    #[test]
    fn parse_fetch_accepts_valid_variants() {
        let hash = "a".repeat(64);
        let with_hash = control_frame(
            format!(r#"{{"v":1,"op":"fetch","if_none_match_sha256":"{hash}"}}"#).as_bytes(),
        );
        let parsed = parse_fetch_request(&with_hash).expect("valid fetch with hash");
        assert_eq!(parsed.v, 1);
        assert_eq!(parsed.op, "fetch");
        assert_eq!(parsed.if_none_match_sha256.as_deref(), Some(hash.as_str()));

        let with_null = control_frame(br#"{"v":1,"op":"fetch","if_none_match_sha256":null}"#);
        let parsed = parse_fetch_request(&with_null).expect("valid fetch with null");
        assert_eq!(parsed.if_none_match_sha256, None);

        let omitted = control_frame(br#"{"v":1,"op":"fetch"}"#);
        let parsed = parse_fetch_request(&omitted).expect("valid fetch without field");
        assert_eq!(parsed.if_none_match_sha256, None);
    }

    #[test]
    fn parse_fetch_rejects_malformed_and_oversized_frames() {
        assert!(parse_fetch_request(&[]).is_err());
        assert!(parse_fetch_request(&[TAG_CHUNK, 0, 0, 0, 0]).is_err());
        assert!(parse_fetch_request(&[TAG_DONE, b'{', b'}']).is_err());

        let mut oversized = vec![TAG_CONTROL];
        oversized.extend(std::iter::repeat_n(b' ', MAX_INBOUND_CONTROL_BYTES + 1));
        assert!(parse_fetch_request(&oversized).is_err());

        let unknown_field = control_frame(br#"{"v":1,"op":"fetch","extra":true}"#);
        assert!(parse_fetch_request(&unknown_field).is_err());

        let wrong_version = control_frame(br#"{"v":2,"op":"fetch"}"#);
        assert!(parse_fetch_request(&wrong_version).is_err());

        let wrong_op = control_frame(br#"{"v":1,"op":"list"}"#);
        assert!(parse_fetch_request(&wrong_op).is_err());

        let uppercase = "A".repeat(64);
        let bad_case = control_frame(
            format!(r#"{{"v":1,"op":"fetch","if_none_match_sha256":"{uppercase}"}}"#).as_bytes(),
        );
        assert!(parse_fetch_request(&bad_case).is_err());

        let short = "a".repeat(63);
        let bad_len = control_frame(
            format!(r#"{{"v":1,"op":"fetch","if_none_match_sha256":"{short}"}}"#).as_bytes(),
        );
        assert!(parse_fetch_request(&bad_len).is_err());

        let non_hex = format!("{}g", "0".repeat(63));
        let bad_char = control_frame(
            format!(r#"{{"v":1,"op":"fetch","if_none_match_sha256":"{non_hex}"}}"#).as_bytes(),
        );
        assert!(parse_fetch_request(&bad_char).is_err());
    }

    #[test]
    fn encode_helpers_produce_expected_tags_and_layout() {
        let ctrl = encode_control(&ErrorResponse {
            v: PROTOCOL_VERSION,
            op: "error",
            code: "policy_blocked",
            message: "blocked",
        });
        assert_eq!(ctrl[0], TAG_CONTROL);
        let val: serde_json::Value = serde_json::from_slice(&ctrl[1..]).expect("json");
        assert_eq!(val["op"], "error");
        assert_eq!(val["code"], "policy_blocked");

        let chunk = encode_chunk(0x0102_0304, b"hello");
        assert_eq!(chunk, b"\x02\x01\x02\x03\x04hello");

        let done = encode_done();
        assert_eq!(done[0], TAG_DONE);
        let done_val: serde_json::Value = serde_json::from_slice(&done[1..]).expect("json");
        assert_eq!(done_val, serde_json::json!({"v": 1, "op": "done"}));
    }

    #[test]
    fn chunk_count_and_capabilities_match_contract() {
        assert_eq!(chunk_count(0), 0);
        assert_eq!(chunk_count(1), 1);
        assert_eq!(chunk_count(CHUNK_MAX_BYTES as u64), 1);
        assert_eq!(chunk_count(CHUNK_MAX_BYTES as u64 + 1), 2);
        assert_eq!(chunk_count(MAX_ARTIFACT_BYTES), 1601);

        assert_eq!(
            expected_capability("art_123", None),
            (
                "artifact.read:/art_123/latest".to_string(),
                "/art_123/latest".to_string()
            )
        );
        assert_eq!(
            expected_capability("art_123", Some(4)),
            (
                "artifact.read:/art_123/v4".to_string(),
                "/art_123/v4".to_string()
            )
        );
    }
}
