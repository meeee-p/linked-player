//! How the window looks: the theme and accent, the soft colors behind everything (from the playing
//! song's cover), Now Playing's backdrop, and the glass panels drawn to fit.

use super::{win, with_ui};
use crate::app::{self, App};
use crate::artwork;
use crate::core::glass::{self, Field};
use crate::model::{LinkGroup, SongRef};
use crate::{player, runtime, win32};
use crate::{AppWindow, Theme, Ui};
use slint::{Color, ComponentHandle, Image, Rgb8Pixel, SharedPixelBuffer, Timer, TimerMode};
use std::cell::RefCell;
use std::time::Duration;

/// A picture of soft colors as large as the window.
#[derive(Default)]
struct Colors {
    /// The cover (and theme, and accent) they were made from.
    key: String,
    field: Option<Field>,
    /// Counts the pictures asked for: one that arrives after a newer was asked for is dropped.
    serial: u32,
}

#[derive(Default)]
struct State {
    /// Behind the window.
    wash: Colors,
    /// The next one fades in over the last (another song), instead of taking its place (a resize).
    wash_fades: bool,
    /// Behind Now Playing.
    backdrop: Colors,
    /// What the glass panels were last drawn for: width, height, scale, dark, with Now Playing's.
    glass_for: Option<(f32, f32, f32, bool, bool)>,
    resized: Timer,
}

thread_local! {
    static STATE: RefCell<State> = RefCell::default();
}

fn with<R>(f: impl FnOnce(&mut State) -> R) -> R {
    STATE.with_borrow_mut(f)
}

/// Theme and accent color, from the settings.
pub fn apply_theme() {
    let Some(w) = win() else { return };
    w.set_theme_mode(app::with(|a| a.theme) as i32);
    apply(&w);
}

/// The colors that depend on the window being dark or light: the accent, made readable, and the
/// playing song's colors behind it all. Called again when Windows switches between the two.
pub fn apply(w: &AppWindow) {
    let theme = w.global::<Theme>();
    let dark = theme.get_dark();
    let accent = accent();
    theme.set_accent_raw(opaque(accent));
    theme.set_accent_on_dark(opaque(glass::accent_text(accent, true)));
    theme.set_accent(opaque(glass::accent_text(accent, dark)));
    theme.set_accent_fill(opaque(glass::accent_fill(accent)));
    let on = win32::transparency();
    theme.set_glass(on);
    if on {
        paint_glass(w);
        refresh_wash(w, player::with(|p| p.current().cloned()).as_ref());
    } else {
        with(|s| s.wash = Colors { serial: s.wash.serial + 1, ..Default::default() });
        w.global::<Ui>().set_wash_on(false);
        win32::frame(w, dark, None);
    }
}

/// The accent color, 0xRRGGBB.
fn accent() -> u32 {
    app::with(|a| a.accent_color()) & 0xFF_FFFF
}

pub fn opaque(rgb: u32) -> Color {
    Color::from_argb_encoded(0xFF00_0000 | rgb)
}

/// A linked group's bar color: the one picked for it; else its first song's cover color (Settings
/// → "Link colors from album art"; the accent until the cover is in); else the accent color.
pub fn group_color(a: &App, g: &LinkGroup) -> Color {
    let from_cover = || a.art_colors.then(|| g.song_ids.iter().find_map(|id| a.song(id)))?.and_then(|s| artwork::art_color(&s));
    Color::from_argb_encoded(g.color.map(|c| c as u32).or_else(from_cover).unwrap_or(a.accent_color()))
}

// ---------------- The colors behind the window ----------------

/// They follow the playing song. Made again only for another cover, theme or accent (a cover
/// without colors, or no cover at all, takes the accent's).
pub fn refresh_wash(w: &AppWindow, song: Option<&SongRef>) {
    let theme = w.global::<Theme>();
    if !theme.get_glass() {
        return;
    }
    let (dark, accent) = (theme.get_dark(), accent());
    let look = format!("|{dark}|{accent}");
    let is_shown = |key: &str| with(|s| s.wash.key == key);
    let mut key = song.map_or("none".into(), |s| artwork::key_of(s, 200)) + &look;
    if is_shown(&key) {
        return;
    }
    let mut colors = Vec::new();
    if let Some(s) = song {
        match artwork::cover(s, 200) {
            Some(img) => colors = cover_palette(&img),
            // Still loading: the last colors stay until it arrives, which refreshes the player
            // (unless they're the other theme's or accent's).
            None if !artwork::is_missing(s, 200) && with(|x| x.wash.key.ends_with(&look)) => return,
            None => key = format!("none{look}"),
        }
    }
    if is_shown(&key) {
        return;
    }
    let field = Field::pools(&colors, accent, dark);
    // The thin line Windows draws around the window takes the color along its top edge.
    win32::frame(w, dark, Some(field.top()));
    with(|s| {
        s.wash.key = key;
        s.wash.field = Some(field);
        s.wash_fades = true;
    });
    paint(|s| &mut s.wash, show_wash);
}

/// Two pictures take turns, so a new one can fade in over the last.
fn show_wash(ui: &Ui, image: Image) {
    let (fade, serial) = with(|s| (std::mem::take(&mut s.wash_fades), s.wash.serial));
    let into_b = ui.get_wash_b_shown() != (ui.get_wash_on() && fade);
    if into_b {
        ui.set_wash_b(image);
    } else {
        ui.set_wash_a(image);
    }
    ui.set_wash_b_shown(into_b);
    ui.set_wash_on(true);
    // Once it has faded in, the last one's memory is given back.
    runtime::later(700, move || {
        if with(|s| s.wash.serial != serial) {
            return;
        }
        with_ui(|ui| if ui.get_wash_b_shown() { ui.set_wash_a(Image::default()) } else { ui.set_wash_b(Image::default()) });
    });
}

/// Now Playing's background, from [cover] of [song]. Blurring copies the whole cover, so that's only
/// done when the cover changes.
pub fn refresh_backdrop(song: &SongRef, cover: &Image) {
    let key = format!("{}|{}", artwork::key_of(song, 1000), accent());
    if with(|s| s.backdrop.key == key) {
        return;
    }
    let field = cover_colors(cover);
    with(|s| {
        s.backdrop.key = key;
        s.backdrop.field = field.or(s.backdrop.field.take());
    });
    paint(|s| &mut s.backdrop, |ui, image| ui.set_np_backdrop(image));
}

/// Draws colors to cover the window, away from the window's thread, and hands the picture to [show].
fn paint(which: fn(&mut State) -> &mut Colors, show: fn(&Ui, Image)) {
    let Some((width, height)) = win().and_then(|w| picture_size(&w)) else { return };
    let Some((field, serial)) = with(|s| {
        let colors = which(s);
        colors.serial += 1;
        colors.field.clone().map(|f| (f, colors.serial))
    }) else {
        return;
    };
    runtime::bg("colors", move || {
        let mut buffer = SharedPixelBuffer::<Rgb8Pixel>::new(width as u32, height as u32);
        field.draw(width, height, buffer.make_mut_bytes());
        runtime::ui(move || {
            if with(|s| which(s).serial == serial) {
                with_ui(|ui| show(ui, Image::from_rgb8(buffer)));
            }
        });
    });
}

/// The window's size in screen pixels, for a picture that covers it. On a very large screen a little
/// smaller, to stay light (13 MB): there the dots are too fine to see.
fn picture_size(w: &AppWindow) -> Option<(usize, usize)> {
    let size = w.window().size();
    let (x, y) = (size.width as f64, size.height as f64);
    let fit = (4_200_000.0 / (x * y).max(1.0)).sqrt().min(1.0);
    (x >= 1.0 && y >= 1.0).then_some(((x * fit).ceil() as usize, (y * fit).ceil() as usize))
}

/// A cover's strongest colors (`glass::palette`).
fn cover_palette(img: &Image) -> Vec<(f64, f64)> {
    let Some(px) = img.to_rgba8() else { return Vec::new() };
    glass::palette(px.as_slice().iter().map(|p| rgb([p.r, p.g, p.b])))
}

/// A cover blurred until only its colors are left, for Now Playing's background.
fn cover_colors(img: &Image) -> Option<Field> {
    use image::imageops::{self, FilterType};
    let px = img.to_rgba8()?;
    let buf = image::RgbaImage::from_raw(px.width(), px.height(), px.as_bytes().to_vec())?;
    let colors = |img: &image::RgbaImage| -> Vec<u32> { img.pixels().map(|p| rgb([p.0[0], p.0[1], p.0[2]])).collect() };
    // The strongest colors come from this same picture: the small cover may not be loaded yet.
    let small = imageops::resize(&buf, 200, 200, FilterType::Triangle);
    let palette = glass::palette(colors(&small).into_iter());
    let blurred = colors(&imageops::fast_blur(&imageops::resize(&small, 48, 48, FilterType::Triangle), 4.0));
    Some(Field::from_cover(&blurred, 48, &palette, accent()))
}

fn rgb([r, g, b]: [u8; 3]) -> u32 {
    (r as u32) << 16 | (g as u32) << 8 | b as u32
}

// ---------------- Glass ----------------

/// The window's glass panels, drawn to fit it.
pub fn paint_glass(w: &AppWindow) {
    let (ui, theme) = (w.global::<Ui>(), w.global::<Theme>());
    let (width, height) = (ui.get_window_w(), ui.get_window_h());
    if !theme.get_glass() || width < 1.0 || height < 1.0 {
        return;
    }
    let (dark, scale, np_open) = (theme.get_dark(), w.window().scale_factor(), ui.get_nowplaying_open());
    // A resize says so twice (width and height), and any setting comes by here.
    let now = Some((width, height, scale, dark, np_open));
    if with(|s| std::mem::replace(&mut s.glass_for, now)) == now {
        return;
    }
    let scale = scale as f64;
    let panel = |width: f64, height: f64, radius: f64, dark: bool| {
        let dots = |v: f64| ((v + 2.0 * glass::MARGIN) * scale).round().max(1.0) as usize;
        let (x, y) = (dots(width), dots(height));
        let rgba = glass::panel(x, y, radius, scale, dark);
        Image::from_rgba8(SharedPixelBuffer::clone_from_slice(&rgba, x as u32, y as u32))
    };
    // As laid out in app.slint: the title bar on top, 10 px around and between them, 8 px under the player bar.
    let (width, height) = (width as f64, height as f64 - crate::core::title_bar::HEIGHT);
    let (side, next) = (ui.get_sidebar_w() as f64, ui.get_upnext_w() as f64);
    ui.set_glass_sidebar(panel(side, height - 10.0, 18.0, dark));
    ui.set_glass_bar(panel(width - side - 30.0, 76.0, 38.0, dark));
    ui.set_glass_upnext(panel(next, height - 94.0, 18.0, dark));
    if np_open {
        ui.set_glass_queue(panel(380.0, height - 96.0, 24.0, true));
    }
}

/// The window (or its screen's scale) changed size: the glass fits at once, the colors behind it a
/// moment after the last change.
pub fn window_sized() {
    let Some(w) = win() else { return };
    paint_glass(&w);
    with(|s| {
        s.resized.start(TimerMode::SingleShot, Duration::from_millis(100), || {
            paint(|s| &mut s.wash, show_wash);
            paint(|s| &mut s.backdrop, |ui, image| ui.set_np_backdrop(image));
        })
    });
}
