use serde::Deserialize;
use serde_json::value::RawValue;
use serde_json::Value;
use std::borrow::Cow;
use std::fmt;

use crate::feed;
use crate::models::{ChatMessage, ChatPage, FeedDelta, HistoryPage, Moment, Reaction};

pub(crate) const MAX_RESPONSE_BYTES: usize = 16 * 1024 * 1024;

#[derive(Debug, PartialEq, Eq)]
pub enum CoreError {
    Invalid(&'static str),
    Server { status: i64, message: String },
    Limit(&'static str),
}

impl fmt::Display for CoreError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Invalid(message) | Self::Limit(message) => f.write_str(message),
            Self::Server { status, message } => write!(f, "server status {status}: {message}"),
        }
    }
}

// Typed borrowed parsing: fields stay as RawValue slices of the response so
// unknown/irrelevant subtrees are skipped without building a DOM tree, and
// wrong-typed values degrade exactly like the previous Value-based parser
// (non-string text reads as empty, presence still counts for missing masks).
type Raw<'a> = Option<&'a RawValue>;
/// One Firestore field wrapper parsed in the same pass as its parent
/// (re-scanning RawValue subtrees per level made chat/history slower than
/// the old DOM parser).
type Fs<'a> = Option<FsWrapper<'a>>;

fn raw_text(value: Raw<'_>) -> String {
    let Some(value) = value.filter(|v| v.get().trim_start().starts_with('"')) else {
        return String::new();
    };
    serde_json::from_str::<Cow<'_, str>>(value.get())
        .map(Cow::into_owned)
        .unwrap_or_default()
}

fn raw_i64(value: Raw<'_>) -> Option<i64> {
    let value = value?;
    serde_json::from_str::<i64>(value.get())
        .ok()
        .or_else(|| raw_text(Some(value)).parse().ok())
}

fn raw_u64(value: Raw<'_>) -> Option<u64> {
    let value = value?;
    serde_json::from_str::<u64>(value.get())
        .ok()
        .or_else(|| raw_text(Some(value)).parse().ok())
}

fn check_size(bytes: &[u8]) -> Result<(), CoreError> {
    if bytes.len() > MAX_RESPONSE_BYTES {
        return Err(CoreError::Limit("response exceeds parser limit"));
    }
    Ok(())
}

#[derive(Deserialize)]
struct FeedResponse<'a> {
    #[serde(borrow, default)]
    result: Option<Box<FeedResponse<'a>>>,
    #[serde(borrow, default)]
    status: Raw<'a>,
    #[serde(borrow, default)]
    sync_token: Raw<'a>,
    #[serde(borrow, default)]
    errors: Raw<'a>,
    #[serde(borrow, default)]
    data: Raw<'a>,
}

#[derive(Deserialize)]
struct FeedData<'a> {
    #[serde(borrow, default)]
    data: Option<Vec<&'a RawValue>>,
}

#[derive(Deserialize)]
struct FeedMoment<'a> {
    #[serde(borrow, default)]
    group_id: Raw<'a>,
    #[serde(borrow, default)]
    group_conversation_only: Raw<'a>,
    #[serde(borrow, default)]
    canonical_uid: Raw<'a>,
    #[serde(borrow, default)]
    id: Raw<'a>,
    #[serde(borrow, default)]
    user: Raw<'a>,
    #[serde(borrow, default)]
    thumbnail_url: Raw<'a>,
    #[serde(borrow, default)]
    video_url: Raw<'a>,
    #[serde(borrow, default)]
    caption: Raw<'a>,
    #[serde(borrow, default)]
    md5: Raw<'a>,
    #[serde(borrow, default)]
    date: Raw<'a>,
    #[serde(borrow, default)]
    overlays: Raw<'a>,
}

#[derive(Deserialize)]
struct FeedDate<'a> {
    #[serde(borrow, default, rename = "_seconds")]
    seconds: Raw<'a>,
    #[serde(borrow, default, rename = "_nanoseconds")]
    nanoseconds: Raw<'a>,
}

pub fn parse_feed_response(bytes: &[u8]) -> Result<FeedDelta, CoreError> {
    check_size(bytes)?;
    let root: FeedResponse<'_> =
        serde_json::from_slice(bytes).map_err(|_| CoreError::Invalid("invalid response JSON"))?;
    let response = root.result.as_deref().unwrap_or(&root);
    let status = response
        .status
        .and_then(|v| serde_json::from_str::<i64>(v.get()).ok())
        .ok_or(CoreError::Invalid("missing callable status"))?;
    let token = {
        let token = raw_text(response.sync_token);
        (!token.is_empty()).then_some(token)
    };
    if status == 304 {
        return Ok(FeedDelta {
            not_modified: true,
            sync_token: token,
            moments: Vec::new(),
        });
    }
    if status != 200 {
        let message = first_error(response.errors).unwrap_or_else(|| "request rejected".to_owned());
        return Err(CoreError::Server { status, message });
    }
    if error_count(response.errors) > 0 {
        return Err(CoreError::Server {
            status,
            message: "feed contained errors".to_owned(),
        });
    }
    let data = response
        .data
        .ok_or(CoreError::Invalid("missing feed data"))?;
    let rows: Vec<&RawValue> = if data.get().trim_start().starts_with('[') {
        serde_json::from_str(data.get())
            .map_err(|_| CoreError::Invalid("feed data is not an array"))?
    } else {
        let nested: FeedData<'_> = serde_json::from_str(data.get())
            .map_err(|_| CoreError::Invalid("feed data is not an array"))?;
        nested
            .data
            .ok_or(CoreError::Invalid("feed data is not an array"))?
    };
    // Non-object rows (null/garbage) are skipped instead of failing the
    // whole feed; object rows still must carry identity + date.
    let moments = rows
        .iter()
        .filter(|row| row.get().trim_start().starts_with('{'))
        .map(|row| {
            let moment: FeedMoment<'_> = serde_json::from_str(row.get())
                .map_err(|_| CoreError::Invalid("invalid moment object"))?;
            parse_moment(&moment)
        })
        .collect::<Result<Vec<_>, _>>()?;
    Ok(FeedDelta {
        not_modified: false,
        sync_token: token,
        moments: feed::dedupe(moments),
    })
}

fn first_error(errors: Raw<'_>) -> Option<String> {
    let errors = errors.filter(|v| v.get().trim_start().starts_with('['))?;
    let items: Vec<&RawValue> = serde_json::from_str(errors.get()).ok()?;
    let first = items.first()?;
    first
        .get()
        .trim_start()
        .starts_with('"')
        .then(|| raw_text(Some(first)))
}

fn error_count(errors: Raw<'_>) -> usize {
    let Some(errors) = errors.filter(|v| v.get().trim_start().starts_with('[')) else {
        return 0;
    };
    serde_json::from_str::<Vec<&RawValue>>(errors.get())
        .map(|items| items.len())
        .unwrap_or(0)
}

fn parse_moment(value: &FeedMoment<'_>) -> Result<Moment, CoreError> {
    let id = {
        let canonical = raw_text(value.canonical_uid);
        if canonical.is_empty() {
            raw_text(value.id)
        } else {
            canonical
        }
    };
    let user_uid = raw_text(value.user);
    let thumbnail_url = raw_text(value.thumbnail_url);
    if id.is_empty() || user_uid.is_empty() || thumbnail_url.is_empty() {
        return Err(CoreError::Invalid(
            "moment is missing identity or thumbnail",
        ));
    }
    let date: FeedDate<'_> = value
        .date
        .filter(|v| v.get().trim_start().starts_with('{'))
        .and_then(|v| serde_json::from_str(v.get()).ok())
        .ok_or(CoreError::Invalid("moment is missing date"))?;
    let seconds = raw_i64(date.seconds).ok_or(CoreError::Invalid("invalid moment seconds"))?;
    let nanos = raw_u64(date.nanoseconds).unwrap_or(0);
    let timestamp_nanoseconds = u32::try_from(nanos)
        .ok()
        .filter(|v| *v < 1_000_000_000)
        .ok_or(CoreError::Invalid("invalid moment nanoseconds"))?;
    let (overlays_json, overlay) = crate::overlay::decode_raw(value.overlays);
    let missing_fields = (value.overlays.is_none() as u8)
        | ((value.caption.is_none() as u8) << 1)
        | ((value.video_url.is_none() as u8) << 2)
        | ((value.md5.is_none() as u8) << 3);
    Ok(Moment {
        id,
        user_uid,
        thumbnail_url,
        video_url: nonempty(raw_text(value.video_url)),
        caption: raw_text(value.caption),
        overlays_json,
        missing_fields,
        overlay,
        timestamp_seconds: seconds,
        timestamp_nanoseconds,
        md5: raw_text(value.md5),
        group_id: nonempty(raw_text(value.group_id)),
        group_conversation_only: value.group_conversation_only.and_then(|v| serde_json::from_str::<bool>(v.get()).ok()).unwrap_or(false),
    })
}

// Unwrap nested Firestore values without dropping unknown overlay data.
fn unwrap_firestore_value(value: &Value) -> Value {
    if let Some(map) = value.get("mapValue") {
        let fields = map.get("fields").and_then(Value::as_object);
        return Value::Object(
            fields
                .into_iter()
                .flatten()
                .map(|(k, v)| (k.clone(), unwrap_firestore_value(v)))
                .collect(),
        );
    }
    if let Some(array) = value.get("arrayValue") {
        return Value::Array(
            array
                .get("values")
                .and_then(Value::as_array)
                .into_iter()
                .flatten()
                .map(unwrap_firestore_value)
                .collect(),
        );
    }
    if let Some(n) = value.get("integerValue") {
        return n
            .as_i64()
            .or_else(|| n.as_str()?.parse().ok())
            .map(Value::from)
            .unwrap_or_else(|| n.clone());
    }
    for key in [
        "stringValue",
        "doubleValue",
        "booleanValue",
        "timestampValue",
        "nullValue",
    ] {
        if let Some(v) = value.get(key) {
            return if key == "nullValue" {
                Value::Null
            } else {
                v.clone()
            };
        }
    }
    value.clone()
}

#[derive(Deserialize)]
struct HistoryRow<'a> {
    #[serde(borrow, default)]
    document: Option<HistoryDocument<'a>>,
    #[serde(borrow, default)]
    error: Raw<'a>,
    #[serde(borrow, default, rename = "readTime")]
    read_time: Raw<'a>,
}

#[derive(Deserialize)]
struct HistoryDocument<'a> {
    #[serde(borrow, default)]
    name: Raw<'a>,
    #[serde(borrow, default)]
    fields: Option<FirestoreFields<'a>>,
}

/// Firestore `fields` object; each entry is a `{stringValue: ...}` wrapper.
#[derive(Deserialize, Default)]
struct FirestoreFields<'a> {
    #[serde(borrow, default)]
    group_id: Fs<'a>,
    #[serde(borrow, default)]
    group_conversation_only: Fs<'a>,
    #[serde(borrow, default)]
    user: Fs<'a>,
    #[serde(borrow, default)]
    canonical_uid: Fs<'a>,
    #[serde(borrow, default)]
    thumbnail_url: Fs<'a>,
    #[serde(borrow, default)]
    video_url: Fs<'a>,
    #[serde(borrow, default)]
    caption: Fs<'a>,
    #[serde(borrow, default)]
    md5: Fs<'a>,
    #[serde(borrow, default)]
    date: Fs<'a>,
    #[serde(borrow, default)]
    overlays: Raw<'a>,
    #[serde(borrow, default)]
    sender: Fs<'a>,
    #[serde(borrow, default)]
    body: Fs<'a>,
    #[serde(borrow, default)]
    created_at: Fs<'a>,
    #[serde(borrow, default)]
    deleted_moment: Fs<'a>,
    #[serde(borrow, default)]
    client_token: Fs<'a>,
    #[serde(borrow, default)]
    reply_moment: Fs<'a>,
    #[serde(borrow, default)]
    reactions: Fs<'a>,
    #[serde(borrow, default)]
    emoji: Fs<'a>,
}

#[derive(Deserialize)]
struct FsWrapper<'a> {
    #[serde(borrow, default, rename = "booleanValue")]
    boolean_value: Raw<'a>,
    #[serde(borrow, default, rename = "stringValue")]
    string_value: Raw<'a>,
    #[serde(borrow, default, rename = "timestampValue")]
    timestamp_value: Raw<'a>,
    #[serde(borrow, default, rename = "nullValue")]
    null_value: Raw<'a>,
    #[serde(borrow, default, rename = "arrayValue")]
    array_value: Raw<'a>,
}

fn firestore_string(value: &Fs<'_>) -> String {
    value
        .as_ref()
        .map(|wrapper| raw_text(wrapper.string_value))
        .unwrap_or_default()
}

fn firestore_timestamp(value: &Fs<'_>) -> Result<(i64, u32), CoreError> {
    let text = value
        .as_ref()
        .map(|wrapper| raw_text(wrapper.timestamp_value))
        .filter(|text| !text.is_empty())
        .ok_or(CoreError::Invalid("missing Firestore timestamp"))?;
    parse_rfc3339(&text)
}

/// Parse a Firestore RFC 3339 timestamp to (epoch seconds, nanoseconds).
///
/// This is a strict hand-written parser rather than a general datetime
/// library call: the accepted shape and range are exactly what the
/// previous Chrono-based implementation accepted (verified against
/// Chrono on a 25k-case corpus including mutated inputs), including
/// rejecting leap seconds and offsets without a colon, truncating
/// fractional seconds past nanosecond precision, and accepting
/// Firestore's maximum 9999-12-31T23:59:59.999999999Z. It also avoids
/// paying general-purpose parser overhead for every timestamp in a feed.
fn parse_rfc3339(text: &str) -> Result<(i64, u32), CoreError> {
    let invalid = || CoreError::Invalid("invalid Firestore timestamp");
    let b = text.as_bytes();
    if b.len() < 20
        || b[4] != b'-'
        || b[7] != b'-'
        || !matches!(b[10], b'T' | b't' | b' ')
        || b[13] != b':'
        || b[16] != b':'
        || ![0, 1, 2, 3, 5, 6, 8, 9, 11, 12, 14, 15, 17, 18]
            .iter()
            .all(|&i| b[i].is_ascii_digit())
    {
        return Err(invalid());
    }
    let num = |i: usize, n: usize| -> i64 {
        b[i..i + n]
            .iter()
            .fold(0i64, |acc, c| acc * 10 + i64::from(c - b'0'))
    };
    let (year, month, day) = (num(0, 4), num(5, 2) as u32, num(8, 2) as u32);
    let (hour, minute, second) = (num(11, 2), num(14, 2), num(17, 2));
    if !(1..=12).contains(&month) || hour > 23 || minute > 59 || second > 60 {
        return Err(invalid());
    }
    let leap_year = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0);
    let days_in_month = [
        31,
        if leap_year { 29 } else { 28 },
        31,
        30,
        31,
        30,
        31,
        31,
        30,
        31,
        30,
        31,
    ][(month - 1) as usize];
    if day == 0 || day > days_in_month {
        return Err(invalid());
    }
    let mut index = 19;
    let mut nanos: i64 = 0;
    if b.get(index) == Some(&b'.') {
        index += 1;
        let start = index;
        while b.get(index).is_some_and(u8::is_ascii_digit) {
            index += 1;
        }
        if index == start {
            return Err(invalid());
        }
        let digits = (index - start).min(9);
        for &c in &b[start..start + digits] {
            nanos = nanos * 10 + i64::from(c - b'0');
        }
        for _ in digits..9 {
            nanos *= 10;
        }
    }
    let offset_seconds = match &b[index..] {
        [b'Z'] | [b'z'] => 0,
        [sign @ (b'+' | b'-'), h1, h2, b':', m1, m2]
            if h1.is_ascii_digit()
                && h2.is_ascii_digit()
                && m1.is_ascii_digit()
                && m2.is_ascii_digit() =>
        {
            let hours = i64::from(h1 - b'0') * 10 + i64::from(h2 - b'0');
            let minutes = i64::from(m1 - b'0') * 10 + i64::from(m2 - b'0');
            if hours > 23 || minutes > 59 {
                return Err(invalid());
            }
            let magnitude = hours * 3600 + minutes * 60;
            if *sign == b'-' {
                -magnitude
            } else {
                magnitude
            }
        }
        _ => return Err(invalid()),
    };
    // Leap seconds stay rejected, as they were via Chrono's sub-second
    // range check; Firestore never emits them.
    if second == 60 {
        return Err(CoreError::Invalid("Firestore timestamp out of range"));
    }
    let seconds = days_from_civil(year, month, day) * 86_400 + hour * 3600 + minute * 60 + second
        - offset_seconds;
    if !(-62_135_596_800..=253_402_300_799).contains(&seconds) {
        return Err(CoreError::Invalid("Firestore timestamp out of range"));
    }
    Ok((seconds, nanos as u32))
}

/// Days since 1970-01-01 for a proleptic Gregorian date
/// (Howard Hinnant's days_from_civil algorithm).
fn days_from_civil(year: i64, month: u32, day: u32) -> i64 {
    let year = if month <= 2 { year - 1 } else { year };
    let era = if year >= 0 { year } else { year - 399 } / 400;
    let year_of_era = year - era * 400;
    let month_prime = if month > 2 { month - 3 } else { month + 9 } as i64;
    let day_of_year = (153 * month_prime + 2) / 5 + i64::from(day) - 1;
    let day_of_era = year_of_era * 365 + year_of_era / 4 - year_of_era / 100 + day_of_year;
    era * 146_097 + day_of_era - 719_468
}

fn timestamp_millis(value: &Fs<'_>) -> Result<i64, CoreError> {
    firestore_timestamp(value).map(|(seconds, nanos)| {
        seconds
            .saturating_mul(1000)
            .saturating_add(i64::from(nanos / 1_000_000))
    })
}

fn nonempty(value: String) -> Option<String> {
    (!value.is_empty()).then_some(value)
}

pub fn parse_history_response(
    bytes: &[u8],
    own_uid: &str,
    own_only: bool,
    limit: usize,
) -> Result<HistoryPage, CoreError> {
    check_size(bytes)?;
    let rows: Vec<&RawValue> = serde_json::from_slice(bytes)
        .map_err(|_| CoreError::Invalid("history response is not an array"))?;
    let mut partial = false;
    let mut documents: Vec<HistoryDocument<'_>> = Vec::new();
    for row in &rows {
        if !row.get().trim_start().starts_with('{') {
            partial = true;
            continue;
        }
        let Ok(row) = serde_json::from_str::<HistoryRow<'_>>(row.get()) else {
            partial = true;
            continue;
        };
        if row.error.is_some() || (row.document.is_none() && row.read_time.is_none()) {
            partial = true;
        }
        if let Some(document) = row.document {
            documents.push(document);
        }
    }
    let mut moments = Vec::with_capacity(documents.len());
    for document in &documents {
        let Some(fields) = &document.fields else {
            partial = true;
            continue;
        };
        let owner = firestore_string(&fields.user);
        if own_only && !owner.is_empty() && owner != own_uid {
            continue;
        }
        let name = raw_text(document.name);
        if name.is_empty() {
            partial = true;
        }
        let id = {
            let value = firestore_string(&fields.canonical_uid);
            if value.is_empty() {
                name.rsplit('/').next().unwrap_or_default().to_owned()
            } else {
                value
            }
        };
        let thumbnail_url = firestore_string(&fields.thumbnail_url);
        let Ok(timestamp) = firestore_timestamp(&fields.date) else {
            partial = true;
            continue;
        };
        if id.is_empty() || owner.is_empty() || thumbnail_url.is_empty() {
            partial = true;
            continue;
        }
        let overlays = fields
            .overlays
            .and_then(|raw| serde_json::from_str::<Value>(raw.get()).ok())
            .map(|value| unwrap_firestore_value(&value));
        let (overlays_json, overlay) = crate::overlay::decode(overlays.as_ref());
        let missing_fields = (fields.overlays.is_none() as u8)
            | ((fields.caption.is_none() as u8) << 1)
            | ((fields.video_url.is_none() as u8) << 2)
            | ((fields.md5.is_none() as u8) << 3);
        moments.push(Moment {
            id,
            user_uid: owner,
            thumbnail_url,
            video_url: nonempty(firestore_string(&fields.video_url)),
            caption: firestore_string(&fields.caption),
            overlays_json,
            missing_fields,
            overlay,
            timestamp_seconds: timestamp.0,
            timestamp_nanoseconds: timestamp.1,
            md5: firestore_string(&fields.md5),
            group_id: nonempty(firestore_string(&fields.group_id)),
            group_conversation_only: fields.group_conversation_only.as_ref().and_then(|v| v.boolean_value)
                .and_then(|v| serde_json::from_str::<bool>(v.get()).ok()).unwrap_or(false),
        });
    }
    let cursor = if documents.len() >= limit {
        documents.iter().rev().find_map(|document| {
            let fields = document.fields.as_ref()?;
            firestore_timestamp(&fields.date).ok()?;
            let date = fields.date.as_ref().map(|w| raw_text(w.timestamp_value))?;
            if date.is_empty() {
                return None;
            }
            let name = raw_text(document.name);
            if name.is_empty() {
                return None;
            }
            Some((date, name))
        })
    } else {
        None
    };
    let (next_timestamp, next_document) = cursor.unzip();
    Ok(HistoryPage {
        moments,
        next_timestamp,
        next_document,
        partial,
    })
}

#[derive(Deserialize)]
struct ChatRoot<'a> {
    #[serde(borrow, default)]
    error: Raw<'a>,
    #[serde(borrow, default)]
    documents: Option<Vec<ChatDocument<'a>>>,
    #[serde(borrow, default, rename = "nextPageToken")]
    next_page_token: Raw<'a>,
}

#[derive(Deserialize)]
struct ChatDocument<'a> {
    #[serde(borrow, default)]
    name: Raw<'a>,
    #[serde(borrow, default)]
    fields: Option<FirestoreFields<'a>>,
}

pub fn parse_chat_response(bytes: &[u8]) -> Result<ChatPage, CoreError> {
    check_size(bytes)?;
    let root: ChatRoot<'_> = serde_json::from_slice(bytes)
        .map_err(|_| CoreError::Invalid("invalid Firestore chat response"))?;
    if root.error.is_some() {
        return Err(CoreError::Invalid("invalid Firestore chat response"));
    }
    let documents = root.documents.unwrap_or_default();
    let mut seen = std::collections::HashSet::with_capacity(documents.len());
    let mut messages = Vec::new();
    for document in &documents {
        let fields = document
            .fields
            .as_ref()
            .ok_or(CoreError::Invalid("chat document has no fields"))?;
        let id = raw_text(document.name)
            .rsplit('/')
            .next()
            .unwrap_or_default()
            .to_owned();
        let sender_uid = firestore_string(&fields.sender);
        let body = firestore_string(&fields.body);
        let created_at_ms = timestamp_millis(&fields.created_at)?;
        let deleted = fields
            .deleted_moment
            .as_ref()
            .is_some_and(|wrapper| wrapper.null_value.is_none());
        let thumbnail_url = if deleted {
            None
        } else {
            nonempty(firestore_string(&fields.thumbnail_url))
        };
        if id.is_empty() || sender_uid.is_empty() || (body.is_empty() && thumbnail_url.is_none()) {
            continue;
        }
        let reactions = parse_reactions(&fields.reactions)?;
        if !seen.insert(id.clone()) {
            continue;
        }
        messages.push(ChatMessage {
            id,
            sender_uid,
            body,
            created_at_ms,
            client_token: nonempty(firestore_string(&fields.client_token)),
            reply_moment_uid: nonempty(firestore_string(&fields.reply_moment)),
            thumbnail_url,
            reactions,
        });
    }
    messages.sort_by(|a, b| {
        a.created_at_ms
            .cmp(&b.created_at_ms)
            .then_with(|| a.id.cmp(&b.id))
    });
    let next_page_token = nonempty(raw_text(root.next_page_token));
    Ok(ChatPage {
        messages,
        next_page_token,
    })
}

#[derive(Deserialize)]
struct ReactionValues<'a> {
    #[serde(borrow, default)]
    values: Option<Vec<ReactionMap<'a>>>,
}

#[derive(Deserialize)]
struct ReactionMap<'a> {
    #[serde(borrow, default, rename = "mapValue")]
    map_value: Option<ReactionFields<'a>>,
}

#[derive(Deserialize)]
struct ReactionFields<'a> {
    #[serde(borrow, default)]
    fields: Option<FirestoreFields<'a>>,
}

fn parse_reactions(value: &Fs<'_>) -> Result<Vec<Reaction>, CoreError> {
    let values = value
        .as_ref()
        .and_then(|wrapper| wrapper.array_value)
        .and_then(|raw| serde_json::from_str::<ReactionValues<'_>>(raw.get()).ok())
        .and_then(|values| values.values)
        .unwrap_or_default();
    let mut result = Vec::new();
    for value in &values {
        let fields = value
            .map_value
            .as_ref()
            .and_then(|map| map.fields.as_ref())
            .ok_or(CoreError::Invalid("invalid reaction fields"))?;
        let sender_uid = firestore_string(&fields.sender);
        let emoji = firestore_string(&fields.emoji);
        if sender_uid.is_empty() || emoji.is_empty() {
            continue;
        }
        let created_at_ms = timestamp_millis(&fields.created_at).unwrap_or(0);
        result.push(Reaction {
            sender_uid,
            emoji,
            created_at_ms,
        });
    }
    Ok(result)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn feed_parses_moments_dedupes_and_keeps_overlay() {
        let body = br#"{"result":{"status":200,"sync_token":"tok","data":{"data":[
            {"canonical_uid":"m1","user":"u1","thumbnail_url":"https://t/1","caption":"hi","group_id":"g1","group_conversation_only":true,
             "md5":"abc","date":{"_seconds":1765500000,"_nanoseconds":123456789},
             "overlays":[{"overlay_type":"caption","alt_text":"hi","data":{"type":"standard","text":"hi"}}]},
            {"canonical_uid":"m1","user":"u1","thumbnail_url":"https://t/1","date":{"_seconds":1}},
            {"id":"m2","user":"u2","thumbnail_url":"https://t/2","video_url":"https://v/2",
             "date":{"_seconds":"1765500100","_nanoseconds":"5"}}
        ]}}}"#;
        let feed = parse_feed_response(body).unwrap();
        assert!(!feed.not_modified);
        assert_eq!(feed.sync_token.as_deref(), Some("tok"));
        assert_eq!(feed.moments.len(), 2);
        let first = &feed.moments[0];
        assert_eq!(first.id, "m1");
        assert_eq!(first.group_id.as_deref(), Some("g1"));
        assert!(first.group_conversation_only);
        assert_eq!(first.timestamp_nanoseconds, 123456789);
        assert_eq!(first.missing_fields, 0b0100); // only video_url absent
        assert_eq!(first.overlay.as_ref().unwrap().kind, "standard");
        assert!(first.overlays_json.contains("standard"));
        let second = &feed.moments[1];
        assert_eq!(second.id, "m2");
        assert!(second.group_id.is_none());
        assert!(!second.group_conversation_only);
        assert_eq!(second.timestamp_seconds, 1765500100);
        assert_eq!(second.missing_fields, 0b1011); // overlays, caption, md5 absent
        assert_eq!(second.overlays_json, "[]");
    }

    #[test]
    fn feed_status_handling() {
        let feed = parse_feed_response(br#"{"result":{"status":304,"sync_token":"t"}}"#).unwrap();
        assert!(feed.not_modified);
        assert!(feed.moments.is_empty());
        let err =
            parse_feed_response(br#"{"result":{"status":500,"errors":["boom"]}}"#).unwrap_err();
        assert_eq!(err.to_string(), "server status 500: boom");
        assert!(parse_feed_response(br#"{"result":{"data":[]}}"#).is_err());
        assert!(parse_feed_response(b"not json").is_err());
        // Bare array data and bare root both work.
        let feed = parse_feed_response(br#"{"status":200,"data":[]}"#).unwrap();
        assert!(feed.moments.is_empty());
    }

    #[test]
    fn history_parses_firestore_documents_and_cursor() {
        let body = br#"[
            {"document":{"name":"projects/p/databases/d/documents/moments/m1","fields":{
                "user":{"stringValue":"u1"},"canonical_uid":{"stringValue":"m1"},
                "thumbnail_url":{"stringValue":"https://t/1"},"caption":{"stringValue":"hi"},
                "date":{"timestampValue":"2026-12-12T00:00:00.123456789Z"},
                "overlays":{"arrayValue":{"values":[{"mapValue":{"fields":{
                    "overlay_type":{"stringValue":"caption"},
                    "data":{"mapValue":{"fields":{"type":{"stringValue":"standard"},
                        "text":{"stringValue":"hi"}}}}
                }}}]}}
            }}},
            {"error":{"code":404}},
            {"document":{"name":"projects/p/databases/d/documents/moments/m2","fields":{
                "user":{"stringValue":"u2"},"thumbnail_url":{"stringValue":"https://t/2"},
                "date":{"timestampValue":"2026-12-11T00:00:00Z"}
            }}}
        ]"#;
        let page = parse_history_response(body, "u1", false, 2).unwrap();
        assert!(page.partial);
        assert_eq!(page.moments.len(), 2);
        assert_eq!(page.moments[0].overlay.as_ref().unwrap().text, "hi");
        assert_eq!(
            page.next_document.as_deref(),
            Some("projects/p/databases/d/documents/moments/m2")
        );
        assert_eq!(page.next_timestamp.as_deref(), Some("2026-12-11T00:00:00Z"));
        let own = parse_history_response(body, "u1", true, 2).unwrap();
        assert_eq!(own.moments.len(), 1);
    }

    #[test]
    fn chat_parses_sorts_dedupes_and_reactions() {
        let body = br#"{"nextPageToken":"next","documents":[
            {"name":"projects/p/databases/d/documents/chats/c/messages/m2","fields":{
                "sender":{"stringValue":"u2"},"body":{"stringValue":"second"},
                "created_at":{"timestampValue":"2026-12-12T00:01:00Z"},
                "reactions":{"arrayValue":{"values":[{"mapValue":{"fields":{
                    "sender":{"stringValue":"u1"},"emoji":{"stringValue":"\u2764\ufe0f"},
                    "created_at":{"timestampValue":"2026-12-12T00:02:00Z"}}}}]}}
            }},
            {"name":"projects/p/databases/d/documents/chats/c/messages/m1","fields":{
                "sender":{"stringValue":"u1"},"body":{"stringValue":"first"},
                "created_at":{"timestampValue":"2026-12-12T00:00:00Z"},
                "deleted_moment":{"timestampValue":"2026-12-12T00:03:00Z"},
                "thumbnail_url":{"stringValue":"https://t/gone"}
            }},
            {"name":"projects/p/databases/d/documents/chats/c/messages/m2","fields":{
                "sender":{"stringValue":"u2"},"body":{"stringValue":"dupe"},
                "created_at":{"timestampValue":"2026-12-12T00:01:00Z"}
            }}
        ]}"#;
        let page = parse_chat_response(body).unwrap();
        assert_eq!(page.next_page_token.as_deref(), Some("next"));
        assert_eq!(page.messages.len(), 2);
        assert_eq!(page.messages[0].id, "m1");
        assert_eq!(page.messages[0].thumbnail_url, None);
        assert_eq!(page.messages[1].reactions.len(), 1);
        assert_eq!(page.messages[1].reactions[0].emoji, "❤️");
        assert!(parse_chat_response(br#"{"error":{"code":403}}"#).is_err());
        assert_eq!(parse_chat_response(br#"{}"#).unwrap().messages.len(), 0);
    }
    #[test]
    fn feed_tolerates_null_wrong_types_and_unknown_fields() {
        // Explicit nulls and wrong types degrade to empty fields like the
        // old DOM parser (as_str().unwrap_or_default()); unknown fields are
        // skipped; unicode escapes decode.
        let body = br#"{"result":{"status":200,"unknown":{"deep":[1,2,3]},"data":[
            {"canonical_uid":"m1","user":"u1","thumbnail_url":"https://t/1","caption":"caf\u00e9 \ud83d\ude00",
             "video_url":null,"md5":true,"date":{"_seconds":1765500000},"extra":"x"},
            null,
            "garbage"
        ]}}"#;
        let feed = parse_feed_response(body).unwrap();
        assert_eq!(feed.moments.len(), 1);
        let m = &feed.moments[0];
        assert_eq!(m.user_uid, "u1");
        assert_eq!(m.thumbnail_url, "https://t/1");
        assert_eq!(m.caption, "café 😀");
        assert_eq!(m.video_url, None);
        // Object row without identity/date rejects the batch, as before.
        assert!(parse_feed_response(
            br#"{"result":{"status":200,"data":[{"canonical_uid":"","date":null}]}}"#
        )
        .is_err());
    }

    #[test]
    fn feed_rejects_malformed_and_overflow_status() {
        assert!(parse_feed_response(b"").is_err());
        assert!(parse_feed_response(br#"{"result":{"status":200,"data":["#).is_err());
        assert!(
            parse_feed_response(br#"{"result":{"status":99999999999999999999,"data":[]}}"#)
                .is_err()
        );
        assert!(parse_feed_response(br#"{"result":{"status":"200","data":[]}}"#).is_err());
        assert!(parse_feed_response(br#"{"result":{"status":200.0,"data":[]}}"#).is_err());
        let feed = parse_feed_response(br#"{"result":{"status":200,"data":{"data":[]}}}"#).unwrap();
        assert!(feed.moments.is_empty());
    }

    #[test]
    fn history_and_chat_tolerate_empty_and_wrong_shapes() {
        let page = parse_history_response(b"[]", "u1", false, 24).unwrap();
        assert!(page.moments.is_empty() && !page.partial);
        assert!(parse_history_response(b"{}", "u1", false, 24).is_err());
        let page = parse_history_response(
            br#"[null,{"document":null},{"document":{"fields":null}}]"#,
            "u1",
            false,
            24,
        )
        .unwrap();
        assert!(page.partial);
        let chat = parse_chat_response(br#"{"documents":[]}"#).unwrap();
        assert!(chat.messages.is_empty());
        assert!(parse_chat_response(b"[1,2]").is_err());
        assert!(parse_chat_response(br#"{"documents":[{"name":"x"}]}"#).is_err());
    }

    #[test]
    fn rfc3339_parsing_matches_previous_chrono_behaviour() {
        // Canonical Firestore shape, UTC and offset forms.
        assert_eq!(
            parse_rfc3339("2026-12-15T12:00:00Z"),
            Ok((1_797_336_000, 0))
        );
        assert_eq!(
            parse_rfc3339("2026-12-15T19:00:00+07:00"),
            Ok((1_797_336_000, 0))
        );
        assert_eq!(
            parse_rfc3339("2026-12-15T07:00:00-05:00"),
            Ok((1_797_336_000, 0))
        );
        // Fractional seconds at nanosecond precision.
        assert_eq!(
            parse_rfc3339("2026-12-15T12:00:00.123456789Z"),
            Ok((1_797_336_000, 123_456_789))
        );
        // Pre-epoch fractional instant normalises to a floored second
        // plus positive nanos, exactly like Chrono did.
        assert_eq!(
            parse_rfc3339("1969-12-31T23:59:59.5Z"),
            Ok((-1, 500_000_000))
        );
        assert_eq!(parse_rfc3339("1970-01-01T00:00:00Z"), Ok((0, 0)));
        // Leap seconds stay rejected; Firestore never emits them.
        assert!(parse_rfc3339("2016-12-31T23:59:60Z").is_err());
        // Invalid shapes and values stay rejected.
        for invalid in [
            "",
            "2026-12-15",
            "2026-12-15T12:00:00",
            "2026-13-15T12:00:00Z",
            "2026-02-30T12:00:00Z",
            "2026-12-15T25:00:00Z",
            "not-a-timestamp",
        ] {
            assert!(parse_rfc3339(invalid).is_err(), "{invalid}");
        }
        // Range limits are unchanged (0001-01-01 .. 9999-12-31), including
        // Firestore's maximum timestamp past Jiff's own representable max.
        assert!(parse_rfc3339("0001-01-01T00:00:00Z").is_ok());
        assert_eq!(
            parse_rfc3339("9999-12-31T23:59:59.999999999Z"),
            Ok((253_402_300_799, 999_999_999))
        );
        assert_eq!(
            parse_rfc3339("9999-12-31T23:59:59+07:00"),
            Ok((253_402_275_599, 0))
        );
        // Chrono truncated fractional seconds past nanosecond precision.
        assert_eq!(
            parse_rfc3339("2026-12-15T12:00:00.1234567890Z"),
            Ok((1_797_336_000, 123_456_789))
        );
        // Shapes Jiff would accept but Chrono rejected stay rejected.
        for invalid in [
            "2026-12-15T12:00:00+0700",
            "2026-12-15T12:00:00+07",
            "2026-12-15T12:00Z",
            "2026-12-15T12:00:00+07:00:30",
            "2026-12-15T12:00:00Z[UTC]",
            "2026-12-15T12:00:00.Z",
        ] {
            assert!(parse_rfc3339(invalid).is_err(), "{invalid}");
        }
        // Chrono also accepted a space separator and lowercase t/z.
        assert_eq!(
            parse_rfc3339("2026-12-15 12:00:00Z"),
            Ok((1_797_336_000, 0))
        );
        assert_eq!(
            parse_rfc3339("2026-12-15t12:00:00z"),
            Ok((1_797_336_000, 0))
        );
    }
}
