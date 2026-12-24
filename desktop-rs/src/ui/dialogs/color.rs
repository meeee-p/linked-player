//! A linked group's color: from its covers, a few ready ones, or any color from the wheel.

use super::super::{action, icon, list, look, ss, with_ui};
use super::{show, then, update, After, Card, Dialog, Typed};
use crate::app::{self, GroupAt};
use crate::artwork;
use crate::color;
use crate::core::linked::{hex_format, hex_parse};
use crate::{DialogKind, Swatch, Ui};
use slint::{Color, Image, Rgba8Pixel, SharedPixelBuffer};

const PRESETS: [u32; 12] = [
    0xFFFF453A, 0xFFFF9F0A, 0xFFFFD60A, 0xFF30D158, 0xFF63E6E2, 0xFF30B0C7, 0xFF0A84FF, 0xFF5E5CE6, 0xFFAF52DE, 0xFFFF375F, 0xFFAC8E68, 0xFF8E8E93,
];

struct GroupColor {
    at: GroupAt,
    before: Option<i32>,
    chosen: Option<i32>,
    /// Where the wheel and the brightness slider are: hue, saturation, brightness.
    wheel: (f32, f32, f32),
}

fn swatches(colors: &[u32]) -> slint::ModelRc<Swatch> {
    list(colors.iter().map(|c| Swatch { color: Color::from_argb_encoded(*c), argb: *c as i32 }))
}

pub fn group_color(at: GroupAt) {
    let Some((before, shown, songs)) = app::with(|a| a.group_at(&at).map(|g| (g.color, look::group_color(a, g).as_argb_encoded(), a.songs_for(&g.song_ids)))) else { return };
    let card = Card {
        kind: DialogKind::Color,
        title: "Group color".into(),
        ok: "Done",
        input: before.map(hex_format).unwrap_or_default(),
        actions: vec![action("automatic", "Automatic", icon::NONE)],
        ..Default::default()
    };
    // The wheel starts at the color the group shows now (its own, or the automatic one).
    let mut d = GroupColor { at, before, chosen: before, wheel: (0.0, 0.0, 1.0) };
    d.turn_wheel(shown);
    with_ui(|ui| {
        const SIZE: u32 = 340;
        ui.set_dialog_presets(swatches(&PRESETS));
        ui.set_dialog_swatches(swatches(&[]));
        ui.set_dialog_wheel(Image::from_rgba8(SharedPixelBuffer::<Rgba8Pixel>::clone_from_slice(&color::wheel(SIZE), SIZE, SIZE)));
        ui.set_dialog_color(Color::from_argb_encoded(shown));
    });
    let serial = show(d, card);
    // Colors from the group's covers, once they're read.
    artwork::cover_colors(&songs, move |colors| {
        update(serial, |_: &mut GroupColor| {
            with_ui(|ui| ui.set_dialog_swatches(swatches(&colors)));
        });
    });
}

impl GroupColor {
    /// Picks [argb]: the preview and the hex code (unless it's being typed) follow.
    fn choose(&mut self, argb: u32, typed: bool) {
        self.chosen = Some(argb as i32);
        with_ui(|ui| {
            ui.set_dialog_color(Color::from_argb_encoded(argb));
            if !typed {
                ui.set_dialog_input(ss(hex_format(argb as i32)));
            }
        });
    }

    /// Moves the wheel's spot and brightness to [argb] (brightness at least 0.2, like the slider).
    fn turn_wheel(&mut self, argb: u32) {
        let (h, s, v) = color::to_hsb(argb);
        self.show_wheel((h, s, v.max(0.2)));
    }

    fn show_wheel(&mut self, (h, s, v): (f32, f32, f32)) {
        self.wheel = (h, s, v);
        let (x, y) = color::wheel_spot(h, s);
        with_ui(|ui| {
            ui.set_dialog_wheel_x(x);
            ui.set_dialog_wheel_y(y);
            ui.set_dialog_bright(v);
        });
    }

    /// A color from the wheel (or the brightness slider).
    fn choose_from_wheel(&mut self, (h, s, v): (f32, f32, f32)) {
        self.show_wheel((h, s, v));
        self.choose(color::from_hsb(h, s, v), false);
    }
}

impl Dialog for GroupColor {
    fn action(&mut self, _: &str) -> After {
        let at = self.at.clone();
        then(move || app::with_mut(|a| a.set_group_color(&at, None)))
    }

    fn done(self: Box<Self>, ok: bool, _: Typed) {
        // The wheel's picture isn't kept while no dialog shows it.
        with_ui(|ui| ui.set_dialog_wheel(Image::default()));
        if ok && self.chosen != self.before {
            app::with_mut(|a| a.set_group_color(&self.at, self.chosen));
        }
    }
}

/// Changes the color dialog, if that's what's open.
fn with(f: impl FnOnce(&mut GroupColor)) {
    update(super::SERIAL.get(), f);
}

pub fn start(ui: &Ui) {
    ui.on_dialog_swatch(|argb| {
        with(|d| {
            d.turn_wheel(argb as u32);
            d.choose(argb as u32, false);
        })
    });
    ui.on_dialog_hex(|text| {
        if let Some(argb) = hex_parse(&text) {
            with(|d| {
                d.turn_wheel(argb as u32);
                d.choose(argb as u32, true);
            });
        }
    });
    ui.on_dialog_wheel_picked(|dx, dy| {
        let (h, s) = color::wheel_pick(dx, dy);
        with(|d| d.choose_from_wheel((h, s, d.wheel.2)));
    });
    ui.on_dialog_bright_changed(|v| with(|d| d.choose_from_wheel((d.wheel.0, d.wheel.1, v.clamp(0.2, 1.0)))));
}
