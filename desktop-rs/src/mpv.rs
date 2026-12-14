//! The bits of libmpv's C API the player uses. libmpv-2.dll ships next to the app's exe; mpv
//! decodes every format, plays gaplessly, and talks to Windows' audio through WASAPI.

use libloading::{Library, Symbol};
use std::ffi::{c_char, c_double, c_int, c_void, CStr, CString};
use std::path::PathBuf;

pub const FORMAT_FLAG: c_int = 3;
pub const FORMAT_DOUBLE: c_int = 5;

pub const EVENT_NONE: c_int = 0;
pub const EVENT_SHUTDOWN: c_int = 1;
pub const EVENT_START_FILE: c_int = 6;
pub const EVENT_END_FILE: c_int = 7;
pub const EVENT_FILE_LOADED: c_int = 8;
pub const EVENT_AUDIO_RECONFIG: c_int = 18;
pub const EVENT_PROPERTY_CHANGE: c_int = 22;

pub const END_EOF: c_int = 0;
pub const END_ERROR: c_int = 4;

type Handle = *mut c_void;

#[repr(C)]
struct RawEvent {
    event_id: c_int,
    error: c_int,
    reply_userdata: u64,
    data: *mut c_void,
}

#[repr(C)]
struct RawProperty {
    name: *const c_char,
    format: c_int,
    data: *mut c_void,
}

#[repr(C)]
struct RawStartFile {
    playlist_entry_id: i64,
}

#[repr(C)]
struct RawEndFile {
    reason: c_int,
    error: c_int,
    playlist_entry_id: i64,
}

/// An event, read out of mpv's struct.
pub enum Event {
    None,
    Shutdown,
    StartFile(i64),
    EndFile { entry: i64, reason: i32 },
    FileLoaded,
    AudioReconfig,
    Flag(u64, bool),
    Double(u64, f64),
    Other,
}

struct Api {
    create: unsafe extern "C" fn() -> Handle,
    initialize: unsafe extern "C" fn(Handle) -> c_int,
    set_option_string: unsafe extern "C" fn(Handle, *const c_char, *const c_char) -> c_int,
    set_property_string: unsafe extern "C" fn(Handle, *const c_char, *const c_char) -> c_int,
    get_property_string: unsafe extern "C" fn(Handle, *const c_char) -> *mut c_char,
    free: unsafe extern "C" fn(*mut c_void),
    command: unsafe extern "C" fn(Handle, *mut *const c_char) -> c_int,
    observe_property: unsafe extern "C" fn(Handle, u64, *const c_char, c_int) -> c_int,
    wait_event: unsafe extern "C" fn(Handle, c_double) -> *mut RawEvent,
    terminate_destroy: unsafe extern "C" fn(Handle),
}

/// One libmpv player. libmpv's calls are thread-safe, so it's shared with the event thread.
pub struct Mpv {
    api: Api,
    handle: Handle,
    _lib: Library,
}

unsafe impl Send for Mpv {}
unsafe impl Sync for Mpv {}

fn candidates() -> Vec<PathBuf> {
    let mut out = Vec::new();
    if let Ok(exe) = std::env::current_exe() {
        if let Some(dir) = exe.parent() {
            out.push(dir.join("libmpv-2.dll"));
            out.push(dir.join("mpv-2.dll"));
        }
    }
    out.push(PathBuf::from("libmpv-2.dll"));
    out.push(PathBuf::from("../desktop/resources/windows/libmpv-2.dll"));
    out.push(PathBuf::from("libmpv.so.2"));
    out.push(PathBuf::from("libmpv.so"));
    out
}

fn c(s: &str) -> CString {
    CString::new(s.replace('\0', "")).unwrap_or_default()
}

impl Mpv {
    pub fn create() -> Option<Mpv> {
        let lib = candidates().into_iter().find_map(|p| unsafe { Library::new(&p).ok() })?;
        unsafe {
            macro_rules! sym {
                ($name:literal) => {{
                    let s: Symbol<*const c_void> = lib.get(concat!($name, "\0").as_bytes()).ok()?;
                    std::mem::transmute::<*const c_void, _>(*s)
                }};
            }
            let api = Api {
                create: sym!("mpv_create"),
                initialize: sym!("mpv_initialize"),
                set_option_string: sym!("mpv_set_option_string"),
                set_property_string: sym!("mpv_set_property_string"),
                get_property_string: sym!("mpv_get_property_string"),
                free: sym!("mpv_free"),
                command: sym!("mpv_command"),
                observe_property: sym!("mpv_observe_property"),
                wait_event: sym!("mpv_wait_event"),
                terminate_destroy: sym!("mpv_terminate_destroy"),
            };
            let handle = (api.create)();
            if handle.is_null() {
                return None;
            }
            Some(Mpv { api, handle, _lib: lib })
        }
    }

    pub fn option(&self, name: &str, value: &str) -> i32 {
        unsafe { (self.api.set_option_string)(self.handle, c(name).as_ptr(), c(value).as_ptr()) }
    }

    pub fn initialize(&self) -> i32 {
        unsafe { (self.api.initialize)(self.handle) }
    }

    pub fn set(&self, name: &str, value: &str) -> i32 {
        unsafe { (self.api.set_property_string)(self.handle, c(name).as_ptr(), c(value).as_ptr()) }
    }

    pub fn get(&self, name: &str) -> Option<String> {
        unsafe {
            let p = (self.api.get_property_string)(self.handle, c(name).as_ptr());
            if p.is_null() {
                return None;
            }
            let s = CStr::from_ptr(p).to_string_lossy().into_owned();
            (self.api.free)(p as *mut c_void);
            Some(s)
        }
    }

    pub fn get_f64(&self, name: &str) -> Option<f64> {
        self.get(name)?.parse().ok()
    }

    pub fn command(&self, args: &[&str]) -> i32 {
        let owned: Vec<CString> = args.iter().map(|a| c(a)).collect();
        let mut ptrs: Vec<*const c_char> = owned.iter().map(|s| s.as_ptr()).collect();
        ptrs.push(std::ptr::null());
        unsafe { (self.api.command)(self.handle, ptrs.as_mut_ptr()) }
    }

    pub fn observe(&self, name: &str, format: c_int, id: u64) {
        unsafe {
            (self.api.observe_property)(self.handle, id, c(name).as_ptr(), format);
        }
    }

    /// Waits for the next event (only ever called from the one event thread).
    pub fn wait_event(&self, timeout: f64) -> Event {
        unsafe {
            let e = (self.api.wait_event)(self.handle, timeout);
            if e.is_null() {
                return Event::None;
            }
            let e = &*e;
            match e.event_id {
                EVENT_NONE => Event::None,
                EVENT_SHUTDOWN => Event::Shutdown,
                EVENT_START_FILE if !e.data.is_null() => Event::StartFile((*(e.data as *const RawStartFile)).playlist_entry_id),
                EVENT_END_FILE if !e.data.is_null() => {
                    let d = &*(e.data as *const RawEndFile);
                    Event::EndFile { entry: d.playlist_entry_id, reason: d.reason }
                }
                EVENT_FILE_LOADED => Event::FileLoaded,
                EVENT_AUDIO_RECONFIG => Event::AudioReconfig,
                EVENT_PROPERTY_CHANGE if !e.data.is_null() => {
                    let p = &*(e.data as *const RawProperty);
                    if p.data.is_null() {
                        Event::Other
                    } else if p.format == FORMAT_FLAG {
                        Event::Flag(e.reply_userdata, *(p.data as *const c_int) != 0)
                    } else if p.format == FORMAT_DOUBLE {
                        Event::Double(e.reply_userdata, *(p.data as *const f64))
                    } else {
                        Event::Other
                    }
                }
                _ => Event::Other,
            }
        }
    }

    /// Stops playback and frees mpv. Not used: the event thread may still be waiting on it.
    #[allow(dead_code)]
    pub fn destroy(&self) {
        unsafe { (self.api.terminate_destroy)(self.handle) }
    }
}
