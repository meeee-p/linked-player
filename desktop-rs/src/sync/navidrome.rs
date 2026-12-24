//! "Copy to Navidrome": favorites as stars, playlists as real playlists (`core::mirror` decides).

use crate::core::mirror;
use crate::core::sync::SyncData;
use crate::debug_log;
use crate::store;
use crate::subsonic::{self, Res, ServerConfig};
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};

const FILE: &str = "navidrome_copy.json";

/// What this PC last copied (per server and user), so it only unstars its own stars.
#[derive(Default, Serialize, Deserialize)]
#[serde(default)]
struct Copied {
    owner: String,
    hash: String,
    songs: HashSet<String>,
    albums: HashSet<String>,
    written: HashMap<String, String>,
}

/// The next sync copies everything again.
pub fn start_over() {
    if let Some(last) = store::load::<Copied>(FILE) {
        store::save(&Copied { hash: String::new(), ..last }, FILE);
    }
}

pub fn copy(c: &ServerConfig, data: &SyncData) -> Res<()> {
    let last = store::load::<Copied>(FILE).filter(|s| s.owner == c.owner()).unwrap_or_default();
    let hash = mirror::data_hash(data);
    if last.hash == hash {
        return Ok(());
    }
    let t0 = std::time::Instant::now();
    let (starred, starred_albums) = subsonic::starred(c)?;
    let plan = mirror::plan(data, &starred, &starred_albums, &last.songs, &last.albums, &subsonic::own_playlists(c)?, &last.written);
    subsonic::set_stars(c, &plan.star, &plan.star_albums, true)?;
    subsonic::set_stars(c, &plan.unstar, &plan.unstar_albums, false)?;
    let mut written = last.written;
    for w in &plan.writes {
        subsonic::write_copied_playlist(c, w)?;
        written.insert(w.app_id.clone(), mirror::songs_hash(&w.songs));
    }
    for (id, name) in &plan.renames {
        subsonic::rename_playlist(c, id, name)?;
    }
    for id in &plan.deletes {
        let _ = subsonic::delete_playlist(c, id);
    }
    written.retain(|id, _| data.playlists.iter().any(|p| p.id == *id));
    let set = |ids: &[String]| ids.iter().cloned().collect();
    store::save(&Copied { owner: c.owner(), hash, songs: set(&data.favorites), albums: set(&data.favorite_albums), written }, FILE);
    if !plan.is_empty() {
        debug_log::info(
            "sync",
            &format!(
                "Copied to Navidrome in {} ms: {} starred, {} unstarred, {} playlists written, {} removed",
                t0.elapsed().as_millis(),
                plan.star.len() + plan.star_albums.len(),
                plan.unstar.len() + plan.unstar_albums.len(),
                plan.writes.len(),
                plan.deletes.len()
            ),
        );
    }
    Ok(())
}
