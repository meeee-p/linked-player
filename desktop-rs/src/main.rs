// The Windows app without a console window in release builds.
#![cfg_attr(all(windows, not(debug_assertions)), windows_subsystem = "windows")]

mod app;
mod artwork;
mod core;
mod debug_log;
mod downloads;
mod equalizer;
mod http;
mod lastfm;
mod local_music;
mod model;
mod mpv;
mod offline;
mod player;
mod runtime;
mod store;
mod subsonic;
mod sync;

mod build_info {
    include!(concat!(env!("OUT_DIR"), "/build_info.rs"));
}

slint::include_modules!();

fn main() {
    let w = AppWindow::new().unwrap();
    app::start();
    player::start();
    w.run().unwrap();
    player::shutdown();
}
