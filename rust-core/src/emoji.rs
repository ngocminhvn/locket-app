//! Emoji keyword search over the bundled CLDR TSV. Kotlin keeps ownership of
//! normalization, glyph checks and result rendering; Rust only scans the
//! 3.9k-entry table, which is a linear `contains` walk in Kotlin today.

use std::sync::OnceLock;

static INDEX: OnceLock<Vec<(String, String)>> = OnceLock::new();

pub fn load(tsv: &[u8]) -> bool {
    let Ok(text) = std::str::from_utf8(tsv) else {
        return false;
    };
    let entries: Vec<(String, String)> = text
        .lines()
        .filter(|line| !line.starts_with('#'))
        .filter_map(|line| {
            let split = line.find('\t')?;
            if split == 0 {
                None
            } else {
                Some((line[..split].to_owned(), line[split + 1..].to_owned()))
            }
        })
        .collect();
    if entries.is_empty() {
        return false;
    }
    let _ = INDEX.set(entries);
    INDEX.get().is_some()
}

/// Indices into the loaded table, in table order, matching the Kotlin rule:
/// raw query inside the emoji itself, or every normalized word inside the
/// keyword text.
pub fn search(raw: &str, words: &[&str]) -> Option<Vec<i32>> {
    let entries = INDEX.get()?;
    let mut out = Vec::new();
    for (index, (emoji, keywords)) in entries.iter().enumerate() {
        if emoji.contains(raw)
            || (!words.is_empty() && words.iter().all(|word| keywords.contains(word)))
        {
            out.push(index as i32);
        }
    }
    Some(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn search_matches_kotlin_rule() {
        assert!(load("😀\tgrinning face | mat cuoi\n😃\tbig eyes | mat to\n# comment\n".as_bytes()));
        assert_eq!(search("cuoi", &["cuoi"]), Some(vec![0]));
        assert_eq!(search("mat", &["mat"]), Some(vec![0, 1]));
        assert_eq!(search("mat to", &["mat", "to"]), Some(vec![1]));
        assert_eq!(search("😃", &[]), Some(vec![1]));
        assert_eq!(search("xyz", &["xyz"]), Some(vec![]));
    }
}
