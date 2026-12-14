//! Hue/saturation/brightness conversions (Java's `Color.RGBtoHSB` / `HSBtoRGB`, which the Kotlin
//! app used), for link-bar colors and the color wheel.

/// (hue 0..1, saturation 0..1, brightness 0..1) of an ARGB color.
pub fn to_hsb(argb: u32) -> (f32, f32, f32) {
    let (r, g, b) = (((argb >> 16) & 0xFF) as f32 / 255.0, ((argb >> 8) & 0xFF) as f32 / 255.0, (argb & 0xFF) as f32 / 255.0);
    let max = r.max(g).max(b);
    let min = r.min(g).min(b);
    let d = max - min;
    let sat = if max > 0.0 { d / max } else { 0.0 };
    let hue = if d == 0.0 {
        0.0
    } else if max == r {
        ((g - b) / d).rem_euclid(6.0) / 6.0
    } else if max == g {
        ((b - r) / d + 2.0) / 6.0
    } else {
        ((r - g) / d + 4.0) / 6.0
    };
    (hue, sat, max)
}

/// An opaque ARGB color from hue (0..1, wraps), saturation and brightness (0..1).
pub fn from_hsb(hue: f32, sat: f32, bright: f32) -> u32 {
    let (s, v) = (sat.clamp(0.0, 1.0), bright.clamp(0.0, 1.0));
    let h = (hue - hue.floor()) * 6.0;
    let f = h - h.floor();
    let (p, q, t) = (v * (1.0 - s), v * (1.0 - s * f), v * (1.0 - s * (1.0 - f)));
    let (r, g, b) = match h as i32 {
        0 => (v, t, p),
        1 => (q, v, p),
        2 => (p, v, t),
        3 => (p, q, v),
        4 => (t, p, v),
        _ => (v, p, q),
    };
    let byte = |x: f32| (x * 255.0 + 0.5) as u32;
    0xFF00_0000 | byte(r) << 16 | byte(g) << 8 | byte(b)
}

/// The color wheel at full brightness, [size] pixels square: hue around the circle (red at 3
/// o'clock, going clockwise like the Kotlin app's), saturation from the middle out, transparent
/// outside, with a soft edge.
pub fn wheel(size: u32) -> Vec<u8> {
    let r = size as f32 / 2.0;
    let mut px = Vec::with_capacity((size * size * 4) as usize);
    for y in 0..size {
        for x in 0..size {
            let (dx, dy) = (x as f32 + 0.5 - r, y as f32 + 0.5 - r);
            let dist = (dx * dx + dy * dy).sqrt();
            let alpha = ((r - dist) + 0.5).clamp(0.0, 1.0);
            let hue = dy.atan2(dx) / std::f32::consts::TAU;
            let c = from_hsb(hue.rem_euclid(1.0), (dist / r).min(1.0), 1.0);
            px.extend_from_slice(&[(c >> 16) as u8, (c >> 8) as u8, c as u8, (alpha * 255.0) as u8]);
        }
    }
    px
}

/// Where a click on the wheel lands: (dx, dy) from the middle, as fractions of the radius → (hue, saturation).
pub fn wheel_pick(dx: f32, dy: f32) -> (f32, f32) {
    (dy.atan2(dx).rem_euclid(std::f32::consts::TAU) / std::f32::consts::TAU, (dx * dx + dy * dy).sqrt().min(1.0))
}

/// The other way: where (hue, saturation) sits on the wheel, as fractions of the radius.
pub fn wheel_spot(hue: f32, sat: f32) -> (f32, f32) {
    let a = hue * std::f32::consts::TAU;
    (a.cos() * sat, a.sin() * sat)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn round_trips() {
        for c in [0xFFFF453Au32, 0xFF30D158, 0xFF0A84FF, 0xFFAF52DE, 0xFF8E8E93, 0xFF000000, 0xFFFFFFFF] {
            let (h, s, v) = to_hsb(c);
            assert_eq!(from_hsb(h, s, v), c, "{c:08X}");
        }
        assert_eq!(from_hsb(0.0, 1.0, 1.0), 0xFFFF0000);
        assert_eq!(from_hsb(1.0 / 3.0, 1.0, 1.0), 0xFF00FF00);
    }

    #[test]
    fn wheel_clicks() {
        // Right of the middle, at the edge: red, full color. Below the middle: hue a quarter on.
        let (h, s) = wheel_pick(1.0, 0.0);
        assert!(h.abs() < 1e-6 && (s - 1.0).abs() < 1e-6);
        let (h, s) = wheel_pick(0.0, 0.5);
        assert!((h - 0.25).abs() < 1e-6 && (s - 0.5).abs() < 1e-6);
        // Outside the circle counts as its edge; and the spot goes back where it was clicked.
        assert_eq!(wheel_pick(3.0, 0.0).1, 1.0);
        let (x, y) = wheel_spot(0.25, 0.5);
        assert!(x.abs() < 1e-6 && (y - 0.5).abs() < 1e-6);
        // The wheel: transparent corners, a solid middle.
        let px = wheel(20);
        assert_eq!(px[3], 0);
        assert_eq!(px[(10 * 20 + 10) * 4 + 3], 255);
    }
}
