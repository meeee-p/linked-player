//! The little bits of Windows the window toolkit doesn't cover: a dark title bar that follows the
//! app's theme, the keyboard's media keys, and whether the window is minimized. Nothing happens
//! on other systems (the app is built there only for tests).

use crate::AppWindow;

/// Makes the title bar dark or light, in the app's own background color (the player bar's) with
/// a dimmed title, so it runs into the window. `mode` is 0 = follow Windows, 1 = light, 2 = dark.
/// The colors need Windows 11; Windows 10 keeps its own (dark or light) bar.
#[cfg(windows)]
pub fn title_bar(w: &AppWindow, mode: i32) {
    use slint::ComponentHandle;
    let dark = match mode {
        1 => false,
        2 => true,
        _ => windows_dark(),
    };
    let Some(hwnd) = hwnd(w) else {
        // The window isn't on screen yet: try again once it is.
        let weak = w.as_weak();
        slint::Timer::single_shot(std::time::Duration::from_millis(50), move || {
            if let Some(w) = weak.upgrade() {
                if hwnd(&w).is_some() {
                    title_bar(&w, mode);
                }
            }
        });
        return;
    };
    // COLORREF is 0x00BBGGRR. Theme.bg (#1c1c1e / #ffffff) and Theme.secondary (#98989f / #6e6e73).
    let (back, text): (u32, u32) = if dark { (0x001E1C1C, 0x009F9898) } else { (0x00FFFFFF, 0x00736E6E) };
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
pub fn title_bar(_w: &AppWindow, _mode: i32) {}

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

/// Whether Windows apps are set to dark (Settings → Personalization → Colors).
#[cfg(windows)]
fn windows_dark() -> bool {
    use windows_sys::Win32::System::Registry::{RegGetValueW, HKEY_CURRENT_USER, RRF_RT_REG_DWORD};
    let key: Vec<u16> = "Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize\0".encode_utf16().collect();
    let name: Vec<u16> = "AppsUseLightTheme\0".encode_utf16().collect();
    let mut value: u32 = 1;
    let mut size: u32 = 4;
    let r = unsafe { RegGetValueW(HKEY_CURRENT_USER, key.as_ptr(), name.as_ptr(), RRF_RT_REG_DWORD, std::ptr::null_mut(), &mut value as *mut u32 as *mut _, &mut size) };
    r == 0 && value == 0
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
