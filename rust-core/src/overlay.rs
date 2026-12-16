use serde::Deserialize;
use serde_json::value::RawValue;
use serde_json::Value;
use std::borrow::Cow;

const MAX_OVERLAY_BYTES: usize = 64 * 1024;
const MAX_TEXT_BYTES: usize = 4096;
const MAX_COLORS: usize = 16;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CaptionOverlay {
    pub(crate) kind: String,
    pub(crate) text: String,
    pub(crate) alt_text: String,
    pub(crate) foreground: u32,
    pub(crate) colors: Vec<u32>,
    pub(crate) max_lines: u8,
    pub(crate) icon_kind: String,
    pub(crate) icon_data: String,
    pub(crate) icon_color: u32,
    pub(crate) rating_bits: u32,
    pub(crate) comment: String,
    pub(crate) spotify_url: String,
    pub(crate) link_url: String,
    pub(crate) cloud_cover_bits: Option<u32>,
    pub(crate) snow: bool,
    pub(crate) blur: String,
    pub(crate) background_image: String,
}

pub(crate) fn decode(value: Option<&Value>) -> (String, Option<CaptionOverlay>) {
    let Some(value) = value.filter(|v| v.is_array()) else {
        return ("[]".to_owned(), None);
    };
    let raw = value.to_string();
    let caption = (raw.len() <= MAX_OVERLAY_BYTES)
        .then(|| value.as_array()?.iter().find_map(parse_caption))
        .flatten();
    (raw, caption)
}

/// Typed-parse path: keep the server's overlay JSON verbatim instead of
/// re-serializing a DOM tree; only the small overlay subtree is parsed.
pub(crate) fn decode_raw(
    value: Option<&serde_json::value::RawValue>,
) -> (String, Option<CaptionOverlay>) {
    let Some(value) = value.filter(|v| v.get().trim_start().starts_with('[')) else {
        return ("[]".to_owned(), None);
    };
    let raw = value.get().to_owned();
    let caption = (raw.len() <= MAX_OVERLAY_BYTES)
        .then(|| {
            let parsed: Vec<OverlayRow<'_>> = serde_json::from_str(&raw).ok()?;
            parsed.iter().find_map(parse_caption_raw)
        })
        .flatten();
    (raw, caption)
}

type Raw<'a> = Option<&'a RawValue>;

#[derive(Deserialize)]
struct OverlayRow<'a> {
    #[serde(borrow, default)]
    overlay_type: Raw<'a>,
    #[serde(borrow, default)]
    alt_text: Raw<'a>,
    #[serde(borrow, default)]
    data: Option<OverlayData<'a>>,
}

#[derive(Deserialize)]
struct OverlayData<'a> {
    #[serde(borrow, default, rename = "type")]
    kind: Raw<'a>,
    #[serde(borrow, default)]
    text: Raw<'a>,
    #[serde(borrow, default)]
    text_color: Raw<'a>,
    #[serde(borrow, default)]
    max_lines: Raw<'a>,
    #[serde(borrow, default)]
    material_blur: Raw<'a>,
    #[serde(borrow, default)]
    effect: Raw<'a>,
    #[serde(borrow, default)]
    background: Option<OverlayBackground<'a>>,
    #[serde(borrow, default)]
    icon: Option<OverlayIcon<'a>>,
    #[serde(borrow, default)]
    payload: Option<OverlayPayload<'a>>,
}

#[derive(Deserialize)]
struct OverlayBackground<'a> {
    #[serde(borrow, default)]
    material_blur: Raw<'a>,
    #[serde(borrow, default)]
    colors: Option<Vec<&'a RawValue>>,
    #[serde(borrow, default)]
    image: Raw<'a>,
}

#[derive(Deserialize)]
struct OverlayIcon<'a> {
    #[serde(borrow, default, rename = "type")]
    kind: Raw<'a>,
    #[serde(borrow, default)]
    data: Raw<'a>,
    #[serde(borrow, default)]
    color: Raw<'a>,
}

#[derive(Deserialize, Default)]
struct OverlayPayload<'a> {
    #[serde(borrow, default)]
    colors: Raw<'a>,
    #[serde(borrow, default)]
    rating: Raw<'a>,
    #[serde(borrow, default)]
    comment: Raw<'a>,
    #[serde(borrow, default)]
    spotify_url: Raw<'a>,
    #[serde(borrow, default)]
    url: Raw<'a>,
    #[serde(borrow, default)]
    apple_music_url: Raw<'a>,
    #[serde(borrow, default)]
    location_name: Raw<'a>,
    #[serde(borrow, default)]
    location_coords: Option<Vec<&'a RawValue>>,
    #[serde(borrow, default)]
    cloud_cover: Raw<'a>,
    #[serde(borrow, default)]
    wk_condition: Raw<'a>,
}

fn raw_str(value: Raw<'_>) -> Option<Cow<'_, str>> {
    let value = value.filter(|v| v.get().trim_start().starts_with('"'))?;
    serde_json::from_str::<Cow<'_, str>>(value.get()).ok()
}

fn text_raw(value: Raw<'_>) -> String {
    let result = match value {
        Some(raw) if raw.get().trim_start().starts_with('"') => {
            raw_str(value).map(Cow::into_owned).unwrap_or_default()
        }
        Some(raw) => {
            let trimmed = raw.get().trim();
            if trimmed == "true" || trimmed == "false" || trimmed.parse::<f64>().is_ok() {
                trimmed.to_owned()
            } else {
                String::new()
            }
        }
        None => String::new(),
    };
    if result.len() <= MAX_TEXT_BYTES {
        result
    } else {
        String::new()
    }
}

fn number_raw(value: Raw<'_>) -> Option<f64> {
    let raw = value?;
    serde_json::from_str::<f64>(raw.get())
        .ok()
        .or_else(|| raw_str(value)?.parse().ok())
        .filter(|x| x.is_finite())
}

fn color_raw(value: Raw<'_>, fallback: u32) -> u32 {
    let Some(raw) = raw_str(value) else {
        return fallback;
    };
    let hex = raw.strip_prefix('#').unwrap_or(&raw);
    if !hex.bytes().all(|b| b.is_ascii_hexdigit()) {
        return fallback;
    }
    match (hex.len(), u32::from_str_radix(hex, 16)) {
        (6, Ok(rgb)) => 0xff00_0000 | rgb,
        (8, Ok(rgba)) => rgba.rotate_right(8),
        _ => fallback,
    }
}

fn parse_caption_raw(row: &OverlayRow<'_>) -> Option<CaptionOverlay> {
    if raw_str(row.overlay_type).as_deref() != Some("caption") {
        return None;
    }
    let data = row.data.as_ref()?;
    let kind = raw_str(data.kind)?;
    if !matches!(
        kind.as_ref(),
        "standard"
            | "review"
            | "weather"
            | "time"
            | "location"
            | "streak"
            | "static_content"
            | "music"
            | "star_sign"
            | "status"
            | "link"
            | "color_palette"
            | "poll"
    ) {
        return None;
    }
    let payload = data.payload.as_ref();
    let rating = payload
        .and_then(|p| number_raw(p.rating))
        .unwrap_or_default()
        .clamp(0.0, 5.0) as f32;
    let foreground = color_raw(data.text_color, 0xe6ff_ffff);
    let colors = data
        .background
        .as_ref()
        .and_then(|bg| bg.colors.as_ref())
        .filter(|values| {
            values.len() <= MAX_COLORS
                && values.iter().all(|v| v.get().trim_start().starts_with('"'))
        })
        .map(|values| {
            values
                .iter()
                .map(|v| color_raw(Some(v), 0x9900_0000))
                .collect()
        })
        .unwrap_or_default();
    let colors = if kind == "color_palette" {
        let palette = payload.and_then(|p| p.colors).and_then(|v| serde_json::from_str::<Value>(v.get()).ok());
        palette.as_ref().map(palette_colors).unwrap_or_default()
    } else { colors };
    let text_value = text_raw(data.text);
    let is_weather = kind == "weather";
    let link_url = match kind.as_ref() {
        "link" => valid_url(&text_raw(payload.and_then(|p| p.url))),
        "music" => valid_url(&text_raw(payload.and_then(|p| p.apple_music_url))),
        "location" => maps_url_raw(payload, &text_value),
        _ => String::new(),
    };
    Some(CaptionOverlay {
        kind: kind.into_owned(),
        link_url,
        text: text_value,
        alt_text: text_raw(row.alt_text),
        foreground,
        colors,
        max_lines: number_raw(data.max_lines).unwrap_or(4.0).clamp(1.0, 4.0) as u8,
        icon_kind: text_raw(data.icon.as_ref().and_then(|icon| icon.kind)),
        icon_data: text_raw(data.icon.as_ref().and_then(|icon| icon.data)),
        icon_color: color_raw(data.icon.as_ref().and_then(|icon| icon.color), foreground),
        rating_bits: rating.to_bits(),
        comment: text_raw(payload.and_then(|p| p.comment)),
        spotify_url: text_raw(payload.and_then(|p| p.spotify_url)),
        cloud_cover_bits: is_weather
            .then(|| payload.and_then(|p| number_raw(p.cloud_cover)))
            .flatten()
            .filter(|v| (0.0..=1.0).contains(v))
            .map(|v| (v as f32).to_bits()),
        snow: is_weather
            && (raw_str(data.effect).as_deref() == Some("snow")
                || matches!(
                    payload.and_then(|p| raw_str(p.wk_condition)).as_deref(),
                    Some(
                        "blizzard"
                            | "blowingSnow"
                            | "flurries"
                            | "heavySnow"
                            | "snow"
                            | "sunFlurries"
                            | "wintryMix"
                    )
                )),
        blur: {
            let nested = text_raw(data.background.as_ref().and_then(|bg| bg.material_blur));
            if nested.trim().is_empty() { text_raw(data.material_blur) } else { nested }
        },
        background_image: {
            let image = text_raw(data.background.as_ref().and_then(|bg| bg.image));
            if image.starts_with("https://") {
                image
            } else {
                String::new()
            }
        },
    })
}

fn maps_url_raw(payload: Option<&OverlayPayload<'_>>, fallback_name: &str) -> String {
    let name = {
        let named = text_raw(payload.and_then(|p| p.location_name));
        if named.trim().is_empty() {
            fallback_name.to_owned()
        } else {
            named
        }
    };
    let coord = |index: usize| -> Option<f64> {
        let raw = payload?.location_coords.as_ref()?.get(index)?;
        serde_json::from_str::<f64>(raw.get())
            .ok()
            .or_else(|| raw_str(Some(raw))?.parse().ok())
            .filter(|v| v.is_finite())
    };
    let query = match (coord(0), coord(1)) {
        (Some(lat), Some(lng)) if !name.trim().is_empty() => {
            format!("{name}@{},{}", java_double(lat), java_double(lng))
        }
        (Some(lat), Some(lng)) => format!("{},{}", java_double(lat), java_double(lng)),
        _ if !name.trim().is_empty() => name,
        _ => return String::new(),
    };
    format!(
        "https://www.google.com/maps/search/?api=1&query={}",
        form_encode(&query)
    )
}

fn text(value: &Value) -> String {
    let result = match value {
        Value::String(s) => s.clone(),
        Value::Number(_) | Value::Bool(_) => value.to_string(),
        _ => String::new(),
    };
    if result.len() <= MAX_TEXT_BYTES {
        result
    } else {
        String::new()
    }
}

fn number(value: &Value) -> Option<f64> {
    value
        .as_f64()
        .or_else(|| value.as_str()?.parse().ok())
        .filter(|x| x.is_finite())
}

fn color(value: &Value, fallback: u32) -> u32 {
    let Some(raw) = value.as_str() else {
        return fallback;
    };
    let hex = raw.strip_prefix('#').unwrap_or(raw);
    if !hex.bytes().all(|b| b.is_ascii_hexdigit()) {
        return fallback;
    }
    match (hex.len(), u32::from_str_radix(hex, 16)) {
        (6, Ok(rgb)) => 0xff00_0000 | rgb,
        (8, Ok(rgba)) => rgba.rotate_right(8),
        _ => fallback,
    }
}

fn palette_colors(value: &Value) -> Vec<u32> {
    value.as_array().into_iter().flatten().filter_map(|v| {
        let raw = v.as_str()?;
        let hex = raw.strip_prefix('#').unwrap_or(raw);
        if !matches!(hex.len(), 6 | 8) || !hex.bytes().all(|b| b.is_ascii_hexdigit()) { return None; }
        Some(color(v, 0))
    }).take(5).collect()
}

fn parse_caption(value: &Value) -> Option<CaptionOverlay> {
    if value["overlay_type"].as_str()? != "caption" {
        return None;
    }
    let data = &value["data"];
    let kind = data["type"].as_str()?;
    if !matches!(
        kind,
        "standard"
            | "review"
            | "weather"
            | "time"
            | "location"
            | "streak"
            | "static_content"
            | "music"
            | "star_sign"
            | "status"
            | "link"
            | "color_palette"
            | "poll"
    ) {
        return None;
    }
    let icon = &data["icon"];
    let payload = &data["payload"];
    let rating = number(&payload["rating"])
        .unwrap_or_default()
        .clamp(0.0, 5.0) as f32;
    let foreground = color(&data["text_color"], 0xe6ff_ffff);
    let colors = data["background"]["colors"]
        .as_array()
        .filter(|values| values.len() <= MAX_COLORS && values.iter().all(Value::is_string))
        .map(|values| values.iter().map(|v| color(v, 0x9900_0000)).collect())
        .unwrap_or_default();
    let colors = if kind == "color_palette" { palette_colors(&payload["colors"]) } else { colors };
    Some(CaptionOverlay {
        kind: kind.to_owned(),
        text: text(&data["text"]),
        alt_text: text(&value["alt_text"]),
        foreground,
        colors,
        max_lines: number(&data["max_lines"]).unwrap_or(4.0).clamp(1.0, 4.0) as u8,
        icon_kind: text(&icon["type"]),
        icon_data: text(&icon["data"]),
        icon_color: color(&icon["color"], foreground),
        rating_bits: rating.to_bits(),
        comment: text(&payload["comment"]),
        spotify_url: text(&payload["spotify_url"]),
        link_url: match kind {
            "link" => valid_url(&text(&payload["url"])),
            "music" => valid_url(&text(&payload["apple_music_url"])),
            "location" => maps_url(payload, &text(&data["text"])),
            _ => String::new(),
        },
        cloud_cover_bits: (kind == "weather")
            .then(|| number(&payload["cloud_cover"]))
            .flatten()
            .filter(|v| (0.0..=1.0).contains(v))
            .map(|v| (v as f32).to_bits()),
        snow: kind == "weather"
            && (data["effect"].as_str() == Some("snow")
                || matches!(
                    payload["wk_condition"].as_str(),
                    Some(
                        "blizzard"
                            | "blowingSnow"
                            | "flurries"
                            | "heavySnow"
                            | "snow"
                            | "sunFlurries"
                            | "wintryMix"
                    )
                )),
        blur: {
            let nested = text(&data["background"]["material_blur"]);
            if nested.trim().is_empty() { text(&data["material_blur"]) } else { nested }
        },
        background_image: {
            let image = text(&data["background"]["image"]);
            if image.starts_with("https://") {
                image
            } else {
                String::new()
            }
        },
    })
}

/// Mirror of Kotlin `LinkCaption.validUrl`: http(s), real host, no userinfo,
/// no whitespace/control. Returns the raw URL or empty.
fn valid_url(raw: &str) -> String {
    if raw.is_empty()
        || raw.len() > 4096
        || raw.chars().any(|c| c.is_whitespace() || c.is_control())
        || raw
            .chars()
            .any(|c| matches!(c, '<' | '>' | '"' | '{' | '}' | '|' | '\\' | '^' | '`'))
    {
        return String::new();
    }
    let Some((scheme, rest)) = raw.split_once("://") else {
        return String::new();
    };
    if !scheme.eq_ignore_ascii_case("http") && !scheme.eq_ignore_ascii_case("https") {
        return String::new();
    }
    let authority = rest.split(['/', '?', '#']).next().unwrap_or_default();
    if authority.is_empty() || authority.contains('@') {
        return String::new();
    }
    let host = authority
        .rsplit_once(':')
        .map(|(host, _)| host)
        .unwrap_or(authority);
    if host.is_empty() {
        return String::new();
    }
    raw.to_owned()
}

/// Mirror of Kotlin `CaptionOverlays.mapsUrl`.
fn maps_url(payload: &Value, fallback_name: &str) -> String {
    let name = {
        let named = text(&payload["location_name"]);
        if named.trim().is_empty() {
            fallback_name.to_owned()
        } else {
            named
        }
    };
    let coords = payload["location_coords"].as_array();
    let coord = |index: usize| -> Option<f64> {
        let value = coords?.get(index)?;
        value
            .as_f64()
            .or_else(|| value.as_str()?.parse().ok())
            .filter(|v| v.is_finite())
    };
    let query = match (coord(0), coord(1)) {
        (Some(lat), Some(lng)) if !name.trim().is_empty() => {
            format!("{name}@{},{}", java_double(lat), java_double(lng))
        }
        (Some(lat), Some(lng)) => format!("{},{}", java_double(lat), java_double(lng)),
        _ if !name.trim().is_empty() => name,
        _ => return String::new(),
    };
    format!(
        "https://www.google.com/maps/search/?api=1&query={}",
        form_encode(&query)
    )
}

/// Java `Double.toString` for coordinate-range values.
fn java_double(value: f64) -> String {
    if value.fract() == 0.0 && value.abs() < 1e7 {
        format!("{value:.1}")
    } else {
        format!("{value}")
    }
}

/// Java `URLEncoder.encode(value, "UTF-8")`.
fn form_encode(value: &str) -> String {
    let mut out = String::new();
    for byte in value.bytes() {
        match byte {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'.' | b'-' | b'*' | b'_' => {
                out.push(byte as char)
            }
            b' ' => out.push('+'),
            _ => out.push_str(&format!("%{byte:02X}")),
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn decode_carries_link_weather_and_background_fields() {
        let overlays = json!([{
            "overlay_type": "caption",
            "alt_text": "alt",
            "data": {
                "type": "link",
                "text": "site",
                "payload": {"url": "https://example.com/a?b=c"}
            }
        }]);
        let (_, caption) = decode(Some(&overlays));
        assert_eq!(caption.unwrap().link_url, "https://example.com/a?b=c");

        let overlays = json!([{
            "overlay_type": "caption",
            "data": {
                "type": "weather",
                "text": "2°",
                "material_blur": "regular",
                "background": {"image": "https://cdn.example/bg.jpg"},
                "payload": {"cloud_cover": 0.4, "wk_condition": "heavySnow"}
            }
        }]);
        let (_, caption) = decode(Some(&overlays));
        let caption = caption.unwrap();
        assert!(caption.snow);
        assert_eq!(caption.blur, "regular");
        assert_eq!(caption.background_image, "https://cdn.example/bg.jpg");
        assert_eq!(caption.cloud_cover_bits.map(f32::from_bits), Some(0.4f32));
    }

    #[test]
    fn nested_material_blur_matches_both_decoders() {
        for (background, expected) in [
            (json!({"material_blur": "regular"}), "regular"),
            (json!({"material_blur": ""}), "ultra_thin"),
            (json!({}), "ultra_thin"),
        ] {
            let overlays = json!([{"overlay_type": "caption", "data": {
                "type": "standard", "text": "caption", "material_blur": "ultra_thin",
                "background": background
            }}]);
            let raw = serde_json::value::RawValue::from_string(overlays.to_string()).unwrap();
            let (_, dom) = decode(Some(&overlays));
            let (_, typed) = decode_raw(Some(&raw));
            assert_eq!(dom, typed);
            let caption = dom.unwrap();
            assert_eq!(caption.blur, expected);
            assert_eq!(caption.foreground, 0xe6ff_ffff);
        }
    }

    #[test]
    fn palette_is_bounded_and_identical_in_both_decoders() {
        let overlays = json!([{"overlay_type": "caption", "data": {
            "type": "color_palette", "text": "#123456",
            "payload": {"colors": ["invalid", "#123456", "#abcdef", "#000000",
                "#ffffff", "#888888", "#222222"]}
        }}]);
        let raw = serde_json::value::RawValue::from_string(overlays.to_string()).unwrap();
        let (_, dom) = decode(Some(&overlays));
        let (_, typed) = decode_raw(Some(&raw));
        assert_eq!(dom, typed);
        assert_eq!(dom.unwrap().colors, vec![0xff12_3456, 0xffab_cdef, 0xff00_0000, 0xffff_ffff, 0xff88_8888]);
    }

    #[test]
    fn valid_url_rejects_userinfo_and_bad_schemes() {
        assert_eq!(valid_url("https://user@example.com"), "");
        assert_eq!(valid_url("ftp://example.com"), "");
        assert_eq!(valid_url("https://example.com/a b"), "");
        assert_eq!(valid_url("HTTPS://example.com"), "HTTPS://example.com");
    }
}
