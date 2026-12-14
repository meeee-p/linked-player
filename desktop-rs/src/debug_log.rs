//! The debug log: one line per event in %APPDATA%\Linked Player\debug.log, a week / 5,000 lines
//! kept, secrets taken out (shared rules in core::debug_text). Written on its own thread.

use crate::core::debug_text;
use std::io::Write;
use std::sync::mpsc::{channel, Sender};
use std::sync::{LazyLock, Mutex};

enum Job {
    Line(String),
    Read(Sender<String>),
    Clear,
}

static WRITER: LazyLock<Mutex<Sender<Job>>> = LazyLock::new(|| {
    let (tx, rx) = channel::<Job>();
    std::thread::Builder::new()
        .name("debug-log".into())
        .spawn(move || {
            let path = crate::store::file("debug.log");
            let mut writes = 0u32;
            for job in rx {
                match job {
                    Job::Line(line) => {
                        if let Ok(mut f) = std::fs::OpenOptions::new().create(true).append(true).open(&path) {
                            let _ = writeln!(f, "{line}");
                        }
                        writes += 1;
                        if writes % 200 == 1 {
                            trim(&path);
                        }
                    }
                    Job::Read(back) => {
                        let _ = back.send(std::fs::read_to_string(&path).unwrap_or_default());
                    }
                    Job::Clear => {
                        let _ = std::fs::write(&path, "");
                    }
                }
            }
        })
        .ok();
    Mutex::new(tx)
});

fn trim(path: &std::path::Path) {
    let Ok(text) = std::fs::read_to_string(path) else { return };
    let lines: Vec<String> = text.lines().map(str::to_string).collect();
    let oldest = (chrono::Local::now() - chrono::Duration::days(debug_text::MAX_DAYS)).format("%Y-%m-%d").to_string();
    let n = lines.len();
    let kept = debug_text::trim(lines, &oldest);
    if kept.len() != n {
        let mut out = kept.join("\n");
        out.push('\n');
        let _ = std::fs::write(path, out);
    }
}

fn add(level: char, area: &str, message: &str) {
    let stamp = chrono::Local::now().format("%Y-%m-%d %H:%M:%S").to_string();
    let line = debug_text::line(&stamp, level, area, message);
    if cfg!(debug_assertions) {
        eprintln!("{line}");
    }
    let _ = WRITER.lock().unwrap().send(Job::Line(line));
}

pub fn info(area: &str, message: &str) {
    add('I', area, message)
}
pub fn warn(area: &str, message: &str) {
    add('W', area, message)
}
pub fn error(area: &str, message: &str) {
    add('E', area, message)
}

/// The whole log with a heading (for Copy debug log).
pub fn text() -> String {
    let (tx, rx) = channel();
    let _ = WRITER.lock().unwrap().send(Job::Read(tx));
    let body = rx.recv_timeout(std::time::Duration::from_secs(3)).unwrap_or_default();
    format!(
        "== Linked Player for Windows {} (build {}, Rust) · {} ==\n{}",
        crate::build_info::VERSION,
        crate::build_info::BUILD,
        os_name(),
        if body.trim().is_empty() { "(nothing logged)\n".to_string() } else { body }
    )
}

pub fn clear() {
    let _ = WRITER.lock().unwrap().send(Job::Clear);
}

pub fn os_name() -> String {
    format!("{} {}", std::env::consts::OS, std::env::consts::ARCH)
}
