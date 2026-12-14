//! One HTTP client for the whole app (server, Last.fm, covers), using Windows' own certificate
//! store, so a home server with a certificate Windows trusts works like it does in a browser.

use std::sync::LazyLock;
use std::time::Duration;
use ureq::tls::{RootCerts, TlsConfig};
use ureq::Agent;

pub const USER_AGENT: &str = "LinkedPlayer/2.0 (Windows)";
/// Big enough for the sync data and the Last.fm history parts.
pub const BODY_LIMIT: u64 = 256 * 1024 * 1024;

fn make(timeout: u64) -> Agent {
    Agent::config_builder()
        .tls_config(TlsConfig::builder().root_certs(RootCerts::PlatformVerifier).build())
        .timeout_connect(Some(Duration::from_secs(15)))
        .timeout_global(Some(Duration::from_secs(timeout)))
        .http_status_as_error(false)
        .user_agent(USER_AGENT)
        .build()
        .new_agent()
}

/// For API calls (a minute at most).
pub fn agent() -> &'static Agent {
    static A: LazyLock<Agent> = LazyLock::new(|| make(60));
    &A
}

/// For downloads (no overall limit).
pub fn long_agent() -> &'static Agent {
    static A: LazyLock<Agent> = LazyLock::new(|| {
        Agent::config_builder()
            .tls_config(TlsConfig::builder().root_certs(RootCerts::PlatformVerifier).build())
            .timeout_connect(Some(Duration::from_secs(15)))
            .timeout_per_read(Some(Duration::from_secs(60)))
            .http_status_as_error(false)
            .user_agent(USER_AGENT)
            .build()
            .new_agent()
    });
    &A
}

pub fn enc(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for b in s.bytes() {
        match b {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'*' => out.push(b as char),
            b' ' => out.push('+'),
            _ => out.push_str(&format!("%{b:02X}")),
        }
    }
    out
}

/// GET [url] as bytes (covers); None on any failure.
pub fn get_bytes(url: &str) -> Option<Vec<u8>> {
    let mut res = agent().get(url).call().ok()?;
    if !res.status().is_success() {
        return None;
    }
    res.body_mut().with_config().limit(64 * 1024 * 1024).read_to_vec().ok()
}
