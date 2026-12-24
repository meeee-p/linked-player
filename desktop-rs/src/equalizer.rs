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
    /// [GRAPHIC] or [PARAMETRIC].
    pub mode: String,
    pub gains: Vec<f64>,
    pub preamp: f64,
    pub filters: Vec<Filter>,
    pub profile_name: String,
}

impl Default for Setup {
    fn default() -> Self {
        Setup { enabled: false, mode: GRAPHIC.into(), gains: vec![0.0; BANDS.len()], preamp: 0.0, filters: vec![], profile_name: String::new() }
    }
}

const GRAPHIC: &str = "graphic";
const PARAMETRIC: &str = "parametric";

pub struct Eq {
    pub now: Setup,
    pub per_device: bool,
    /// The setup last used on each output.
    setups: BTreeMap<String, Setup>,
}

thread_local! {
    static EQ: RefCell<Eq> = RefCell::new(Eq { now: Setup::load(), per_device: prefs::bool("eqPerDevice", false), setups: store::load("eq_devices.json").unwrap_or_default() });
}

pub fn with<R>(f: impl FnOnce(&Eq) -> R) -> R {
    EQ.with(|e| f(&e.borrow()))
}

impl Setup {
    fn load() -> Setup {
        let d = Setup::default();
        let gains = prefs::string("eqGains").map(|s| s.split(',').filter_map(|x| x.trim().parse().ok()).collect());
        Setup {
            enabled: prefs::bool("eqOn", d.enabled),
            mode: prefs::string("eqMode").unwrap_or(d.mode),
            gains: gains.filter(|g: &Vec<f64>| g.len() == BANDS.len()).unwrap_or(d.gains),
            preamp: prefs::double("eqPreamp", d.preamp),
            filters: store::load("peq.json").unwrap_or(d.filters),
            profile_name: prefs::string("eqProfile").unwrap_or(d.profile_name),
        }
    }

    /// Only what differs from [before] is written (a dragged slider changes many times a second).
    fn save(&self, before: &Setup) {
        if self.enabled != before.enabled {
            prefs::set("eqOn", self.enabled);
        }
        if self.mode != before.mode {
            prefs::set("eqMode", self.mode.as_str());
        }
        if self.gains != before.gains {
            prefs::set("eqGains", self.gains.iter().map(|g| num(*g)).collect::<Vec<_>>().join(","));
        }
        if self.preamp != before.preamp {
            prefs::set("eqPreamp", self.preamp);
        }
        if self.profile_name != before.profile_name {
            prefs::set("eqProfile", self.profile_name.as_str());
        }
        if self.filters != before.filters {
            store::save(&self.filters, "peq.json");
        }
    }
}

impl Eq {
    /// Any change of the setup: saved.
    fn set(&mut self, new: Setup) {
        let before = std::mem::replace(&mut self.now, new);
        self.now.save(&before);
    }

    fn keep_for_device(&mut self, device: &str) {
        if self.per_device {
            self.setups.insert(device.to_string(), self.now.clone());
            store::save(&self.setups, "eq_devices.json");
        }
    }
}

/// After any change: saved, kept for this output, and given to the player.
fn change(f: impl FnOnce(&mut Setup)) {
    let device = crate::player::device();
    EQ.with(|e| {
        let mut e = e.borrow_mut();
        let mut new = e.now.clone();
        f(&mut new);
        e.set(new);
        e.keep_for_device(&device);
    });
    notify(changed::EQ);
    crate::player::apply_audio_settings(false);
}

pub fn change_enabled(on: bool) {
    change(|e| e.enabled = on);
}

pub fn change_mode(mode: &str) {
    change(|e| e.mode = mode.into());
}

pub fn set_gain(i: usize, gain: f64) {
    change(|e| {
        if let Some(g) = e.gains.get_mut(i) {
            *g = ((gain * 2.0).round() / 2.0).clamp(-12.0, 12.0);
        }
    });
}

pub fn use_preset(i: usize) {
    change(|e| e.gains = PRESETS[i.min(PRESETS.len() - 1)].1.to_vec());
}

pub fn change_per_device(on: bool) {
    let device = crate::player::device();
    EQ.with(|e| {
        let mut e = e.borrow_mut();
        e.per_device = on;
        e.keep_for_device(&device);
    });
    prefs::set("eqPerDevice", on);
    notify(changed::EQ);
}

/// The output changed: with "per output" on, the setup last used there comes back.
pub fn switch_device(device: &str) {
    let loaded = EQ.with(|e| {
        let mut e = e.borrow_mut();
        let known = e.setups.get(device).filter(|_| e.per_device).cloned();
        let Some(mut new) = known else {
            e.keep_for_device(device);
            return false;
        };
        if new.gains.len() != BANDS.len() {
            new.gains = e.now.gains.clone();
        }
        e.set(new);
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
    let (preamp, filters) = parse_parametric(text);
    let n = filters.len();
    if n > 0 {
        change(|e| *e = Setup { mode: PARAMETRIC.into(), preamp, filters, profile_name: name.into(), ..e.clone() });
    }
    n
}

fn num(x: f64) -> String {
    format!("{x:?}")
}

/// mpv's audio filter chain for the current settings ("" for none).
pub fn filter_chain() -> String {
    with(|e| e.now.chain())
}

impl Setup {
    fn chain(&self) -> String {
        let mut parts = Vec::new();
        let mut volume = |db: f64| if db != 0.0 { parts.push(format!("volume={}dB", num(db))) };
        if !self.enabled {
            return String::new();
        } else if self.mode == PARAMETRIC && !self.filters.is_empty() {
            volume(self.preamp);
            parts.extend(self.filters.iter().map(|f| {
                let (freq, gain, q) = (num(f.freq), num(f.gain), num(f.q));
                match f.kind.as_str() {
                    shelf @ ("lowshelf" | "highshelf") => format!("{shelf}=f={freq}:g={gain}:t=q:w={q}"),
                    _ => format!("equalizer=f={freq}:t=q:w={q}:g={gain}"),
                }
            }));
        } else {
            // Headroom so boosts don't clip.
            volume(-self.gains.iter().cloned().fold(0.0, f64::max));
            parts.extend(BANDS.iter().zip(&self.gains).filter(|(_, g)| **g != 0.0).map(|(f, g)| format!("equalizer=f={f}:t=o:w=1:g={}", num(*g))));
        }
        if parts.is_empty() { String::new() } else { format!("lavfi=[{}]", parts.join(",")) }
    }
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
        let mut e = Setup { enabled: true, mode: PARAMETRIC.into(), preamp: pre, filters: f, ..Default::default() };
        assert_eq!(e.chain(), "lavfi=[volume=-6.2dB,lowshelf=f=105.0:g=4.5:t=q:w=0.7,equalizer=f=2000.0:t=q:w=1.41:g=-3.4]");
        // Some tools write the plus sign.
        let (pre, f) = parse_parametric("Preamp: +1.5 dB\nFilter 1: ON PK Fc 100 Hz Gain +3.0 dB Q 1");
        assert_eq!((pre, f[0].gain), (1.5, 3.0));
        e.mode = GRAPHIC.into();
        assert_eq!(e.chain(), "");
        e.gains[0] = 6.0;
        e.gains[9] = -2.5;
        assert_eq!(e.chain(), "lavfi=[volume=-6.0dB,equalizer=f=32:t=o:w=1:g=6.0,equalizer=f=16000:t=o:w=1:g=-2.5]");
        e.enabled = false;
        assert_eq!(e.chain(), "");
    }
}
