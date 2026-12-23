//! The numbers behind the glass look: how the colors behind the window are toned, and which accent
//! colors stay readable on them (the Android app's `GlassColors`). Plain math on 0xRRGGBB, tested:
//! text keeps 4.5:1 contrast whatever cover the colors came from.

pub const BLACK: u32 = 0x000000;
pub const WHITE: u32 = 0xFFFFFF;

/// The brightest the colors behind a dark window get, and the darkest behind a light one (luminance).
pub const DARK_MAX: f64 = 0.045;
pub const LIGHT_MIN: f64 = 0.70;
/// Grays a touch past those luminances (rounding, and the grain drawn over the colors): the worst
/// that text can sit on.
pub const DARK_WORST: u32 = 0x3D3D3D;
pub const LIGHT_WORST: u32 = 0xD8D8D8;

fn channel(rgb: u32, shift: u32) -> f64 {
    ((rgb >> shift) & 0xFF) as f64
}

/// [top] at [alpha] drawn over [bottom].
pub fn over(top: u32, alpha: f64, bottom: u32) -> u32 {
    let mix = |shift: u32| ((channel(top, shift) * alpha + channel(bottom, shift) * (1.0 - alpha)).round().clamp(0.0, 255.0) as u32) << shift;
    mix(16) | mix(8) | mix(0)
}

/// WCAG relative luminance, 0 (black) to 1 (white).
pub fn luminance(rgb: u32) -> f64 {
    let c = |shift: u32| {
        let c = channel(rgb, shift) / 255.0;
        if c <= 0.04045 { c / 12.92 } else { ((c + 0.055) / 1.055).powf(2.4) }
    };
    0.2126 * c(16) + 0.7152 * c(8) + 0.0722 * c(0)
}

pub fn contrast(a: u32, b: u32) -> f64 {
    let (la, lb) = (luminance(a), luminance(b));
    (la.max(lb) + 0.05) / (la.min(lb) + 0.05)
}

/// [rgb] moved towards [end] just until [ok]. Found by halving, so neighbouring colors get
/// neighbouring results (fixed steps showed as stripes in the window's soft colors).
fn towards(rgb: u32, end: u32, ok: impl Fn(u32) -> bool) -> u32 {
    if ok(rgb) {
        return rgb;
    }
    let (mut no, mut yes) = (0.0, 1.0);
    for _ in 0..12 {
        let half = (no + yes) / 2.0;
        if ok(over(end, half, rgb)) { yes = half } else { no = half }
    }
    over(end, yes, rgb)
}

/// [color], moved just far enough towards white or black to be readable on [background].
pub fn legible(color: u32, background: u32) -> u32 {
    let end = if contrast(WHITE, background) >= contrast(BLACK, background) { WHITE } else { BLACK };
    towards(color, end, |c| contrast(c, background) >= 4.5)
}

/// The accent as text and icons on the window.
pub fn accent_text(accent: u32, dark: bool) -> u32 {
    legible(accent, if dark { DARK_WORST } else { LIGHT_WORST })
}

/// The accent behind white text (Play, the numbered circles): deep enough to read it.
pub fn accent_fill(accent: u32) -> u32 {
    towards(accent, BLACK, |c| contrast(WHITE, c) >= 4.5)
}

/// One pixel of the blurred cover, toned for the window behind the glass: softened a little
/// towards the theme's own background, then dark (or light) enough for text on it.
pub fn tone(rgb: u32, dark: bool) -> u32 {
    if dark {
        towards(over(0x1A1A1F, 0.2, rgb), BLACK, |c| luminance(c) <= DARK_MAX)
    } else {
        towards(over(WHITE, 0.2, rgb), WHITE, |c| luminance(c) >= LIGHT_MIN)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// theme.slint's text colors on the window and on its panels (tint, alpha), and on a chosen row.
    #[test]
    fn text_is_readable_over_any_cover() {
        let samples = (0..=5).flat_map(|r| (0..=5).flat_map(move |g| (0..=5).map(move |b| (r * 51) << 16 | (g * 51) << 8 | (b * 51))));
        for cover in samples {
            for (dark, text, secondary, tint, alpha, pill, pill_alpha) in
                [(true, WHITE, 0xB8B8C0, 0x1C1C20, 0.42, WHITE, 0.13), (false, BLACK, 0x505056, WHITE, 0.5, BLACK, 0.07)]
            {
                let window = tone(cover, dark);
                let panel = over(tint, alpha, window);
                let chosen = over(pill, pill_alpha, panel);
                for back in [window, panel] {
                    assert!(contrast(text, back) >= 7.0, "text on {cover:06x}");
                    assert!(contrast(secondary, back) >= 4.5, "secondary on {cover:06x}: {}", contrast(secondary, back));
                }
                assert!(contrast(text, chosen) >= 7.0, "chosen row on {cover:06x}");
                for accent in crate::app::ACCENTS.iter().map(|a| a.1 & 0xFFFFFF) {
                    let shown = accent_text(accent, dark);
                    assert!(contrast(shown, window) >= 4.5, "{accent:06x} on {cover:06x}");
                    assert!(contrast(shown, panel) >= 4.5, "{accent:06x} on a panel over {cover:06x}");
                    assert!(contrast(shown, chosen) >= 3.0, "{accent:06x}'s icon on a chosen row over {cover:06x}");
                }
            }
        }
        for accent in crate::app::ACCENTS.iter().map(|a| a.1 & 0xFFFFFF) {
            assert!(contrast(WHITE, accent_fill(accent)) >= 4.5);
        }
    }

    #[test]
    fn a_readable_color_is_left_alone() {
        assert_eq!(legible(0xFFFFFF, 0x000000), 0xFFFFFF);
    }

    #[test]
    fn the_worst_backgrounds_are_past_what_toning_allows() {
        assert!(luminance(DARK_WORST - 0x010101) > DARK_MAX);
        assert!(luminance(LIGHT_WORST + 0x010101) < LIGHT_MIN);
    }
}
