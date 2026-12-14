//! What a file is, from suffix, bit depth and bit rate (port of AudioFormat.kt).

fn is_alac(bit_depth: i32, bit_rate: i32) -> bool {
    bit_depth > 0 || bit_rate > 400
}

pub fn codec(suffix: &str, bit_depth: i32, bit_rate: i32) -> String {
    let s = suffix.to_lowercase();
    match s.as_str() {
        "m4a" | "mp4" | "m4b" => if is_alac(bit_depth, bit_rate) { "ALAC" } else { "AAC" }.into(),
        "aac" => "AAC".into(),
        "mp3" => "MP3".into(),
        "opus" => "Opus".into(),
        "ogg" | "oga" => "Vorbis".into(),
        "wv" => "WavPack".into(),
        "aif" | "aiff" => "AIFF".into(),
        "" => "Audio".into(),
        _ => s.to_uppercase(),
    }
}

pub fn is_lossless(suffix: &str, bit_depth: i32, bit_rate: i32) -> bool {
    let s = suffix.to_lowercase();
    matches!(s.as_str(), "flac" | "alac" | "wav" | "aif" | "aiff" | "wv" | "ape" | "dsf" | "dff") || (matches!(s.as_str(), "m4a" | "mp4" | "m4b") && is_alac(bit_depth, bit_rate))
}

pub fn describe(codec: &str) -> String {
    match codec {
        "ALAC" => "Apple Lossless (ALAC): the same sound as the CD or studio file, in an .m4a file".into(),
        "AAC" => "AAC: compressed, like Apple Music's own songs; smaller, very close to lossless".into(),
        "FLAC" => "FLAC: lossless, the same sound as the CD or studio file".into(),
        "MP3" => "MP3: compressed; smaller, close to lossless at 320 kbps".into(),
        "Opus" | "Vorbis" => format!("{codec}: compressed"),
        "WAV" | "AIFF" | "PCM" => format!("{codec}: uncompressed, lossless"),
        _ => codec.into(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn formats() {
        assert_eq!(codec("m4a", 16, 900), "ALAC");
        assert_eq!(codec("M4A", 0, 850), "ALAC");
        assert_eq!(codec("m4a", 0, 256), "AAC");
        assert!(is_lossless("m4a", 24, 0));
        assert!(!is_lossless("m4a", 0, 320));
        assert_eq!(codec("flac", 16, 900), "FLAC");
        assert_eq!(codec("ogg", 0, 192), "Vorbis");
        assert_eq!(codec("", 0, 0), "Audio");
        assert!(!is_lossless("mp3", 0, 320));
    }
}
