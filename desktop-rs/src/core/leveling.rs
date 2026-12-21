//! Volume leveling from ReplayGain numbers: a port of `VolumeLeveling` in :core.
//!
//! mpv levels by the file's own tags. Server songs also bring the numbers Navidrome read from
//! the tags when it scanned, which still apply when the server converts a song to MP3 and the
//! tags don't come along: the player hands them to mpv as the fallback gain.

/// The gain in dB for `mode` ("track" / "album", mpv's names; anything else is off): album
/// prefers the album's number, track the song's, each falling back to the other.
pub fn pick(mode: &str, track_gain: Option<f64>, album_gain: Option<f64>) -> Option<f64> {
    match mode {
        "album" => album_gain.or(track_gain),
        "track" => track_gain.or(album_gain),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn picks_the_modes_number_then_the_other() {
        assert_eq!(pick("track", Some(-6.0), Some(-4.0)), Some(-6.0));
        assert_eq!(pick("album", Some(-6.0), Some(-4.0)), Some(-4.0));
        assert_eq!(pick("track", None, Some(-4.0)), Some(-4.0));
        assert_eq!(pick("album", Some(-6.0), None), Some(-6.0));
        assert_eq!(pick("no", Some(-6.0), Some(-4.0)), None);
        assert_eq!(pick("track", None, None), None);
    }
}
