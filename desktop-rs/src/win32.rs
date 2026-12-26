//! The little bits of Windows the window toolkit doesn't cover: the app's own title bar (dragging,
//! resizing and the buttons), the keyboard's media keys, and whether the window is minimized.
//! Little happens on other systems (the app is built there only for tests).

use crate::AppWindow;

/// Tells Windows whether the window is dark or light and which color ([back], 0xRRGGBB: the one along
/// the window's top edge; None = the plain background) the thin line around it gets (Windows 11).
/// The first time, it also hooks up the app's own title bar.
#[cfg(windows)]
pub fn frame(w: &AppWindow, dark: bool, back: Option<u32>) {
    use slint::ComponentHandle;
    thread_local!(static WANTED: std::cell::Cell<(bool, Option<u32>)> = const { std::cell::Cell::new((false, None)) });
    WANTED.set((dark, back));
    let Some(hwnd) = hwnd(w) else {
        // The window isn't on screen yet: try again until it is, with the colors wanted by then
        // (Windows' dark setting is only known once the window is there).
        thread_local!(static WAITING: std::cell::Cell<bool> = const { std::cell::Cell::new(false) });
        if WAITING.replace(true) {
            return;
        }
        let weak = w.as_weak();
        slint::Timer::single_shot(std::time::Duration::from_millis(10), move || {
            WAITING.set(false);
            if let Some(w) = weak.upgrade() {
                let (dark, back) = WANTED.get();
                frame(&w, dark, back);
            }
        });
        return;
    };
    own_title_bar::install(hwnd);
    // COLORREF is 0x00BBGGRR. Theme.bg (#1c1c1e / #ffffff).
    let back = back.unwrap_or(if dark { 0x1C1C1E } else { 0xFFFFFF });
    let back = (back & 0xFF) << 16 | (back & 0xFF00) | (back >> 16) & 0xFF;
    unsafe {
        use windows_sys::Win32::Graphics::Dwm::{DwmSetWindowAttribute, DWMWA_BORDER_COLOR, DWMWA_USE_IMMERSIVE_DARK_MODE};
        let on: i32 = dark as i32;
        DwmSetWindowAttribute(hwnd, DWMWA_USE_IMMERSIVE_DARK_MODE as u32, &on as *const i32 as *const _, 4);
        DwmSetWindowAttribute(hwnd, DWMWA_BORDER_COLOR as u32, &back as *const u32 as *const _, 4);
    }
}

#[cfg(not(windows))]
pub fn frame(_w: &AppWindow, _dark: bool, _back: Option<u32>) {}

/// A title bar button was clicked where Windows doesn't handle them (trying the app in the cloud).
pub fn title_button(w: &AppWindow, button: i32) {
    use slint::ComponentHandle;
    match button {
        1 => w.window().set_minimized(true),
        2 => {
            let on = !w.window().is_maximized();
            w.window().set_maximized(on);
            w.global::<crate::Ui>().set_window_maximized(on);
        }
        _ => {
            w.window().dispatch_event(slint::platform::WindowEvent::CloseRequested);
        }
    }
}

/// Windows' own bar is hidden (`no-frame` in app.slint). By answering Windows' question "what's under
/// the mouse?" (`core::title_bar`), everything it does with a title bar keeps working: dragging,
/// snapping, double-clicks, the right-click menu, the resizing edges and Windows 11's snap layouts
/// over the maximize button. In return Windows keeps the mouse there to itself, so the buttons'
/// hover and clicks are passed on from here.
#[cfg(windows)]
mod own_title_bar {
    use crate::core::title_bar::{part, Part};
    use crate::Ui;
    use slint::ComponentHandle;
    use std::cell::{Cell, RefCell};
    use std::collections::HashMap;
    use windows_sys::Win32::Foundation::{HWND, LPARAM, LRESULT, POINT, RECT, WPARAM};
    use windows_sys::Win32::Graphics::Dwm::{DwmExtendFrameIntoClientArea, DwmSetWindowAttribute, DWMWA_WINDOW_CORNER_PREFERENCE, DWMWCP_ROUND};
    use windows_sys::Win32::Graphics::Gdi::ScreenToClient;
    use windows_sys::Win32::UI::Controls::MARGINS;
    use windows_sys::Win32::UI::HiDpi::{GetDpiForWindow, GetSystemMetricsForDpi};
    use windows_sys::Win32::UI::Input::KeyboardAndMouse::{TrackMouseEvent, TME_LEAVE, TME_NONCLIENT, TRACKMOUSEEVENT};
    use windows_sys::Win32::UI::Shell::{
        DefSubclassProc, RemoveWindowSubclass, SHAppBarMessage, SetWindowSubclass, ABE_BOTTOM, ABE_LEFT, ABE_RIGHT, ABE_TOP, ABM_GETAUTOHIDEBAREX, ABM_GETSTATE, ABS_AUTOHIDE,
        APPBARDATA,
    };
    use windows_sys::Win32::UI::WindowsAndMessaging::*;

    const ID: usize = 0x4C50;
    /// The mouse left the title bar.
    const WM_NCMOUSELEAVE: u32 = 0x02A2;

    thread_local! {
        static INSTALLED: Cell<bool> = const { Cell::new(false) };
        static HOVER: Cell<i32> = const { Cell::new(0) };
        static PRESSED: Cell<i32> = const { Cell::new(0) };
    }

    /// The exe's own icon at the size the window needs now (icon.ico has a drawing for each: at the
    /// small ones, the window toolkit's one shrunk picture gets thin and blurry). None = not found.
    unsafe fn icon(hwnd: HWND, which: WPARAM) -> Option<LPARAM> {
        thread_local!(static LOADED: RefCell<HashMap<i32, LPARAM>> = RefCell::new(HashMap::new()));
        let size = GetSystemMetricsForDpi(if which as u32 == ICON_BIG { SM_CXICON } else { SM_CXSMICON }, GetDpiForWindow(hwnd));
        let load = || LoadImageW(GetWindowLongPtrW(hwnd, GWLP_HINSTANCE) as _, 1 as _, IMAGE_ICON, size, size, 0) as LPARAM;
        Some(LOADED.with_borrow_mut(|l| *l.entry(size).or_insert_with(load))).filter(|i| *i != 0)
    }

    /// Asks for both icons again: `messages` puts in the right ones.
    unsafe fn set_icons(hwnd: HWND) {
        for which in [ICON_SMALL, ICON_BIG] {
            if let Some(icon) = icon(hwnd, which as WPARAM) {
                SendMessageW(hwnd, WM_SETICON, which as WPARAM, icon);
            }
        }
    }

    pub fn install(hwnd: HWND) {
        if INSTALLED.replace(true) {
            return;
        }
        unsafe {
            if SetWindowSubclass(hwnd, Some(messages), ID, 0) == 0 {
                crate::debug_log::error("app", "The title bar couldn't be hooked up: the window can't be dragged or resized");
                return;
            }
            set_icons(hwnd);
            // Windows' shadow and Windows 11's round corners, which a window without its bar loses.
            let line = MARGINS { cxLeftWidth: 0, cxRightWidth: 0, cyTopHeight: 0, cyBottomHeight: 1 };
            DwmExtendFrameIntoClientArea(hwnd, &line);
            let round = DWMWCP_ROUND;
            DwmSetWindowAttribute(hwnd, DWMWA_WINDOW_CORNER_PREFERENCE as u32, &round as *const _ as *const _, 4);
            // Laid out again with the messages below in place (a window that starts maximized).
            SetWindowPos(hwnd, std::ptr::null_mut(), 0, 0, 0, 0, SWP_FRAMECHANGED | SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE);
            show(IsZoomed(hwnd) != 0, |ui, on| ui.set_window_maximized(on));
            show(GetForegroundWindow() == hwnd, |ui, on| ui.set_window_active(on));
        }
    }

    /// Passes something on to the window's own drawing, once Windows is done with this message.
    fn show<T: Send + 'static>(value: T, set: fn(&Ui, T)) {
        crate::runtime::ui(move || {
            if let Some(w) = crate::ui::win() {
                set(&w.global::<Ui>(), value);
            }
        });
    }

    fn hover(button: i32) {
        if HOVER.replace(button) != button {
            show(button, |ui, b| ui.set_title_hover(b));
        }
        // Moving off a held button lets go of it.
        if PRESSED.get() != button {
            press(0);
        }
    }

    fn press(button: i32) {
        if PRESSED.replace(button) != button {
            show(button, |ui, b| ui.set_title_pressed(b));
        }
    }

    fn button(hit: WPARAM) -> i32 {
        match hit as u32 {
            HTMINBUTTON => 1,
            HTMAXBUTTON => 2,
            HTCLOSE => 3,
            _ => 0,
        }
    }

    unsafe fn hit(hwnd: HWND, at: LPARAM) -> u32 {
        // Signed: a screen left of or above the main one has negative places.
        let mut p = POINT { x: at as i16 as i32, y: (at >> 16) as i16 as i32 };
        let mut size = RECT { left: 0, top: 0, right: 0, bottom: 0 };
        ScreenToClient(hwnd, &mut p);
        GetClientRect(hwnd, &mut size);
        let dpi = GetDpiForWindow(hwnd).max(96);
        let edge = GetSystemMetricsForDpi(SM_CXSIZEFRAME, dpi) + GetSystemMetricsForDpi(SM_CXPADDEDBORDER, dpi);
        match part((p.x, p.y), (size.right, size.bottom), dpi as f64 / 96.0, edge, IsZoomed(hwnd) != 0) {
            Part::Inside => HTCLIENT,
            Part::Bar => HTCAPTION,
            Part::Minimize => HTMINBUTTON,
            Part::Maximize => HTMAXBUTTON,
            Part::Close => HTCLOSE,
            Part::Edge(-1, -1) => HTTOPLEFT,
            Part::Edge(1, -1) => HTTOPRIGHT,
            Part::Edge(-1, 1) => HTBOTTOMLEFT,
            Part::Edge(1, 1) => HTBOTTOMRIGHT,
            Part::Edge(-1, _) => HTLEFT,
            Part::Edge(1, _) => HTRIGHT,
            Part::Edge(_, -1) => HTTOP,
            Part::Edge(..) => HTBOTTOM,
        }
    }

    /// A taskbar that hides itself only comes back when the mouse can touch the screen's edge there,
    /// so a maximized window leaves it 2 pixels (Windows does this for its own title bars).
    unsafe fn leave_room_for_hidden_taskbar(area: &mut RECT) {
        let mut bar: APPBARDATA = std::mem::zeroed();
        bar.cbSize = std::mem::size_of::<APPBARDATA>() as u32;
        if SHAppBarMessage(ABM_GETSTATE, &mut bar) as u32 & ABS_AUTOHIDE == 0 {
            return;
        }
        for edge in [ABE_LEFT, ABE_TOP, ABE_RIGHT, ABE_BOTTOM] {
            bar.uEdge = edge;
            bar.rc = *area;
            if SHAppBarMessage(ABM_GETAUTOHIDEBAREX, &mut bar) != 0 {
                match edge {
                    ABE_LEFT => area.left += 2,
                    ABE_TOP => area.top += 2,
                    ABE_RIGHT => area.right -= 2,
                    _ => area.bottom -= 2,
                }
            }
        }
    }

    unsafe extern "system" fn messages(hwnd: HWND, msg: u32, wparam: WPARAM, lparam: LPARAM, _: usize, _: usize) -> LRESULT {
        match msg {
            WM_NCHITTEST => return hit(hwnd, lparam) as LRESULT,
            // The window toolkit sets its own picture, whenever it likes: ours goes in its place.
            WM_SETICON => return DefSubclassProc(hwnd, msg, wparam, icon(hwnd, wparam).unwrap_or(lparam)),
            // Moved to a screen with another scaling.
            WM_DPICHANGED => set_icons(hwnd),
            WM_NCCALCSIZE if wparam != 0 && IsZoomed(hwnd) != 0 => {
                let result = DefSubclassProc(hwnd, msg, wparam, lparam);
                leave_room_for_hidden_taskbar(&mut (*(lparam as *mut NCCALCSIZE_PARAMS)).rgrc[0]);
                return result;
            }
            WM_NCMOUSEMOVE => {
                hover(button(wparam));
                let mut track = TRACKMOUSEEVENT { cbSize: std::mem::size_of::<TRACKMOUSEEVENT>() as u32, dwFlags: TME_LEAVE | TME_NONCLIENT, hwndTrack: hwnd, dwHoverTime: 0 };
                TrackMouseEvent(&mut track);
            }
            // Not WM_MOUSELEAVE: when the mouse goes from the page to a button, that comes after the
            // button's first WM_NCMOUSEMOVE and would undo it.
            WM_NCMOUSELEAVE | WM_MOUSEMOVE => hover(0),
            // Left to Windows, these would draw its old buttons over ours.
            WM_NCLBUTTONDOWN | WM_NCLBUTTONDBLCLK if button(wparam) != 0 => {
                press(button(wparam));
                return 0;
            }
            WM_NCLBUTTONUP if button(wparam) != 0 => {
                let clicked = button(wparam) == PRESSED.get();
                press(0);
                if clicked {
                    let command = match button(wparam) {
                        1 => SC_MINIMIZE,
                        2 if IsZoomed(hwnd) != 0 => SC_RESTORE,
                        2 => SC_MAXIMIZE,
                        _ => SC_CLOSE,
                    };
                    PostMessageW(hwnd, WM_SYSCOMMAND, command as WPARAM, lparam);
                }
                return 0;
            }
            // The window's own menu (Restore, Move, Size…) on a right-click, as on any title bar.
            WM_NCRBUTTONDOWN if wparam as u32 == HTCAPTION => return 0,
            WM_NCRBUTTONUP if wparam as u32 == HTCAPTION => {
                let (x, y) = (lparam as i16 as i32, (lparam >> 16) as i16 as i32);
                let command = TrackPopupMenu(GetSystemMenu(hwnd, 0), TPM_RETURNCMD, x, y, 0, hwnd, std::ptr::null());
                if command != 0 {
                    PostMessageW(hwnd, WM_SYSCOMMAND, command as WPARAM, 0);
                }
                return 0;
            }
            WM_NCACTIVATE => {
                show(wparam != 0, |ui, on| ui.set_window_active(on));
                // -1: Windows doesn't draw its own bar for the change.
                return DefSubclassProc(hwnd, msg, wparam, -1);
            }
            WM_SIZE => {
                hover(0);
                if wparam as u32 != SIZE_MINIMIZED {
                    show(wparam as u32 == SIZE_MAXIMIZED, |ui, on| ui.set_window_maximized(on));
                }
            }
            WM_NCDESTROY => {
                RemoveWindowSubclass(hwnd, Some(messages), ID);
                INSTALLED.set(false);
            }
            _ => {}
        }
        DefSubclassProc(hwnd, msg, wparam, lparam)
    }
}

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
            // Another app (a browser…) may hold them: try again every 10 s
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
