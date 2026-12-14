//! The debug log's text: one line per event, secrets taken out (port of DebugText.kt).
use regex::Regex;
use std::sync::LazyLock;

pub const MAX_LINES: usize = 5000;
pub const MAX_DAYS: i64 = 7;

static SECRET: LazyLock<Regex> = LazyLock::new(|| Regex::new(r#"(?i)([?&](?:t|s|p|u|c|token|password|api_key|api_sig|sk|key|session)=)[^&\s"']+"#).unwrap());
static HOST: LazyLock<Regex> = LazyLock::new(|| Regex::new(r#"(?i)\b(https?://)[^/\s"'?]+"#).unwrap());
static IPV4: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\b(?:\d{1,3}\.){3}\d{1,3}(?::\d+)?\b").unwrap());
static EMAIL: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"[\w.+-]+@[\w-]+(?:\.[\w-]+)+").unwrap());
static BEARER: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)(authorization|bearer|cookie)\s*[:=]\s*\S+").unwrap());

pub fn redact(text: &str) -> String {
    let t = SECRET.replace_all(text, "${1}…");
    let t = HOST.replace_all(&t, "${1}<server>");
    let t = IPV4.replace_all(&t, "<address>");
    let t = EMAIL.replace_all(&t, "<e-mail>");
    BEARER.replace_all(&t, "${1}: …").into_owned()
}

pub fn line(time_text: &str, level: char, area: &str, message: &str) -> String {
    let m: String = redact(message).replace(['\n', '\r'], " ").chars().take(600).collect();
    format!("{time_text} {level} {area}: {m}")
}

/// The newest [MAX_LINES], none dated before [oldest_date] ("yyyy-MM-dd").
pub fn trim(lines: Vec<String>, oldest_date: &str) -> Vec<String> {
    let kept: Vec<String> = lines.into_iter().filter(|l| l.len() < 10 || !l.is_char_boundary(10) || &l[..10] >= oldest_date).collect();
    let skip = kept.len().saturating_sub(MAX_LINES);
    kept.into_iter().skip(skip).collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn secrets_are_taken_out() {
        let url = "https://music.tail1234.ts.net/rest/stream?u=me&t=abc123&s=salt&v=1.16.1&id=42";
        let out = redact(&format!("Couldn't load {url} from 192.168.1.20:4533 for me@example.com"));
        for bad in ["tail1234", "abc123", "salt", "192.168", "example.com"] {
            assert!(!out.contains(bad), "{out}");
        }
        assert!(out.contains("id=42"));
        assert!(out.contains("https://<server>/rest/stream"));
    }
    #[test]
    fn lines_are_one_line_and_trimmed() {
        assert_eq!(line("2026-12-02 10:00:00", 'E', "sync", "a\nb"), "2026-12-02 10:00:00 E sync: a b");
        let lines = vec!["2026-11-20 x".to_string(), "2026-11-27 y".into(), "2026-12-02 z".into()];
        assert_eq!(trim(lines, "2026-11-25"), vec!["2026-11-27 y", "2026-12-02 z"]);
    }
}
