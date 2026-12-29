//! What clicks on a page do: its rows and tiles, their menus, and the buttons in its header.

use super::menus::{self, item, item_for, MenuItem};
use super::page_row::{Row, SongRow};
use super::{dialogs, icon, nav, now_playing, pages, selection, Route};
use crate::app::{self, AlbumSort, GroupAt, SongSort};
use crate::core::stats::Kind;
use crate::model::{match_key, SongRef};
use crate::store::prefs;
use crate::{downloads, offline, player, youtube, RowKind, Ui};

// ---------------- Playing the page ----------------

/// Plays the page's songs from [at]; [group_from_top]: a linked song starts its whole group.
fn play_page(at: usize, group_from_top: bool) {
    let (songs, list) = nav::songs();
    if player::play_from(songs, at, list, group_from_top) {
        player::mark_from(nav::key());
    }
}

pub fn shuffle_page(smart: bool) {
    let (songs, list) = nav::songs();
    if player::shuffle_play(songs, smart, list) {
        player::mark_from(nav::key());
    }
}

fn play_song(s: SongRef) {
    player::play(vec![s], 0, None);
}

// ---------------- Rows ----------------

fn pressed(i: i32, shift: bool) {
    if let Some(Row::Song(row)) = nav::row(i) {
        if nav::with_page(|p| p.selectable) {
            selection::click(&nav::songs().0, row.pos, shift);
        }
    }
}

/// A row was double-clicked (or a link in the page clicked once).
fn activated(i: i32) {
    match nav::row(i) {
        Some(Row::Song(row)) => {
            selection::clear();
            // The duplicates aren't a list to play through.
            if nav::route() == Route::Duplicates {
                play_song(row.song);
            } else {
                play_page(row.pos, true);
            }
        }
        Some(Row::Artist(a)) => nav::open(Route::Artist(a.name.clone())),
        Some(Row::Picture { open: Some(route), .. }) => nav::open(route),
        Some(Row::Picture { songs, .. }) => songs.into_iter().take(1).for_each(play_song),
        Some(Row::Heading { key, .. }) => nav::filter(|f| {
            let folded = &mut f.linked_collapsed;
            if !folded.remove(&key) {
                folded.insert(key);
            }
            prefs::set("linkedCollapsed", folded.iter().cloned().collect::<Vec<_>>().join("\n"));
        }),
        Some(Row::GroupSong { at, i, songs }) => {
            player::play(songs.to_vec(), i, at.playlist);
        }
        Some(Row::Plain(item)) if item.kind == RowKind::AddMusic => {
            if let Some(list) = nav::songs().1 {
                dialogs::add_music(list);
            }
        }
        _ => {}
    }
}

/// A playlist row's artist or album was clicked: opens it (the album with the song pointed out).
fn go(i: i32, what: &str) {
    let Some(Row::Song(SongRow { song, .. })) = nav::row(i) else { return };
    if what == "album" {
        nav::open_album_at(&song.album_id, &song.id);
        return;
    }
    // The artist as shown, when the library has a page for it; else the album's artist.
    let k = match_key(&song.artist);
    let has_page = app::with(|a| a.artists.iter().any(|x| match_key(&x.name) == k));
    nav::open(Route::Artist(if has_page { &song.artist } else { song.library_artist() }.to_string()));
}

fn menu(i: i32) -> Vec<MenuItem> {
    match nav::row(i) {
        // Right-clicking one of several selected songs: the menu is for all of them.
        Some(Row::Song(row)) if selection::count_picked() > 1 && selection::has(&row.song.id) => selection::menu(),
        Some(Row::Song(row)) => song_row_menu(&row),
        Some(Row::Artist(a)) => menus::artist_menu(&a.name, &a.songs),
        Some(Row::Picture { open: Some(Route::Album(id)), songs, .. }) => menus::album_menu(&id, &songs),
        Some(Row::Picture { open: Some(Route::StatsOf(..)), .. }) => Vec::new(),
        Some(Row::Picture { open: Some(_), songs, .. }) => menus::list_menu(&songs),
        Some(Row::Picture { open: None, songs, .. }) => songs.first().map(|s| menus::song_menu(s, None, false)).unwrap_or_default(),
        _ => Vec::new(),
    }
}

fn song_row_menu(row: &SongRow) -> Vec<MenuItem> {
    let list = nav::songs().1;
    let mut m = menus::song_menu(&row.song, list.as_deref(), row.track);
    // Clicking a linked song plays its group from the top; this starts right at this song.
    let mid_group = app::with(|a| a.group(&row.song.id, list.as_deref()).is_some_and(|g| g.song_ids.first() != Some(&row.song.id)));
    if mid_group && nav::route() != Route::Duplicates {
        let pos = row.pos;
        // After "Remove from Playlist".
        let at = usize::from(m[0].is_removal());
        m.insert(at, item(icon::PLAYLIST_PLAY, "Play from Here", move || play_page(pos, false)));
    }
    m
}

/// The buttons on a linked group (Linked), its songs, and a stats page's song, artist or album.
fn button(i: i32, what: &str) {
    match (nav::row(i), what) {
        (Some(Row::GroupTop { at, .. }), "color") => dialogs::group_color(at),
        (Some(Row::GroupTop { at, .. }), "rename") => dialogs::rename_group(at),
        (Some(Row::GroupTop { at, .. }), "unlink") => app::with_mut(|a| a.unlink(&at)),
        (Some(Row::GroupSong { at, i, .. }), "up") => move_in_group(&at, i, i.wrapping_sub(1)),
        (Some(Row::GroupSong { at, i, .. }), "down") => move_in_group(&at, i, i + 1),
        (Some(Row::Entity { is: Some((k, s)), .. }), "open") => match k {
            Kind::Song => play_song(s),
            Kind::Artist => nav::open(Route::Artist(s.library_artist().to_string())),
            Kind::Album => nav::open(Route::Album(s.album_id.clone())),
        },
        _ => {}
    }
}

fn move_in_group(at: &GroupAt, from: usize, to: usize) {
    app::with_mut(|a| a.move_in_group(at, from, to));
}

// ---------------- Tiles ----------------

fn tile_clicked(i: i32, t: i32) {
    match nav::row(i) {
        Some(Row::Tiles(tiles)) => {
            if let Some(tile) = tiles.get(t as usize) {
                nav::open(Route::Album(tile.album.id.clone()));
            }
        }
        Some(Row::Recap { picks, .. }) => {
            if let Some(pick) = picks.into_iter().nth(t as usize) {
                nav::open(pick.open);
            }
        }
        _ => {}
    }
}

fn tile_menu(i: i32, t: i32) -> Vec<MenuItem> {
    let Some(Row::Tiles(tiles)) = nav::row(i) else { return Vec::new() };
    tiles.get(t as usize).map(|t| menus::album_menu(&t.album.id, &t.album.songs)).unwrap_or_default()
}

// ---------------- The header ----------------

fn header_action(id: &str, x: f32, y: f32) {
    let menu = match id {
        "sort" => menus::choices(SongSort::ALL.iter().map(|o| (*o, o.label().into())), app::with(|a| a.song_sort), |o| {
            app::with_mut(|a| a.change_song_sort(*o))
        }),
        "albumsort" => menus::choices(AlbumSort::ALL.iter().map(|o| (*o, o.label().into())), app::with(|a| a.album_sort), |o| {
            app::with_mut(|a| a.change_album_sort(*o))
        }),
        "where" => menus::choices(pages::WHERE.iter().map(|w| w.to_string()).enumerate(), nav::filters(|f| f.songs_where), |i| nav::filter(|f| f.songs_where = *i)),
        "more" => more_menu(),
        "favorites" => return nav::filter(|f| f.songs_favorites ^= true),
        "inlibrary" => return nav::filter(|f| f.search_youtube = false),
        "youtube" => {
            youtube::forget_problem();
            return nav::filter(|f| f.search_youtube = true);
        }
        "albumfavorites" => return nav::filter(|f| f.albums_favorites ^= true),
        "artistfavorites" => return nav::filter(|f| f.artists_favorites ^= true),
        "artist" if nav::filters(|f| f.songs_artist.is_some()) => return nav::filter(|f| f.songs_artist = None),
        "artist" => return dialogs::pick_artist(),
        "download" => return downloads::download(&nav::songs().0),
        "edit" => match nav::route() {
            Route::Playlist(id) => return dialogs::edit_playlist(id),
            _ => return,
        },
        _ => return,
    };
    menus::open(x, y, menu);
}

fn more_menu() -> Vec<MenuItem> {
    let songs = nav::all_songs();
    let mut m = menus::list_menu(&songs);
    match nav::route() {
        Route::Album(_) => m.extend(menus::edit_album_item(&songs)),
        Route::Playlist(id) => {
            m.push(item_for(icon::EDIT, "Edit Playlist…", &id, dialogs::edit_playlist));
            m.push(item_for(icon::DELETE, "Delete Playlist…", &id, dialogs::delete_playlist));
        }
        _ => {}
    }
    m
}

fn favorite_page() {
    app::with_mut(|a| match nav::route() {
        Route::Album(id) => a.toggle_favorite_album(&id),
        Route::Artist(name) => a.toggle_favorite_artist(&name),
        Route::Playlist(id) => a.toggle_favorite_playlist(&id),
        _ => {}
    });
}

pub fn start(ui: &Ui) {
    ui.on_row_pressed(pressed);
    ui.on_row_activated(activated);
    ui.on_row_menu(|i, x, y| menus::open(x, y, menu(i)));
    ui.on_row_go(|i, what| go(i, &what));
    ui.on_row_button(|i, what| button(i, &what));
    ui.on_tile_clicked(tile_clicked);
    ui.on_tile_menu(|i, t, x, y| menus::open(x, y, tile_menu(i, t)));

    ui.on_action(|id, x, y| header_action(&id, x, y));
    ui.on_play_all(|| play_page(0, true));
    ui.on_shuffle_all(now_playing::page_shuffle);
    ui.on_shuffle_options(|x, y| {
        let shuffle = item(icon::SHUFFLE, "Shuffle", || shuffle_page(false));
        menus::open(x, y, vec![shuffle, item(icon::SHUFFLE, "Smart Shuffle (artists spread out)", || shuffle_page(true))]);
    });
    ui.on_hero_favorite_clicked(favorite_page);
    // An album's artist, under its title.
    ui.on_hero_subtitle_clicked(|| {
        let artist = nav::with_page(|p| p.header.subtitle.clone());
        nav::open(Route::Artist(artist));
    });
    ui.on_hero_offline_clicked(|| offline::change_only_playable(!offline::only_playable()));
    ui.on_hero_missing_clicked(|| {
        if let Route::Playlist(id) = nav::route() {
            dialogs::missing_songs(id);
        }
    });
}
