//! What every app does when Last.fm turns scrobbles down (`ScrobbleRules.kt` in :core):
//! sign out on 9 (queue kept), wait when Last.fm is busy or refused the app, otherwise send the
//! batch again one by one and drop only a single scrobble that is still turned down.

/// Scrobbles sent in one request (Last.fm's limit).
pub const BATCH: usize = 50;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Step {
    Wait,
    SignOut,
    OneByOne,
    Drop,
}

fn busy(code: i64) -> bool {
    matches!(code, 8 | 11 | 16 | 29)
}

fn app_refused(code: i64) -> bool {
    matches!(code, 4 | 10 | 13 | 14 | 15 | 26)
}

/// What to do when a batch of `batch_size` scrobbles gets Last.fm error `code`.
pub fn step(code: i64, batch_size: usize) -> Step {
    if code == 9 {
        Step::SignOut
    } else if busy(code) || app_refused(code) {
        Step::Wait
    } else if batch_size > 1 {
        Step::OneByOne
    } else {
        Step::Drop
    }
}

/// Words for the Last.fm card after error `code`.
pub fn message(code: i64) -> String {
    if code == 9 {
        "Last.fm signed you out. Sign in again to send your scrobbles.".into()
    } else if busy(code) {
        "Last.fm is busy. Scrobbles will be sent later.".into()
    } else if app_refused(code) {
        format!("Last.fm turned the app away (error {code}). Scrobbles are kept.")
    } else {
        format!("Last.fm turned down a scrobble (error {code}).")
    }
}

/// Why Last.fm ignored a scrobble it otherwise accepted, for the debug log.
pub fn ignored_reason(code: i64) -> String {
    match code {
        1 => "artist ignored".into(),
        2 => "track ignored".into(),
        3 => "time too old".into(),
        4 => "time in the future".into(),
        5 => "daily scrobble limit reached".into(),
        c => format!("ignored (code {c})"),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn same_steps_as_the_phones() {
        assert_eq!(step(9, 50), Step::SignOut);
        for code in [8, 11, 16, 29, 4, 10, 13, 14, 15, 26] {
            assert_eq!(step(code, 50), Step::Wait);
            assert_eq!(step(code, 1), Step::Wait);
        }
        assert_eq!(step(6, 50), Step::OneByOne);
        assert_eq!(step(6, 1), Step::Drop);
        assert_eq!(step(99, 1), Step::Drop);
        assert_eq!(message(26), "Last.fm turned the app away (error 26). Scrobbles are kept.");
        assert_eq!(ignored_reason(5), "daily scrobble limit reached");
    }
}
