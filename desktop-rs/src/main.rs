// The Windows app without a console window in release builds.
#![cfg_attr(all(windows, not(debug_assertions)), windows_subsystem = "windows")]

#[macro_use]
mod model;

mod app;
mod artwork;
mod color;
// A port of the shared Kotlin :core module: a few of its parts only the phones use yet.
#[allow(dead_code)]
mod core;
mod debug_log;
mod downloads;
mod equalizer;
mod http;
mod json;
mod lastfm;
mod local_music;
mod mpv;
mod offline;
mod player;
mod runtime;
mod store;
mod subsonic;
mod sync;
mod ui;
mod win32;
mod youtube;

mod build_info {
    include!(concat!(env!("OUT_DIR"), "/build_info.rs"));
}

use linked_player_screens::*; // the screens (ui/*.slint)
use slint::ComponentHandle;
use store::prefs;

/// Settings key: draw the window with the graphics card (OpenGL) instead of the processor. Off by
/// default: Slint's software renderer only redraws what changed, and skips the graphics driver's
/// ~130 MB (measured on Windows 11, RUST_PORT_NOTES.md).
pub const GPU_DRAWING: &str = "rsGpuDrawing";

fn main() {
    // A crash is written down and shown (with Copy) the next time the app starts.
    let default_hook = std::panic::take_hook();
    std::panic::set_hook(Box::new(move |info| {
        let text = format!("{info}\n\n{}", std::backtrace::Backtrace::force_capture());
        let short: String = text.chars().take(20_000).collect();
        let _ = std::fs::write(store::file("last_crash.txt"), &short);
        debug_log::error("crash", &short.chars().take(500).collect::<String>());
        default_hook(info);
    }));

    // SLINT_BACKEND, when set, wins (for testing both).
    if std::env::var_os("SLINT_BACKEND").is_none() {
        let backend = if prefs::bool(GPU_DRAWING, false) { "winit-femtovg" } else { "winit-software" };
        std::env::set_var("SLINT_BACKEND", backend);
    }
    let w = AppWindow::new().expect("The window couldn't be created");
    // The size it had last time (in logical pixels, like the Kotlin app's "winW"/"winH").
    let (width, height) = (prefs::double("winW", 1280.0), prefs::double("winH", 850.0));
    w.window().set_size(slint::LogicalSize::new(width.max(900.0) as f32, height.max(596.0) as f32));
    if prefs::bool("winMax", false) {
        w.window().set_maximized(true);
    }
    ui::start(&w);
    app::start();
    player::start();
    win32::media_keys();

    // The player ticks less often while the window is minimized.
    let minimized = slint::Timer::default();
    let weak = w.as_weak();
    minimized.start(slint::TimerMode::Repeated, std::time::Duration::from_secs(1), move || {
        if let Some(w) = weak.upgrade() {
            player::set_minimized(win32::minimized(&w));
        }
    });

    let weak = w.as_weak();
    w.window().on_close_requested(move || {
        if let Some(w) = weak.upgrade() {
            let win = w.window();
            let max = win.is_maximized();
            prefs::set("winMax", max);
            if !max && !win.is_minimized() {
                let size = win.size().to_logical(win.scale_factor());
                prefs::set("winW", size.width as f64);
                prefs::set("winH", size.height as f64);
            }
        }
        slint::CloseRequestResponse::HideWindow
    });
    w.run().expect("The window stopped unexpectedly");
    // Anything changed in the last moment (saves normally wait 1.5 s) is written before leaving.
    app::with_mut(|a| a.save_now());
    player::shutdown();
}
