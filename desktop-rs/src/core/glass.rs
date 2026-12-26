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

// ---------------- The colors behind the window ----------------

/// OKLab, where equal steps look equal: (lightness 0–1, a, b).
type Lab = [f64; 3];

fn to_linear(c: f64) -> f64 {
    if c <= 0.04045 { c / 12.92 } else { ((c + 0.055) / 1.055).powf(2.4) }
}

fn from_linear(c: f64) -> f64 {
    if c <= 0.0031308 { c * 12.92 } else { 1.055 * c.powf(1.0 / 2.4) - 0.055 }
}

fn to_lab(rgb: u32) -> Lab {
    let c = |shift: u32| to_linear(channel(rgb, shift) / 255.0);
    let (r, g, b) = (c(16), c(8), c(0));
    let l = (0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b).cbrt();
    let m = (0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b).cbrt();
    let s = (0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b).cbrt();
    [
        0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s,
        1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
        0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s,
    ]
}

/// Linear light, which can fall outside 0–1 for colors a screen can't show.
fn lab_to_linear([l, a, b]: Lab) -> [f64; 3] {
    let x = (l + 0.3963377774 * a + 0.2158037573 * b).powi(3);
    let y = (l - 0.1055613458 * a - 0.0638541728 * b).powi(3);
    let z = (l - 0.0894841775 * a - 1.2914855480 * b).powi(3);
    [
        4.0767416621 * x - 3.3077115913 * y + 0.2309699292 * z,
        -1.2684380046 * x + 2.6097574011 * y - 0.3413193965 * z,
        -0.0041960863 * x - 0.7034186147 * y + 1.7076147010 * z,
    ]
}

/// [lab] with just enough of its color taken out to fit on a screen. Cutting off what doesn't fit
/// instead changes the hue: dark gold and orange came out red.
fn shown([l, a, b]: Lab) -> Lab {
    let fits = |k: f64| lab_to_linear([l, a * k, b * k]).iter().all(|v| (-0.0005..=1.0005).contains(v));
    if fits(1.0) {
        return [l, a, b];
    }
    let (mut yes, mut no) = (0.0, 1.0);
    for _ in 0..12 {
        let half = (yes + no) / 2.0;
        if fits(half) { yes = half } else { no = half }
    }
    [l, a * yes, b * yes]
}

fn light(c: [f64; 3]) -> f64 {
    0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2]
}

/// The brightness limit for text (DARK_MAX / LIGHT_MIN), as linear light in 0–1.
fn limited(c: [f64; 3], dark: bool) -> [f64; 3] {
    let c = c.map(|v| v.clamp(0.0, 1.0));
    let y = light(c);
    // A little inside the limit: the picture is rounded to whole steps.
    let (max, min) = (DARK_MAX * 0.96, LIGHT_MIN + 0.012);
    if dark && y > max {
        c.map(|v| v * max / y)
    } else if !dark && y < min {
        let t = (min - y) / (1.0 - y);
        c.map(|v| v + (1.0 - v) * t)
    } else {
        c
    }
}

/// A cover's strongest colors, as (hue in radians, chroma), up to four, strongest first. The average
/// of a mostly white cover is gray; what the eye remembers is the color on it, however little. A
/// black-and-white cover has none.
pub fn palette(pixels: impl Iterator<Item = u32>) -> Vec<(f64, f64)> {
    const BINS: usize = 24;
    let mut bins = [[0.0f64; 4]; BINS]; // weight, a, b, chroma (weighted)
    let (mut count, mut total, mut colored) = (0.0, 0.0, 0.0);
    for rgb in pixels {
        let [_, a, b] = to_lab(rgb);
        let chroma = a.hypot(b);
        count += 1.0;
        total += chroma;
        if chroma < 0.025 {
            continue;
        }
        colored += 1.0;
        let weight = chroma.powf(1.5);
        let hue = b.atan2(a).rem_euclid(std::f64::consts::TAU);
        let bin = &mut bins[(hue / std::f64::consts::TAU * BINS as f64) as usize % BINS];
        for (sum, v) in bin.iter_mut().zip([weight, a * weight, b * weight, chroma * weight]) {
            *sum += v;
        }
    }
    // Fewer colored dots than this are specks (or the JPEG's own noise).
    if count == 0.0 || colored / count < 0.004 {
        return Vec::new();
    }
    let mut order: Vec<usize> = (0..BINS).filter(|&i| bins[i][0] > 0.0).collect();
    order.sort_by(|&a, &b| bins[b][0].total_cmp(&bins[a][0]));
    let mut picked: Vec<usize> = Vec::new();
    for i in order {
        let apart = |j: &usize| (i.abs_diff(*j)).min(BINS - i.abs_diff(*j)) >= 3;
        if picked.len() < 4 && picked.iter().all(apart) && picked.first().is_none_or(|&f| bins[i][0] >= bins[f][0] * 0.07) {
            picked.push(i);
        }
    }
    // A cover with little color on it gets softer colors than a vivid one, never none.
    let vivid = (total / count / 0.07).clamp(0.75, 1.0);
    picked.into_iter().map(|i| (bins[i][2].atan2(bins[i][1]), (bins[i][3] / bins[i][0] * 1.15).clamp(0.09, 0.155) * vivid)).collect()
}

/// The middle of each cell of a [w] × [h] grid, row by row, as 0–1.
fn grid(w: usize, h: usize) -> impl Iterator<Item = (f64, f64)> {
    (0..h).flat_map(move |y| (0..w).map(move |x| (x as f64 / (w - 1) as f64, y as f64 / (h - 1) as f64)))
}

fn to_bytes(c: [f64; 3]) -> [f32; 3] {
    c.map(|v| (from_linear(v.clamp(0.0, 1.0)) * 255.0) as f32)
}

/// The color at each spot (0–1 across and down) of a window with a few soft pools of light in it.
fn pools(cover: &[(f64, f64)], accent: u32, dark: bool) -> impl Fn(f64, f64) -> Lab {
    let [_, a, b] = to_lab(accent);
    let own = [(b.atan2(a), 0.075)];
    let colors = if cover.is_empty() { &own[..] } else { cover };
    // Where each pool sits, how far it reaches, how light it is, and which color it takes. Bright
    // ones at the corners the panels cover, the darkest where the page is.
    let pools = [
        (0.04, 0.02, 0.34, 1.00, 0),
        (0.98, 0.00, 0.36, 0.86, 1),
        (0.96, 1.00, 0.38, 0.95, 2),
        (0.00, 0.98, 0.34, 0.62, 3),
        (0.50, 0.55, 0.36, 0.45, 0),
    ]
    .map(|(x, y, reach, bright, n): (f64, f64, f64, f64, usize)| {
        let (hue, chroma) = colors[n % colors.len()];
        // The same color again leans to a neighbouring one, so one color still has depth.
        let hue = hue + if n < colors.len() { 0.0 } else if n % 2 == 0 { 0.35 } else { -0.35 };
        let (l, chroma) = if dark { (0.12 + 0.27 * bright, chroma * (0.55 + 0.45 * bright)) } else { (0.985 - 0.10 * bright, chroma * (0.25 + 0.45 * bright)) };
        (x, y, reach, [l, hue.cos() * chroma, hue.sin() * chroma])
    });
    move |px, py| {
        let (mut sum, mut lab) = (0.0, [0.0; 3]);
        for (cx, cy, reach, color) in &pools {
            let weight = (-((px - cx).powi(2) + (py - cy).powi(2)) / (2.0 * reach * reach)).exp();
            sum += weight;
            (0..3).for_each(|n| lab[n] += color[n] * weight);
        }
        lab.map(|v| v / sum)
    }
}

/// A small grid of colors (0–255 each, fractions kept) that [Field::picture] draws at any size.
#[derive(Clone, PartialEq)]
pub struct Field {
    w: usize,
    h: usize,
    cells: Vec<[f32; 3]>,
}

impl Field {
    /// Soft pools of a cover's colors for the window behind the glass, dark (or light) enough for
    /// text everywhere. [accent] colors it when the cover has no color of its own.
    pub fn pools(cover: &[(f64, f64)], accent: u32, dark: bool) -> Field {
        let (w, h) = (48, 30);
        let color = pools(cover, accent, dark);
        let cells = grid(w, h).map(|(x, y)| to_bytes(limited(lab_to_linear(shown(color(x, y))), dark))).collect();
        Field { w, h, cells }
    }

    /// Now Playing's background: the cover itself (already blurred, [side] × [side] colors), a little
    /// richer, and no brighter than white text can sit on. Where it's white, gray or black, the
    /// cover's few colors (or the accent) are mixed in, so it's never a flat gray.
    pub fn from_cover(blurred: &[u32], side: usize, cover: &[(f64, f64)], accent: u32) -> Field {
        let color = pools(cover, accent, true);
        let cells = grid(side, side)
            .zip(blurred)
            .map(|((x, y), &rgb)| {
                let [l, a, b] = to_lab(rgb);
                let [_, pool_a, pool_b] = color(x, y);
                let gray = 1.0 - (a.hypot(b) / 0.06).min(1.0);
                // First as dark as it will be: a color looks much weaker on a light gray.
                let l = l.min(0.54);
                let c = lab_to_linear([l, a * 1.3 + pool_a * gray, b * 1.3 + pool_b * gray]).map(|v| v.clamp(0.0, 1.0));
                let y = light(c);
                to_bytes(if y > 0.16 { c.map(|v| v * 0.16 / y) } else { c })
            })
            .collect();
        Field { w: side, h: side, cells }
    }

    /// Drawn into [out], [width] × [height] in RGB: one dot per screen pixel, so nothing is stretched. A smooth
    /// curve (cubic B-spline) runs through the grid, and each dot is rounded up or down by a fine
    /// pattern in step with the fraction it lost, which hides the bands dark colors would show.
    pub fn draw(&self, width: usize, height: usize, out: &mut [u8]) {
        // For each dot along one side: the first of its four cells, and their shares.
        let steps = |cells: usize, dots: usize| -> Vec<([usize; 4], [f32; 4])> {
            (0..dots)
                .map(|i| {
                    let at = (i as f32 + 0.5) / dots as f32 * (cells - 1) as f32;
                    let (n, t) = (at.floor() as isize, at.fract());
                    let share = [(1.0 - t).powi(3), 3.0 * t.powi(3) - 6.0 * t * t + 4.0, -3.0 * t.powi(3) + 3.0 * t * t + 3.0 * t + 1.0, t.powi(3)];
                    ([-1, 0, 1, 2].map(|o| (n + o).clamp(0, cells as isize - 1) as usize), share.map(|s| s / 6.0))
                })
                .collect()
        };
        let (across, down) = (steps(self.w, width), steps(self.h, height));
        let mut out = out.iter_mut();
        let mut line = vec![[0.0f32; 3]; self.w];
        for (y, (rows, shares)) in down.iter().enumerate() {
            for (x, cell) in line.iter_mut().enumerate() {
                *cell = [0, 1, 2].map(|n| (0..4).map(|k| self.cells[rows[k] * self.w + x][n] * shares[k]).sum());
            }
            for (x, (columns, shares)) in across.iter().enumerate() {
                // Interleaved gradient noise: even everywhere, no clumps.
                let noise = (52.982_918 * (0.067_110_56 * x as f32 + 0.005_837_15 * y as f32).fract()).fract();
                for n in 0..3 {
                    let v = line[columns[0]][n] * shares[0] + line[columns[1]][n] * shares[1] + line[columns[2]][n] * shares[2] + line[columns[3]][n] * shares[3];
                    if let Some(dot) = out.next() {
                        *dot = (v + noise) as u8;
                    }
                }
            }
        }
    }

    /// The color along the top edge, for the line around the window.
    pub fn top(&self) -> u32 {
        let mean = |n: usize| (self.cells[..self.w].iter().map(|c| c[n]).sum::<f32>() / self.w as f32).round() as u32;
        mean(0) << 16 | mean(1) << 8 | mean(2)
    }
}

// ---------------- The glass itself ----------------

/// What a panel does to the colors behind it, the same all over: (tint, strength).
pub const PANEL_DARK: (u32, f64) = (0x101014, 0.30);
pub const PANEL_LIGHT: (u32, f64) = (0xFFFFFF, 0.42);
/// The light on a panel's upper part, at its strongest.
pub const SHEEN_DARK: f64 = 0.045;
pub const SHEEN_LIGHT: f64 = 0.25;

/// Room around a panel for its shadow (pixels at 100%).
pub const MARGIN: f64 = 10.0;

/// A glass panel as RGBA, [width] × [height] with [MARGIN] around it included, all in screen pixels
/// ([scale] = 1.25 for 125%): a clear tint, light along the edge (strongest from above, a reflection
/// below, as on a thick piece of glass), a sheen at the top and a soft shadow around it.
pub fn panel(width: usize, height: usize, radius: f64, scale: f64, dark: bool) -> Vec<u8> {
    let margin = MARGIN * scale;
    let (half_w, half_h) = (width as f64 / 2.0 - margin, height as f64 / 2.0 - margin);
    let radius = (radius * scale).min(half_w).min(half_h);
    let ((tint, strength), sheen) = if dark { (PANEL_DARK, SHEEN_DARK) } else { (PANEL_LIGHT, SHEEN_LIGHT) };
    let tint = [16, 8, 0].map(|s| channel(tint, s));
    let mut out = Vec::with_capacity(width * height * 4);
    // Further from the sides than this, their light is gone and the corners are past: the rest of the row
    // is all one color. A big panel is mostly that, and it's drawn at every step of a resize.
    let plain = (margin + (40.0 * scale).max(radius)).ceil() as usize;
    for y in 0..height {
        let py = y as f64 + 0.5 - height as f64 / 2.0;
        let mut x = 0;
        while x < width {
            if x == plain + 1 && x + plain < width {
                let last = out.len() - 4;
                for _ in x..width - plain {
                    out.extend_from_within(last..last + 4);
                }
                x = width - plain;
            }
            let px = x as f64 + 0.5 - width as f64 / 2.0;
            // How far inside the rounded edge (negative = outside), and which way the edge faces.
            let (qx, qy) = (px.abs() - half_w + radius, py.abs() - half_h + radius);
            let outside = qx.max(0.0).hypot(qy.max(0.0));
            let depth = (radius - outside - qx.max(qy).min(0.0)) / scale;
            let inside = (depth * scale + 0.5).clamp(0.0, 1.0);
            let faces = if outside > 0.0 { qy.max(0.0) / outside } else if qy > qx { 1.0 } else { 0.0 };
            let down = faces * py.signum();
            // Premultiplied color and alpha, laid on from the back.
            let mut c = [0.0f64; 4];
            let mut lay = |color: [f64; 3], a: f64| {
                (0..3).for_each(|n| c[n] = color[n] * a + c[n] * (1.0 - a));
                c[3] = a + c[3] * (1.0 - a);
            };
            if inside < 1.0 {
                let fade = (1.0 + depth / MARGIN).clamp(0.0, 1.0);
                lay([0.0; 3], fade * fade * (if dark { 0.30 } else { 0.10 }) * (1.0 - inside));
            }
            if inside > 0.0 {
                let white = [255.0; 3];
                let from_top = (py + half_h) / (2.0 * half_h);
                let glow = (-depth / 6.0).exp();
                let rim = (-(depth / 0.9).powi(2)).exp();
                let above = (-down).max(0.0);
                let below = down.max(0.0);
                lay(tint, strength * inside);
                lay(white, sheen * (1.0 - from_top / 0.5).clamp(0.0, 1.0) * inside);
                if dark {
                    lay(white, (0.03 + 0.09 * above + 0.05 * below) * glow * inside);
                    lay(white, (0.13 + 0.34 * above + 0.13 * below) * rim * inside);
                } else {
                    lay(white, (0.10 + 0.25 * above) * glow * inside);
                    lay(white, (0.55 + 0.40 * above) * rim * inside);
                }
            }
            let a = c[3];
            (0..3).for_each(|n| out.push(if a > 0.0 { (c[n] / a).round().clamp(0.0, 255.0) as u8 } else { 0 }));
            out.push((a * 255.0).round() as u8);
            x += 1;
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    impl Field {
        fn picture(&self, width: usize, height: usize) -> Vec<u8> {
            let mut out = vec![0; width * height * 3];
            self.draw(width, height, &mut out);
            out
        }
    }

    fn accents() -> impl Iterator<Item = u32> {
        crate::app::ACCENTS.iter().map(|a| a.1 & 0xFFFFFF)
    }

    fn pixels(picture: &[u8]) -> impl Iterator<Item = u32> + '_ {
        picture.chunks(3).map(|c| (c[0] as u32) << 16 | (c[1] as u32) << 8 | c[2] as u32)
    }

    fn chroma(rgb: u32) -> f64 {
        let [_, a, b] = to_lab(rgb);
        a.hypot(b)
    }

    /// theme.slint's text colors on the window, on its panels and cards, and on a chosen row.
    #[test]
    fn text_is_readable_over_any_cover() {
        // Worked out once: the same for every cover.
        let tints = [true, false].map(|dark| accents().map(|a| (a, accent_text(a, dark))).collect::<Vec<_>>());
        let covers = (0..=5).flat_map(|r| (0..=5).flat_map(move |g| (0..=5).map(move |b| (r * 51) << 16 | (g * 51) << 8 | (b * 51))));
        for cover in covers {
            for (dark, text, secondary, (tint, alpha), sheen, card, pill, pill_alpha) in
                [(true, WHITE, 0xB8B8C0, PANEL_DARK, SHEEN_DARK, (0x1C1C20, 0.42), WHITE, 0.13), (false, BLACK, 0x505056, PANEL_LIGHT, SHEEN_LIGHT, (WHITE, 0.5), BLACK, 0.07)]
            {
                // The cover's color with its opposite, and alone.
                for colors in [vec![cover], vec![cover, WHITE ^ cover]] {
                    let field = Field::pools(&palette(colors.into_iter()), 0xFF3B30, dark);
                    for window in pixels(&field.picture(24, 15)) {
                        let panel = over(tint, alpha, window);
                        let lit = over(WHITE, sheen, panel);
                        let chosen = over(pill, pill_alpha, panel);
                        for back in [window, panel, lit, over(card.0, card.1, window)] {
                            assert!(contrast(text, back) >= 7.0, "text on {cover:06x}: {back:06x}");
                            assert!(contrast(secondary, back) >= 4.5, "secondary on {cover:06x}: {back:06x} {}", contrast(secondary, back));
                            for &(accent, shown) in &tints[!dark as usize] {
                                assert!(contrast(shown, back) >= 4.5, "{accent:06x} on {cover:06x}: {back:06x}");
                            }
                        }
                        assert!(contrast(text, chosen) >= 7.0, "chosen row on {cover:06x}");
                        for &(accent, shown) in &tints[!dark as usize] {
                            assert!(contrast(shown, chosen) >= 3.0, "{accent:06x}'s icon on a chosen row over {cover:06x}");
                        }
                    }
                }
            }
        }
        for accent in crate::app::ACCENTS.iter().map(|a| a.1 & 0xFFFFFF) {
            assert!(contrast(WHITE, accent_fill(accent)) >= 4.5);
        }
    }

    /// "Parade" (Parannoul) is white with a few blue and red marks: 3.0.2 made that flat gray.
    #[test]
    fn a_mostly_white_cover_still_gives_color() {
        let cover = (0..1000).map(|i| match i % 25 { 0 => 0x4060D0, 1 => 0xD05048, _ => 0xF8F9FB });
        // Now Playing too.
        let now_playing = Field::from_cover(&[0xF4F5F7; 64], 8, &palette(cover.clone()), 0xAF52DE).picture(40, 25);
        let mean = pixels(&now_playing).map(chroma).sum::<f64>() / 1000.0;
        assert!(mean > 0.03, "Now Playing: {mean}");
        assert!(pixels(&now_playing).all(|c| contrast(WHITE, c) >= 4.5));
        let colors = palette(cover);
        assert!(colors.len() >= 2, "blue and red: {colors:?}");
        for dark in [true, false] {
            let picture = Field::pools(&colors, 0xAF52DE, dark).picture(40, 25);
            let mean = pixels(&picture).map(chroma).sum::<f64>() / 1000.0;
            assert!(mean > if dark { 0.045 } else { 0.02 }, "dark {dark}: {mean}");
        }
    }

    /// 3.0.3 cut off what a dark screen can't show, so gold and orange covers turned the window red.
    #[test]
    fn a_dark_window_keeps_the_covers_hue() {
        for cover in [0xE0A030, 0xC8601A, 0x34C759, 0x2F5FA8, 0xD05048] {
            let [_, a, b] = to_lab(cover);
            // The top left corner, where the cover's own color is strongest.
            let corner = pixels(&Field::pools(&palette(std::iter::repeat_n(cover, 1000)), 0xAF52DE, true).picture(48, 30)).next().unwrap();
            let [_, a2, b2] = to_lab(corner);
            let off = (b2.atan2(a2) - b.atan2(a)).sin().abs();
            assert!(off < 0.2, "{cover:06x} became {corner:06x}, off by {off:.2}");
            assert!(chroma(corner) > 0.03, "{cover:06x} went gray: {corner:06x}");
        }
    }

    #[test]
    fn the_default_accent_is_the_icons_purple() {
        assert_eq!(crate::app::ACCENTS[crate::app::DEFAULT_ACCENT].0, "Purple");
    }

    #[test]
    fn a_black_and_white_cover_takes_the_accent() {
        let colors = palette((0..1000).map(|i| (i % 256) * 0x010101));
        assert!(colors.is_empty());
        let purple = Field::pools(&colors, 0xAF52DE, true);
        assert!(purple != Field::pools(&colors, 0x34C759, true));
        assert!(pixels(&purple.picture(40, 25)).map(chroma).sum::<f64>() / 1000.0 > 0.03);
    }

    /// No blocks and no bands: neighbouring dots differ by a step or two at most, and the pattern
    /// that hides the bands changes from dot to dot instead of in clumps.
    #[test]
    fn the_background_has_no_visible_pixels() {
        let (w, h) = (900, 560);
        let picture = Field::pools(&palette([0x2F7FA8, 0xA78BFA, 0x5FF0B8].into_iter()), 0xFF3B30, true).picture(w, h);
        let at = |x: usize, y: usize| picture[(y * w + x) * 3 + 1] as i32;
        let mut runs = 0;
        for y in 0..h {
            for x in 1..w {
                assert!((at(x, y) - at(x - 1, y)).abs() <= 2, "a step at {x},{y}");
                runs += (at(x, y) != at(x - 1, y)) as usize;
            }
        }
        let mean = (w * h) as f64 / runs as f64;
        assert!(mean < 3.5, "dots clump together: {mean:.1} in a row");
    }

    #[test]
    fn a_panel_is_clear_inside_lit_at_the_edge_and_shadowed_outside() {
        let (w, h) = (260, 200);
        let glass = panel(w, h, 18.0, 1.0, true);
        let alpha = |x: usize, y: usize| glass[(y * w + x) * 4 + 3];
        let red = |x: usize, y: usize| glass[(y * w + x) * 4];
        assert!(alpha(130, 150) < 90, "see-through: {}", alpha(130, 150));
        assert!(red(130, 10) > 180 && red(130, 150) < 40, "a bright upper edge over a dark tint");
        assert!(alpha(130, 6) > 0 && red(130, 6) == 0, "a shadow");
        assert!(alpha(0, 0) < 4 && alpha(11, 11) < 60, "round corners");
        // The quick way through the middle leaves no seam, and both halves mirror each other.
        for scale in [1.0, 1.25] {
            let glass = panel(w, h, 18.0, scale, true);
            assert_eq!(glass.len(), w * h * 4);
            for y in 0..h {
                let at = |x: usize| &glass[(y * w + x) * 4..][..4];
                for x in 0..w {
                    assert!(at(x).iter().zip(at(w - 1 - x)).all(|(a, b)| a.abs_diff(*b) <= 1), "{x},{y}");
                    let step = if x > 60 && x < w - 60 { at(x)[3].abs_diff(at(x - 1)[3]) } else { 0 };
                    assert!(step <= 1, "a seam at {x},{y}");
                }
            }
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
