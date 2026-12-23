//! The little bits of Windows the window toolkit doesn't cover: a dark title bar that follows the
//! app's theme, the keyboard's media keys, and whether the window is minimized. Nothing happens
//! on other systems (the app is built there only for tests).

use crate::AppWindow;

/// Makes the title bar dark or light, in [back] (0xRRGGBB: the color along the window's top edge;
/// None = the plain background) with a dimmed title, so it runs into the window.
/// The colors need Windows 11; Windows 10 keeps its own (dark or light) bar.
#[cfg(windows)]
pub fn title_bar(w: &AppWindow, dark: bool, back: Option<u32>) {
    use slint::ComponentHandle;
    thread_local!(static WANTED: std::cell::Cell<(bool, Option<u32>)> = const { std::cell::Cell::new((false, None)) });
    WANTED.set((dark, back));
    let Some(hwnd) = hwnd(w) else {
        // The window isn't on screen yet: try again once it is, with the colors wanted by then
        // (Windows' dark setting is only known once the window is there).
        let weak = w.as_weak();
        slint::Timer::single_shot(std::time::Duration::from_millis(50), move || {
            if let Some(w) = weak.upgrade() {
                if hwnd(&w).is_some() {
                    let (dark, back) = WANTED.get();
                    title_bar(&w, dark, back);
                }
            }
        });
        return;
    };
    // COLORREF is 0x00BBGGRR. Theme.bg (#1c1c1e / #ffffff) and Theme.secondary (#b8b8c0 / #505056).
    let back = back.unwrap_or(if dark { 0x1C1C1E } else { 0xFFFFFF });
    let back = (back & 0xFF) << 16 | (back & 0xFF00) | (back >> 16) & 0xFF;
    let text: u32 = if dark { 0x00C0B8B8 } else { 0x00565050 };
    unsafe {
        use windows_sys::Win32::Graphics::Dwm::{DwmSetWindowAttribute, DWMWA_USE_IMMERSIVE_DARK_MODE};
        let on: i32 = dark as i32;
        DwmSetWindowAttribute(hwnd, DWMWA_USE_IMMERSIVE_DARK_MODE as u32, &on as *const i32 as *const _, 4);
        // DWMWA_BORDER_COLOR 34, DWMWA_CAPTION_COLOR 35, DWMWA_TEXT_COLOR 36 (Windows 11).
        for (attr, color) in [(34u32, back), (35, back), (36, text)] {
            DwmSetWindowAttribute(hwnd, attr, &color as *const u32 as *const _, 4);
        }
    }
}

#[cfg(not(windows))]
pub fn title_bar(_w: &AppWindow, _dark: bool, _back: Option<u32>) {}

#[cfg(windows)]
fn hwnd(w: &AppWindow) -> Option<windows_sys::Win32::Foundation::HWND> {
    use raw_window_handle::{HasWindowHandle, RawWindowHandle};
    use slint::ComponentHandle;
    let handle = w.window().window_handle();
    match handle.window_handle().ok()?.as_raw() {
        RawWindowHandle::Win32(h) => Some(h.hwnd.get() as _),
        _ => None,
    }
}

/// Whether Windows' "Transparency effects" are on (Settings → Personalization → Colors, or
/// Accessibility → Visual effects); without them the app's panels are solid.
#[cfg(windows)]
pub fn transparency() -> bool {
    use windows_sys::Win32::System::Registry::{RegGetValueW, HKEY_CURRENT_USER, RRF_RT_REG_DWORD};
    let key: Vec<u16> = "Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize\0".encode_utf16().collect();
    let name: Vec<u16> = "EnableTransparency\0".encode_utf16().collect();
    let mut value: u32 = 1;
    let mut size: u32 = 4;
    let r = unsafe { RegGetValueW(HKEY_CURRENT_USER, key.as_ptr(), name.as_ptr(), RRF_RT_REG_DWORD, std::ptr::null_mut(), &mut value as *mut u32 as *mut _, &mut size) };
    r != 0 || value != 0
}

/// `LP_SOLID=1` shows the solid look when trying the app in the cloud container.
#[cfg(not(windows))]
pub fn transparency() -> bool {
    std::env::var_os("LP_SOLID").is_none()
}

/// Whether the window is minimized (the player then ticks less often).
#[cfg(windows)]
pub fn minimized(w: &AppWindow) -> bool {
    match hwnd(w) {
        Some(h) => unsafe { windows_sys::Win32::UI::WindowsAndMessaging::IsIconic(h) != 0 },
        None => false,
    }
}

#[cfg(not(windows))]
pub fn minimized(w: &AppWindow) -> bool {
    use slint::ComponentHandle;
    w.window().is_minimized()
}

/// The keyboard's media keys (play/pause, next, previous, stop), wherever the focus is.
/// Registered on a thread of their own with a message loop, like the Kotlin app.
#[cfg(windows)]
pub fn media_keys() {
    std::thread::Builder::new()
        .name("media-keys".into())
        .stack_size(64 * 1024)
        .spawn(|| unsafe {
            use windows_sys::Win32::UI::Input::KeyboardAndMouse::{RegisterHotKey, MOD_NOREPEAT};
            use windows_sys::Win32::UI::WindowsAndMessaging::{GetMessageW, KillTimer, SetTimer, MSG, WM_HOTKEY, WM_TIMER};
            const KEYS: [(i32, u32); 4] = [(1, 0xB3), (2, 0xB0), (3, 0xB1), (4, 0xB2)];
            // Takes the keys it doesn't have yet; true once it has them all.
            let mut have = [false; 4];
            let take = |have: &mut [bool; 4]| {
                for (i, (id, vk)) in KEYS.iter().enumerate() {
                    if !have[i] {
                        have[i] = RegisterHotKey(std::ptr::null_mut(), *id, MOD_NOREPEAT, *vk) != 0;
                    }
                }
                have.iter().all(|h| *h)
            };
            // Another app (the Kotlin Linked Player, a browser…) may hold them: try again every 10 s
            // until it lets go.
            let mut timer = 0;
            if !take(&mut have) {
                crate::debug_log::warn("app", "Media keys are taken by another app; trying again every 10 s");
                timer = SetTimer(std::ptr::null_mut(), 0, 10_000, None);
            }
            let mut msg: MSG = std::mem::zeroed();
            while GetMessageW(&mut msg, std::ptr::null_mut(), 0, 0) > 0 {
                if msg.message == WM_TIMER && timer != 0 {
                    if take(&mut have) {
                        KillTimer(std::ptr::null_mut(), timer);
                        timer = 0;
                        crate::debug_log::info("app", "Media keys are ours again");
                    }
                } else if msg.message == WM_HOTKEY {
                    let id = msg.wParam as i32;
                    crate::runtime::ui(move || match id {
                        1 => crate::player::toggle(),
                        2 => crate::player::next(),
                        3 => crate::player::previous(),
                        _ => crate::player::pause(),
                    });
                }
            }
        })
        .ok();
}

#[cfg(not(windows))]
pub fn media_keys() {}
