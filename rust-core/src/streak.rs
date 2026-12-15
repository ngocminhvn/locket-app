use jiff::{tz::TimeZone, Timestamp};
use std::collections::HashMap;
use std::collections::HashSet;
use std::sync::{OnceLock, RwLock};

/// Resolving an IANA name reads and parses the platform zone database
/// entry (unlike chrono-tz's embedded static tables), so cache resolved
/// zones by name. Bounded: the app only ever asks for the device zone,
/// and extra names simply bypass the cache instead of growing it.
fn time_zone(name: &str) -> Option<TimeZone> {
    static CACHE: OnceLock<RwLock<HashMap<String, TimeZone>>> = OnceLock::new();
    let cache = CACHE.get_or_init(|| RwLock::new(HashMap::new()));
    if let Ok(zones) = cache.read() {
        if let Some(zone) = zones.get(name) {
            return Some(zone.clone());
        }
    }
    let zone = TimeZone::get(name).ok()?;
    if let Ok(mut zones) = cache.write() {
        if zones.len() < 8 {
            zones.insert(name.to_owned(), zone.clone());
        }
    }
    Some(zone)
}

/// Local calendar day numbers (days since 1970-01-01 in `tz`) that
/// contain at least one timestamp. A local day is exactly
/// floor((instant + zone offset at that instant) / 86400), which handles
/// DST transition days without materialising civil dates per post.
/// Timestamps outside the representable range are skipped, matching the
/// previous Chrono behaviour. The zone database comes from the platform
/// (Android's concatenated zoneinfo on device), not an embedded copy.
fn local_days(timestamps_seconds: &[i64], tz: &TimeZone) -> HashSet<i32> {
    timestamps_seconds
        .iter()
        .filter_map(|seconds| {
            let instant = Timestamp::from_second(*seconds).ok()?;
            let offset = i64::from(tz.to_offset(instant).seconds());
            Some((seconds + offset).div_euclid(86_400) as i32)
        })
        .collect()
}

fn local_today(now_millis: i64, tz: &TimeZone) -> Option<i32> {
    let now = Timestamp::from_millisecond(now_millis).ok()?;
    let offset_ms = i64::from(tz.to_offset(now).seconds()) * 1000;
    Some((now_millis + offset_ms).div_euclid(86_400_000) as i32)
}

pub fn calculate(
    timestamps_seconds: &[i64],
    now_millis: i64,
    timezone: &str,
) -> Result<i32, &'static str> {
    let tz = time_zone(timezone).ok_or("invalid timezone")?;
    let today = local_today(now_millis, &tz).ok_or("invalid current time")?;
    let days = local_days(timestamps_seconds, &tz);
    let mut day = if days.contains(&today) {
        today
    } else if days.contains(&(today - 1)) {
        today - 1
    } else {
        return Ok(0);
    };
    let mut count = 0i32;
    while days.contains(&day) {
        count = count.saturating_add(1);
        day -= 1;
    }
    Ok(count)
}

/// Local candidate: most recent missed day of a broken streak. A single
/// day is submitted per request; no minimum streak length or usage counter.
pub fn recovery_date(timestamps: &[i64], now_ms: i64, timezone: &str) -> Option<i32> {
    let tz = time_zone(timezone)?;
    let today = local_today(now_ms, &tz)?;
    let days = local_days(timestamps, &tz);
    // A streak breaks on the first missing calendar day after a real post.
    // Do not offer arbitrary old days once the user starts a new streak.
    let yesterday = today - 1;
    if days.contains(&yesterday) || !days.contains(&(yesterday - 1)) {
        return None;
    }
    let (year, month, day) = civil_from_days(i64::from(yesterday));
    Some(year as i32 * 10000 + month as i32 * 100 + day as i32)
}

/// Proleptic Gregorian (year, month, day) for a day number since
/// 1970-01-01 (Howard Hinnant's civil_from_days algorithm).
fn civil_from_days(days: i64) -> (i64, u32, u32) {
    let z = days + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let day_of_era = z - era * 146_097;
    let year_of_era =
        (day_of_era - day_of_era / 1460 + day_of_era / 36_524 - day_of_era / 146_096) / 365;
    let year = year_of_era + era * 400;
    let day_of_year = day_of_era - (365 * year_of_era + year_of_era / 4 - year_of_era / 100);
    let month_prime = (5 * day_of_year + 2) / 153;
    let day = (day_of_year - (153 * month_prime + 2) / 5 + 1) as u32;
    let month = if month_prime < 10 {
        month_prime + 3
    } else {
        month_prime - 9
    } as u32;
    (if month <= 2 { year + 1 } else { year }, month, day)
}

#[cfg(test)]
mod tests {
    use super::*;

    // 2026-12-15T12:00:00Z in milliseconds.
    const NOW_MS: i64 = 1_797_336_000_000;

    fn days_ago(days: i64) -> i64 {
        NOW_MS / 1000 - days * 86_400
    }

    #[test]
    fn streak_counts_consecutive_days_including_today() {
        let ts = [days_ago(0), days_ago(1), days_ago(2), days_ago(4)];
        assert_eq!(calculate(&ts, NOW_MS, "Asia/Ho_Chi_Minh"), Ok(3));
    }

    #[test]
    fn streak_survives_missing_today_but_not_missing_yesterday() {
        let ts = [days_ago(1), days_ago(2)];
        assert_eq!(calculate(&ts, NOW_MS, "Asia/Ho_Chi_Minh"), Ok(2));
        let ts = [days_ago(2), days_ago(3)];
        assert_eq!(calculate(&ts, NOW_MS, "Asia/Ho_Chi_Minh"), Ok(0));
        assert_eq!(calculate(&[], NOW_MS, "Asia/Ho_Chi_Minh"), Ok(0));
    }

    #[test]
    fn streak_uses_local_calendar_day_not_utc() {
        // 2026-12-15T23:30:00Z is already 2026-12-16 in Ho Chi Minh City
        // (UTC+7) but still 2026-12-15 in UTC. A post at 2026-12-15T18:00Z
        // is local 2026-12-16 01:00, i.e. "today" only in the local zone.
        let now_ms = 1_797_377_400_000; // 2026-12-15T23:30:00Z
        let post = 1_797_357_600; // 2026-12-15T18:00:00Z
        assert_eq!(calculate(&[post], now_ms, "Asia/Ho_Chi_Minh"), Ok(1));
        // In UTC the same post is today as well; use a zone behind UTC
        // where it is still yesterday relative to a later "now".
        let later_ms = 1_797_408_000_000; // 2026-12-16T08:00:00Z
                                          // New York (UTC-5): now is 2026-12-16 03:00, post was 2026-12-15
                                          // 13:00 local = yesterday, so the streak is alive with count 1.
        assert_eq!(calculate(&[post], later_ms, "America/New_York"), Ok(1));
    }

    #[test]
    fn streak_handles_dst_transition_days() {
        // US DST ends 2026-11-01 (fall back). Posts on Oct 31, Nov 1 and
        // Nov 2 local time must count as three consecutive days even
        // though Nov 1 is 25 hours long.
        let now_ms = 1_793_638_800_000; // 2026-11-02T17:00:00Z = 12:00 EST
        let ts = [
            1_793_552_400, // 2026-11-01T17:00:00Z = 12:00 EST Nov 1
            1_793_466_000, // 2026-10-31T17:00:00Z = 13:00 EDT Oct 31
            now_ms / 1000,
        ];
        assert_eq!(calculate(&ts, now_ms, "America/New_York"), Ok(3));
    }

    #[test]
    fn streak_rejects_invalid_timezone_and_time() {
        assert_eq!(calculate(&[], NOW_MS, "Not/AZone"), Err("invalid timezone"));
        assert_eq!(
            calculate(&[], i64::MAX, "Asia/Ho_Chi_Minh"),
            Err("invalid current time")
        );
        // Out-of-range post timestamps are skipped, not fatal.
        assert_eq!(
            calculate(&[i64::MAX, days_ago(0)], NOW_MS, "Asia/Ho_Chi_Minh"),
            Ok(1)
        );
    }

    #[test]
    fn recovery_date_offers_only_the_first_missed_day() {
        // Posted two days ago, missed yesterday: offer yesterday
        // (2026-12-14 in Ho Chi Minh City for NOW_MS).
        let ts = [days_ago(2), days_ago(3)];
        assert_eq!(
            recovery_date(&ts, NOW_MS, "Asia/Ho_Chi_Minh"),
            Some(20261214)
        );
        // Posted yesterday: streak alive, nothing to recover.
        assert_eq!(
            recovery_date(&[days_ago(1), days_ago(2)], NOW_MS, "Asia/Ho_Chi_Minh"),
            None
        );
        // Missed two days: only the first missed day counts, and it is no
        // longer yesterday, so nothing is offered.
        assert_eq!(
            recovery_date(&[days_ago(3)], NOW_MS, "Asia/Ho_Chi_Minh"),
            None
        );
        assert_eq!(recovery_date(&ts, NOW_MS, "Not/AZone"), None);
        assert_eq!(recovery_date(&ts, i64::MAX, "Asia/Ho_Chi_Minh"), None);
    }

    #[test]
    fn recovery_date_crosses_month_and_leap_day() {
        // 2028 is a leap year: now = 2028-03-01T12:00:00Z, missed
        // 2028-02-29, posted 2028-02-28.
        let now_ms = 1_835_524_800_000;
        let ts = [now_ms / 1000 - 2 * 86_400];
        assert_eq!(
            recovery_date(&ts, now_ms, "Asia/Ho_Chi_Minh"),
            Some(20280229)
        );
        // Year boundary: now = 2027-01-01T12:00:00Z, missed 2026-12-31.
        let now_ms = 1_798_804_800_000;
        let ts = [now_ms / 1000 - 2 * 86_400];
        assert_eq!(
            recovery_date(&ts, now_ms, "Asia/Ho_Chi_Minh"),
            Some(20261231)
        );
    }
}
