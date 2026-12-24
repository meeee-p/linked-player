//! Sync history: a copy of the sync data for each day, a week kept, to restore a playlist or the
//! favorites from.

use super::{decode, encode, with_mut, Restore};
use crate::core::sync::{SyncData, SyncEnvelope};
use crate::core::sync_history;
use crate::debug_log;
use crate::store::prefs;
use crate::subsonic::{self, Res, ServerConfig};

pub(super) fn save_today(c: &ServerConfig, data: &SyncData, device: &str) -> Res<()> {
    let day = chrono::Local::now().format("%Y-%m-%d").to_string();
    let key = format!("syncHistoryDay|{}", c.owner());
    if prefs::string(&key).as_deref() == Some(day.as_str()) {
        return Ok(());
    }
    let mut existing = subsonic::playlists_named(c, sync_history::PREFIX)?;
    let name = sync_history::name_for(&day);
    if !existing.contains_key(&name) {
        subsonic::write_playlist_comment(c, None, &name, &encode(&SyncEnvelope { format: 1, rev: 0, writer: device.to_string(), data: data.clone() }))?;
        debug_log::info("sync", "Saved today's copy of the sync data (sync history)");
        existing.insert(name, String::new());
    }
    for id in sync_history::outdated(&existing) {
        if !id.is_empty() {
            let _ = subsonic::delete_playlist(c, &id);
        }
    }
    prefs::set(&key, day.as_str());
    Ok(())
}

/// The days in the sync history, newest first (playlist id, "yyyy-MM-dd"). Network: call off the window's thread.
pub fn history_days(c: &ServerConfig) -> Res<Vec<(String, String)>> {
    Ok(sync_history::days(&subsonic::playlists_named(c, sync_history::PREFIX)?))
}

pub fn history_day(c: &ServerConfig, playlist_id: &str) -> Res<SyncData> {
    Ok(decode(&subsonic::playlist_comment(c, playlist_id)?)?.data)
}

/// Puts a playlist (or, with None, the favorite songs) from [then] back, in a sync now.
pub fn restore(then: SyncData, playlist_id: Option<String>) {
    let f: Restore = Box::new(move |now: &SyncData| match &playlist_id {
        None => sync_history::restore_favorites(now, &then),
        Some(id) => sync_history::restore_playlist(now, &then, id),
    });
    with_mut(|s| s.pending_restore = Some(f));
    super::sync();
}
