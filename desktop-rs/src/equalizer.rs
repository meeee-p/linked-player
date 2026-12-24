//! The equalizer, done by mpv's audio filters (port of Equalizer.kt): a 10-band graphic EQ with
//! presets, or a parametric headphone EQ pasted from AutoEq / Equalizer APO / PEQdB. Off in
//! bit-perfect mode, where nothing may touch the sound.

use crate::runtime::{changed, notify};
use crate::store::{self, prefs};
use regex::Regex;
use serde::{Deserialize, Serialize};
use std::cell::RefCell;
use std::collections::BTreeMap;
use std::sync::LazyLock;

pub const BANDS: [i32; 10] = [32, 64, 125, 250, 500, 1000, 2000, 4000, 8000, 16000];

pub const PRESETS: [(&str, [f64; 10]); 6] = [
    ("Flat", [0.0; 10]),
    ("Bass Boost", [6.0, 5.0, 4.0, 2.0, 0.5, 0.0, 0.0, 0.0, 0.0, 0.0]),
    ("Treble Boost", [0.0, 0.0, 0.0, 0.0, 0.0, 0.5, 2.0, 3.5, 4.5, 5.0]),
    ("V-Shape", [4.0, 3.0, 1.5, 0.0, -1.5, -1.5, 0.0, 1.5, 3.0, 4.0]),
    ("Vocal", [-2.0, -1.5, -1.0, 1.0, 3.0, 3.0, 2.0, 1.0, 0.0, -1.0]),
    ("Loudness", [5.0, 4.0, 2.0, 0.0, -1.0, -1.0, 0.0, 1.5, 3.5, 4.5]),
];

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Filter {
    #[serde(rename = "type")]
    pub kind: String,
    pub freq: f64,
    pub gain: f64,
    pub q: f64,
}

/// Everything the equalizer is set to, kept per output device when "per output" is on.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Setup {
    pub enabled: bool,
    pub mode: String,
    pub gains: Vec<f64>,
    pub preamp: f64,
    pub filters: Vec<Filter>,
    pub profile_name: String,
}

pub struct Eq {
    pub enabled: bool,
    /// "graphic" or "parametric".
    pub mode: String,
    pub gains: Vec<f64>,
    pub preamp: f64,
    pub filters: Vec<Filter>,
    pub profile_name: String,
    pub per_device: bool,
    setups: BTreeMap<String, Setup>,
}

thread_local! {
    static EQ: RefCell<Eq> = RefCell::new(Eq {
        enabled: prefs::bool("eqOn", false),
        mode: prefs::string("eqMode").unwrap_or_else(|| "graphic".into()),
        gains: prefs::string("eqGains").map(|s| s.split(',').filter_map(|x| x.trim().parse().ok()).collect::<Vec<f64>>()).filter(|g| g.len() == 10).unwrap_or_else(|| vec![0.0; 10]),
        preamp: prefs::double("eqPreamp", 0.0),
        filters: store::load("peq.json").unwrap_or_default(),
        profile_name: prefs::string("eqProfile").unwrap_or_default(),
        per_device: prefs::bool("eqPerDevice", false),
        setups: store::load("eq_devices.json").unwrap_or_default(),
    });
}

pub fn with<R>(f: impl FnOnce(&Eq) -> R) -> R {
    EQ.with(|e| f(&e.borrow()))
}

fn gains_text(g: &[f64]) -> String {
    g.iter().map(|x| format!("{x:?}")).collect::<Vec<_>>().join(",")
}

/// After any change: saved, kept for this output, and given to the player.
fn changed_now(f: impl FnOnce(&mut Eq)) {
    EQ.with(|e| {
        let mut e = e.borrow_mut();
        f(&mut e);
        prefs::set_bool("eqOn", e.enabled);
        prefs::set_string("eqMode", Some(&e.mode));
        prefs::set_string("eqGains", Some(&gains_text(&e.gains)));
        keep_for_device(&mut e);
    });
    notify(changed::EQ);
    crate::player::apply_audio_settings(false);
}

fn keep_for_device(e: &mut Eq) {
    if !e.per_device {
        return;
    }
    let device = crate::player::device();
    let setup = Setup { enabled: e.enabled, mode: e.mode.clone(), gains: e.gains.clone(), preamp: e.preamp, filters: e.filters.clone(), profile_name: e.profile_name.clone() };
    e.setups.insert(device, setup);
    store::save(&e.setups, "eq_devices.json");
}

pub fn change_enabled(on: bool) {
    changed_now(|e| e.enabled = on);
}
pub fn change_mode(m: &str) {
    let m = m.to_string();
    changed_now(|e| e.mode = m);
}
pub fn set_gain(i: usize, g: f64) {
    changed_now(|e| {
        if i < e.gains.len() {
            e.gains[i] = (g * 2.0).round() / 2.0;
            e.gains[i] = e.gains[i].clamp(-12.0, 12.0);
        }
    });
}
pub fn use_preset(i: usize) {
    changed_now(|e| e.gains = PRESETS[i.min(PRESETS.len() - 1)].1.to_vec());
}

pub fn change_per_device(on: bool) {
    EQ.with(|e| {
        let mut e = e.borrow_mut();
        e.per_device = on;
        keep_for_device(&mut e);
    });
    prefs::set_bool("eqPerDevice", on);
    notify(changed::EQ);
}

/// The output changed: with "per output" on, the setup last used there comes back.
pub fn switch_device(device: &str) {
    let loaded = EQ.with(|e| {
        let mut e = e.borrow_mut();
        if !e.per_device {
            return false;
        }
        let Some(s) = e.setups.get(device).cloned() else {
            keep_for_device(&mut e);
            return false;
        };
        e.enabled = s.enabled;
        e.mode = s.mode;
        if s.gains.len() == 10 {
            e.gains = s.gains;
        }
        e.preamp = s.preamp;
        e.filters = s.filters;
        e.profile_name = s.profile_name;
        prefs::set_bool("eqOn", e.enabled);
        prefs::set_string("eqMode", Some(&e.mode));
        prefs::set_string("eqGains", Some(&gains_text(&e.gains)));
        prefs::set_double("eqPreamp", e.preamp);
        prefs::set_string("eqProfile", Some(&e.profile_name));
        store::save(&e.filters, "peq.json");
        true
    });
    if loaded {
        crate::debug_log::info("player", "Equalizer setup for this output loaded");
        notify(changed::EQ);
    }
}

static NUM: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"[+-]?\d+(\.\d+)?").unwrap());
static LS: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\bLSC?\b").unwrap());
static HS: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\bHSC?\b").unwrap());
static PK: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\bPK\b").unwrap());
static FC: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)Fc\s+(-?\d+(\.\d+)?)").unwrap());
static GAIN: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)Gain\s+([+-]?\d+(\.\d+)?)").unwrap());
static Q: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)Q\s+(-?\d+(\.\d+)?)").unwrap());

/// Reads an AutoEq / Equalizer APO / PEQdB text: (preamp, filters).
pub fn parse_parametric(text: &str) -> (f64, Vec<Filter>) {
    let mut found = Vec::new();
    let mut pre = 0.0;
    let after = |re: &Regex, line: &str| re.captures(line).and_then(|c| c.get(1)).and_then(|m| m.as_str().parse::<f64>().ok());
    for raw in text.lines() {
        let line = raw.trim();
        let lower = line.to_lowercase();
        if lower.starts_with("preamp") {
            pre = NUM.find(line).and_then(|m| m.as_str().parse().ok()).unwrap_or(0.0);
            continue;
        }
        if !lower.starts_with("filter") || !lower.contains(" on ") {
            continue;
        }
        let kind = if LS.is_match(line) {
            "lowshelf"
        } else if HS.is_match(line) {
            "highshelf"
        } else if PK.is_match(line) {
            "peak"
        } else {
            continue;
        };
        let Some(fc) = after(&FC, line) else { continue };
        found.push(Filter { kind: kind.into(), freq: fc, gain: after(&GAIN, line).unwrap_or(0.0), q: after(&Q, line).unwrap_or(0.707) });
    }
    (pre, found)
}

/// Imports a pasted profile. Returns how many filters it found.
pub fn import_parametric(text: &str, name: &str) -> usize {
    let (pre, found) = parse_parametric(text);
    if found.is_empty() {
        return 0;
    }
    let n = found.len();
    store::save(&found, "peq.json");
    prefs::set_double("eqPreamp", pre);
    prefs::set_string("eqProfile", Some(name));
    let name = name.to_string();
    changed_now(|e| {
        e.filters = found;
        e.preamp = pre;
        e.profile_name = name;
        e.mode = "parametric".into();
    });
    n
}

fn num(x: f64) -> String {
    format!("{x:?}")
}

/// mpv's audio filter chain for the current settings ("" for none).
pub fn filter_chain() -> String {
    with(|e| chain(e.enabled, &e.mode, &e.gains, e.preamp, &e.filters))
}

pub fn chain(enabled: bool, mode: &str, gains: &[f64], preamp: f64, filters: &[Filter]) -> String {
    if !enabled {
        return String::new();
    }
    let mut parts = Vec::new();
    if mode == "parametric" && !filters.is_empty() {
        if preamp != 0.0 {
            parts.push(format!("volume={}dB", num(preamp)));
        }
        for f in filters {
            parts.push(match f.kind.as_str() {
                "lowshelf" => format!("lowshelf=f={}:g={}:t=q:w={}", num(f.freq), num(f.gain), num(f.q)),
                "highshelf" => format!("highshelf=f={}:g={}:t=q:w={}", num(f.freq), num(f.gain), num(f.q)),
                _ => format!("equalizer=f={}:t=q:w={}:g={}", num(f.freq), num(f.q), num(f.gain)),
            });
        }
    } else {
        if gains.iter().all(|g| *g == 0.0) {
            return String::new();
        }
        let max = gains.iter().cloned().fold(f64::MIN, f64::max);
        // Headroom so boosts don't clip.
        if max > 0.0 {
            parts.push(format!("volume=-{}dB", num(max)));
        }
        for (i, f) in BANDS.iter().enumerate() {
            if gains[i] != 0.0 {
                parts.push(format!("equalizer=f={f}:t=o:w=1:g={}", num(gains[i])));
            }
        }
    }
    if parts.is_empty() { String::new() } else { format!("lavfi=[{}]", parts.join(",")) }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn parses_autoeq_and_builds_chain() {
        let (pre, f) = parse_parametric("Preamp: -6.2 dB\nFilter 1: ON LSC Fc 105 Hz Gain 4.5 dB Q 0.70\nFilter 2: ON PK Fc 2000 Hz Gain -3.4 dB Q 1.41\nFilter 3: OFF PK Fc 3000 Hz Gain 1 dB Q 1");
        assert_eq!(pre, -6.2);
        assert_eq!(f.len(), 2);
        assert_eq!(f[0].kind, "lowshelf");
        let c = chain(true, "parametric", &[0.0; 10], pre, &f);
        assert_eq!(c, "lavfi=[volume=-6.2dB,lowshelf=f=105.0:g=4.5:t=q:w=0.7,equalizer=f=2000.0:t=q:w=1.41:g=-3.4]");
        // Some tools write the plus sign.
        let (pre, f) = parse_parametric("Preamp: +1.5 dB\nFilter 1: ON PK Fc 100 Hz Gain +3.0 dB Q 1");
        assert_eq!((pre, f[0].gain), (1.5, 3.0));
        let mut g = [0.0; 10];
        g[0] = 6.0;
        assert_eq!(chain(true, "graphic", &g, 0.0, &[]), "lavfi=[volume=-6.0dB,equalizer=f=32:t=o:w=1:g=6.0]");
        assert_eq!(chain(true, "graphic", &[0.0; 10], 0.0, &[]), "");
    }
}
