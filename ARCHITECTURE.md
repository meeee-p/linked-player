# Linked Player: how the code is built

The reference part of the project guide (moved out of `CLAUDE.md` in Dec 2026 so every session
doesn't have to read it all). Read the section you need when a task touches that part of the app.
`CLAUDE.md` has the rules; `HISTORY.md` has the notes on how each feature came to be;
`PLATFORM_DIFFERENCES.md` has what the iPhone and Windows apps do differently.

## Windows app, Rust (`desktop-rs/`, Dec 2026)

A port of the Windows app to Rust, for less memory and CPU and a snappier feel. It is now the
Windows app (the first, Kotlin one is gone; its code is in git up to build-131, its last installer in build-85), but still installs as **"Linked Player (Rust
preview)"** (`LinkedPlayer-Rust-Preview.msi`) next to the Kotlin app; renaming it is an open
question in TODO.md. It reads and writes the same `%APPDATA%\Linked Player` files. Every problem
and decision of the port is in **`RUST_PORT_NOTES.md`** (read it first; add to it as you go).
Work happens on a `claude/…` branch; merging to `main` needs the owner's OK.

- **Stack:** Rust 2021, **Slint 1.19** (Fluent style; `ui/*.slint`, a crate of their own (`linked-player-screens`), because Slint makes 15 MB of Rust from them; drawn by
  the software renderer by default, Settings → Appearance → "Draw with the graphics card" switches
  to femtovg/OpenGL at the next start, prefs `rsGpuDrawing`; `SLINT_BACKEND` wins), libmpv through
  `libloading` (`mpv.rs`; `libmpv-2.dll` next to the exe, `libmpv.so.2` on Linux), `ureq` + rustls
  for HTTP, `lofty` for tags, `image` for covers, `windows-sys` for the title bar and media
  keys (`win32.rs`), `rfd` for folder pickers. `version` in `desktop-rs/Cargo.toml` (each build
  puts the real one in) is the version in About; BUILD comes from `GITHUB_RUN_NUMBER`, Last.fm keys from the env or `local.properties`.
- **Layout (since 3.0.8):** `src/core/` is the Rust port of `:core` (linked shuffle, sync format + merge + path
  matching, history parts, sync history, stats, duplicates, mirror, audio format, debug text; unit
  tests beside each, `cargo test`). Around it:

  | Where | What's in it |
  |---|---|
  | `model.rs`, `store.rs`, `runtime.rs` | Songs, playlists, links…; JSON files + prefs (`write_in_order` keeps saves in order); threads, `notify`, snackbars |
  | `app/` | `App`, the library in memory: `loading` (start, scans, server list), `library` (albums, artists, hidden copies), `edits` (favorites, playlists, links, Undo) |
  | `player/` | `mod` (state, settings, resume), `queue` (play, Up Next, shuffle, radio), `engine` (mpv: loading, fallbacks, the event thread), `listen` (what counts as a play, sleep timer) |
  | `sync/` | `mod` (when and how), `convert` (library ↔ shared document, the songs' server names), `days` (sync history), `navidrome` (Copy to Navidrome) |
  | `lastfm/` | `mod` (sign-in, requests), `scrobbles` (queue, now playing, love), `history` (import, shared through the server) |
  | `subsonic.rs`, `http.rs`, `json.rs` | The server's API; one HTTP client; reading loose JSON |
  | `youtube.rs` | The YouTube Music trial: the helper's address, search, streams, Check. Its songs' ids start with `youtube:` (`Song::is_youtube`) and stay out of everything that syncs |
  | `artwork.rs`, `color.rs`, `local_music.rs`, `downloads.rs`, `equalizer.rs`, `offline.rs`, `mpv.rs`, `win32.rs`, `debug_log.rs` | One job each, as named |
  | `ui/` | `nav` + `route` (the open page, Back), `pages` + `stats` (build a page's rows), `page_row` + `lazy_list` (rows drawn as they scroll in), `upnext`, `now_playing`, `selection`, `reorder` (dragging), `menus`, `clicks`, `settings`, `look` (theme, glass, colors), `dialogs/` (one file per kind) |

  The screens (`desktop-rs/ui/*.slint`): `types` (what Rust and the screens share: `Item`, `RowKind`, `Mark`,
  `DialogKind`), `state` (globals `Ui`, `Settings`), `theme`, `widgets` (buttons, hover labels `TipArea`,
  right-clicks `MenuArea`, sliders, `Entrance`, `StartAt`), `drag`, then one file per part of the window.
  **Threading:** UI state lives on the window thread; background work goes through
  `runtime::bg_then`, changes are announced with `runtime::notify(changed::…)` bits and redrawn
  once per frame.
- **Testing in the cloud container:** `cargo test`; the app runs under Xvfb with
  `SLINT_BACKEND=winit-software` (apt: xvfb, libxkbcommon-x11-0, libmpv2, xdotool, x11-utils,
  imagemagick), driven with `xdotool` and checked with screenshots, against a made-up library in a
  temporary `APPDATA`: by hand with `tools/dev/windows-app.sh`, or all of it with `tools/dev/windows-tour.py`
  (~95 pictures in about a minute, against `fake-server.py`; `compare` lists what differs between two builds). Windows itself is tested by a Claude session on the owner's PC that builds
  the branch and measures memory/CPU (`RUST_PORT_NOTES.md` → Measurements); it works on a copy of
  the data folder with sync off and Last.fm signed out.
- **YouTube Music (a trial, Dec 2026):** `tools/youtube-helper/youtube_helper.py` runs on the owner's server and answers
  `/status`, `/search?q=`, `/song/ID` and `/stream/ID` (with `Range`), only for the owner's Tailscale login. Its README has the
  setup. The app plays a stream like the server's (`Source::YouTube`), without the MP3 fallback; when a song fails, the
  helper's reason goes in the debug log. Here, `tools/dev/fake-youtube.py` stands in for YouTube (tour `youtube`).
- **Look (3.0.3):** Liquid Glass without blur behind panels. `core/glass.rs` picks the playing cover's
  strongest colors (`palette`), lays them out as soft pools dark or light enough for text (`Field::pools`) and
  draws them at the window's real size (`Field::draw`, on its own thread). `ui/look.rs` does this per
  song and after a resize; `app.slint` fades from `Ui.wash-a` to `wash-b`. The sidebar, player bar
  and Up Next are `GlassPanel`s, whose tint, edge, sheen and shadow are a picture too (`glass::panel`, made in
  `ui/look.rs`, which knows their sizes: keep it in step with `app.slint`). Cards are the plain `Glass`
  (`Theme.panel`). `look()` sets the accent colors, solid panels when Windows'
  "Transparency effects" are off (`win32::transparency`; `LP_SOLID=1` on Linux) and the color of the line around the window.
  `Ui.narrow` (window under 1080 px) and `Ui.tight` (that with Up Next open) slim things down.
- **Title bar (3.0.5):** the app's own (`TitleBar` in `shell.slint`, `no-frame` in `app.slint`).
  `win32::own_title_bar` subclasses the window: it answers `WM_NCHITTEST` from `core/title_bar.rs` and passes the
  buttons' hover and clicks on, as Windows keeps the mouse there. The sizes are `Ui.title-h` / `title-button-w`
  (a test compares them with Rust's).
- **CI:** job `windows-rs` (when `desktop-rs/` or `.github/` changed): `cargo test` and
  `cargo build --release` side by side (`.github/scripts/windows-build.sh`), libmpv from shinchiro: **one pinned build** (`MPV_TAG`, `MPV_FILE`,
  `MPV_SHA256` in the workflow; the file is checked with `sha256sum -c`), taken first from this
  repo's own release `libmpv-<tag>` (made by the first build after a new pin, since shinchiro's
  builds don't stay up); to update, change the three values. WiX 5 (`desktop-rs/installer/preview.wxs`,
  per-user, its own UpgradeCode: keep it) → `LinkedPlayer-Rust-Preview.msi`, carried in releases
  like the other apps with its own "Latest versions" row.

## The phone app (Android)

- **One activity** (`MainActivity`) hosting Compose. It connects a Media3 `MediaController` to
  `PlaybackService`. Helper extensions `playList`, `playNext`, `addToQueue` live there.
- **`AppViewModel`** (`state/`) is the app's state as the screens see it (Compose `mutableStateOf`): the library
  (songs, albums, artists), what's playing, messages with Undo. Each area is a class of its own, reached
  through it: `vm.lists` (`UserLists`: favorites, playlists, links, all with Undo), `vm.settings` (`AppSettings`),
  `vm.downloads`, `vm.server`, `vm.sync`, `vm.lastFm`, `vm.watch`, `vm.loudness`, `vm.groupArt`, and
  `vm.suggest`. They take the view model for shared things (`showSnack`, `loadSongs`, `songs`). A setting is one
  line: `var theme by choice("theme", ThemeMode.System)` (`Saved` keeps and saves it).
  Note: properties read during `init` must be declared before the `init` block.
- **`PlaybackService`** is a Media3 `MediaLibraryService` (so Android Auto can browse). It puts the player
  together; the jobs around playing are classes in `player/`: `SessionCallback` (Android Auto, voice, resume),
  `PlayTracker` (history, play counts, scrobbles), `PlayerVolume` (leveling × fine volume × sleep fade),
  `QueueKeeper` (saves the queue), `PlayerLog`, `Preloader`, `EqEngine`. The session
  exposes `SessionPlayer` (a ForwardingPlayer): it falls back to the library length when a
  stream doesn't report one, and drives a DLNA device while casting. Service code that needs
  "is it playing / where is it" reads `sessionPlayer`, not the ExoPlayer.
- **Item resolution:** the app and Auto send `MediaItem`s with only a media id (the song id).
  `SongSources.resolve()` gives each its URI, in this order: a phone copy of a server song
  (`Dedup.phoneCopy`), a finished download, the stream (with a stable custom cache key), or the
  MediaStore URI.
- **Song ids:** phone songs use their positive MediaStore id. Server songs use **negative**
  FNV-1a hashes of their server id (`RemoteLibrary.isRemote(id) = id < 0`).
- **Library loading:** `MusicRepository.library` (MediaStore, skipping the downloads folder, plus
  `RemoteLibrary.songs`, the cached server library), then
  `Dedup.merge` hides server songs that are also on the phone, then `Sorting` builds albums and artists.
- **Navigation:** bottom tabs **Library, Stats, Server, Settings** and a **Search** button
  (`ui/AppShell.kt`; Search opens the Library's `search` route).
  Tabs keep their state via `rememberSaveableStateHolder`; tapping the current tab again returns
  to its root. Every tab with pages uses the same `PageStack` / `Pages` (`ui/parts/PageStack.kt`: a stack of text
  routes, slide transitions, Back). The Library's routes (`LibraryTab.kt`): `songs`, `artists`, `albums`, `playlists`,
  `search`, `favorites`, `linked`, `missing`, `duplicates`, `suggest/all|album:<id>`,
  `smart/most|recent|never|added`, `artist/<name>`, `album/<id>`, `playlist/<id>`, `downloaded/…`. A page gets a
  `LibraryPage` (the view model, the player, `open`, `back`, the menus' actions).
  Now Playing is a full-screen overlay sliding up from the mini player.
- **App icon** (all three apps): drawn by `tools/dev/app-icon.py`, which writes every icon file. Change it there, not in the files.
- **Checking it here:** `tools/dev/phone-tour.py run OUT` draws ~110 pictures of every screen in the cloud container
  (Robolectric, no phone needed; the stops are in `app/src/test/…/PhoneTour.kt`), `compare OUT1 OUT2` lists what
  differs between two builds.

### Source map (`app/src/main/java/com/linkedplayer/app/`)

Packages by job since 3.0.9. `library`, `player`, `server`, `stats` and `watch` don't use the screens;
`state` joins them for the screens in `ui`.

| Where | What's in it |
|---|---|
| *(root)* | What Android starts by name (**their package can't change**: the manifest, widgets on Home Screens and the watch know them): `MainActivity`, `LinkedApp`, `PlaybackService`, `NowPlayingWidget`, `ArtProvider`, `WearBridge`; and `CrashLog`, `FrameLog` (slow frames, in the debug log) |
| `state/` | `AppViewModel` and its parts (above), `Radio` (Start radio), `Suggestions` (looks up Suggest Info) |
| `library/` | `Models` (`Song`, `Playlist`, `LinkGroup`, `MusicRepository`, `LibraryStore`), `LibraryDb` (Room, and `LibraryData`: the one copy in memory, written in the background; the old JSON format for backups), `Sorting`, `Search`, `Metadata` (missing info, where a song is), `Dedup` (hides server copies of phone songs), `BetterCopy`, `LinkedShuffle`, `LinkedMove`, `HandRemovals` (what was taken out by hand, for sync), `TagWriter` (jaudiotagger), `TagSuggest`, `MusicBrainz`, `AudioInfo` (what a file is, for the badge), `ArtLoader`, `ArtColors`, `PlaylistArt`, `Backup` |
| `player/` | The service's parts (above), `SongSources`, `StreamCache` (song cache, load control, load ahead), `SavedQueue`, `QueueShuffle` (+ `QueueOrder`, tested), `HandQueue` (the Queue's mark, `QueueOrderKeeper`), `AutoLibrary` (what Android Auto, voice and the watch browse), `Cast` + `SessionPlayer` + `Dlna` + `LanServer` (DLNA devices), `Equalizer` (`EqSettings`, `EqEngine`), `Peq` (PEQdB / AutoEq import), `Loudness` (EBU R128), `FineVolume`, `SleepTimer`, `Loop`, `OutputDevice`, `PlaybackHealth` (glitch counts for the quality dialog) |
| `server/` | `Subsonic` (the requests), `RemoteLibrary` (the server's songs on this phone, stream links, `StreamQuality`), `ServerSync` + `SyncIds` + `SyncArt` + `Packed`, `Downloads`, `DownloadNames`, `Offline` |
| `stats/` | `PlayStats` (counts, and `PlayLog`: every play), `PlayHistory`, `CombinedStats`, `LastFm` (the requests, scrobble queue), `LastFmConfig`, `ScrobbleHistory`, `ScrobbleTiming`, `LovedMatcher` |
| `watch/` | `WatchSync` (what the watch copies, and sending it), `WatchRemote` (the watch's own playback), `WearNodes` (the one way to reach a watch) |
| `common/` | `Web` (requests, reading JSON), `Format` (times, sizes), `Saved` |
| `ui/` | `AppShell`: the theme's frame, tabs, mini player, Now Playing, messages |
| `ui/parts/` | What the screens are made of: `Theme`, `Glass` + `GlassColors` (Liquid Glass: `Modifier.glass`, `GlassPage`, `LocalBars`; pages in their cover's colors: `CoverThemed`; the numbers are tested), `PageStack`, `ListParts` (cover pages, rows, empty notes), `SongRows` (song lists, picking, dragging), `Menus` (the ⋯ menus, the same everywhere), `Dialogs` (`FormDialog`, `DoneDialog`, `FullDialog`, `ConfirmDialog`, `NameDialog`…), `Controls`, `PlayButtons`, `SettingsKit`, `Artwork`, `ArtworkUi` (choose a cover), `PlaylistArtUi`, `Quality` (badges), `GroupStrip`, `GroupColorPicker`, `AlphabetIndex`, `Motion` |
| `ui/library/` | `LibraryTab` (home, routes) and its pages: `SongPages`, `AlbumPages`, `ArtistPages`, `PlaylistPages`, `LinkedPage`, `DownloadedPages`, `AddMusic`, `MissingSongs`, `TagEditUi`, `SuggestUi`, `DownloadDialog` |
| `ui/playing/` | `MiniPlayer` (+ `PlayerUi`, what's playing as the screens see it), `NowPlaying`, `PlayerControls`, `UpNext`, `CastUi`, `WatchRemoteUi` |
| `ui/stats/` | `StatsTab`, `StatsDetail` (a period, a song, an artist, an album), `StatsParts`, `StatsCharts` |
| `ui/settings/` | `SettingsTab`, `EqualizerUi`, `HeadphoneEq`, `LastFmPage`, `ServerTab`, `ServerDialogs`, `CacheUi` |

### How the bigger ones work

- **Server sync** (`server/ServerSync.kt`): favorites (songs/albums/artists), playlists (with their links, favorite flag, image), library links and colors, the play log and History, kept the same on every device through the server. One document (`SyncEnvelope`, :shared `LibrarySync.kt`) as the description of a hidden playlist `RemoteLibrary.SYNC_PLAYLIST`, encoded `IPS1:` + base64(raw DEFLATE(JSON)), written with form POST (`RemoteLibrary.writeSyncData`) and read back to check it was kept whole; `rev`/`writer` detect two devices writing at once (retry up to 3). Three-way merge (`SyncMerge.merge(base, local, remote)`) against the last synced state (`filesDir/sync_base.json`, per server+user). Songs are named by server ids (`SyncIds`: phone songs via `Dedup.serverCopyOf`, albums via `RemoteTrack.albumServerId`, artists by `nameKey`); songs without a server copy stay local only (kept on apply). Plays from other devices go through `PlayStats.addSyncedPlays` (counts + `PlayLog`); History via `PlayHistory.replaceFromSync` (+ `clearedAt`). Playlist images as 600 px JPEG base64 (`SyncArt`, cached per image version in `filesDir/sync-art`). Until the merged result is in the library and saved, `sync_base.json` holds `SyncMerge.baseUntilApplied` (what went into the merge), so a result that's dropped or an app that's closed never looks like songs removed here. Runs while the app is open: first library load, 30 s after a change (`LibraryData.onChanged`, `PlayStats.onPlayRecorded`, `PlayHistory.onCleared`), `MainActivity.onStop`, `onStart` if >1 min, after the Server tab's Sync now; toggle + status in the Server tab (prefs `sync`).
- **Play the better copy** (`library/BetterCopy.kt`, 1.67, same as the iPhone app 1.3; Server tab switch, prefs `better_copy`, on by default): a phone song whose file is compressed (read once by `AudioInfoReader.probeFile` in `scan`, run in the background after each library load, results remembered) and whose server copy (`Dedup.serverCopyOf`) is lossless streams the server copy instead, while `RemoteLibrary.currentQuality` is Original and there's a network. `streamIdFor` is the one check: `SongSources.resolve` (stream URI + cache key of the server id), `AudioInfoReader.read` (badge describes the server copy), Now Playing's source pill (Streaming, cache ring of the server id) and DLNA's mime all use it. `Song.source()` stays Device (library filters).
- **Backup** (`library/Backup.kt`): Settings → Backup: one JSON file with the library (as the old `library` prefs entries, from `LibraryData.exportLegacy`), prefs `settings`, `plays`, `history`, `eq`, `watch`, `loudness` (typed entries), playlist images (base64) and the play log, plus `phoneSongs`/`phoneAlbums` (id → title/artist/album key) so `IdMatcher` can move phone ids to another phone's songs on restore; save/restore via the system file picker, restart after restore; weekly automatic backup into a chosen folder (SAF tree, persistable permission, file "Linked Player backup.json" replaced each time, `autoBackupIfDue` from `MainActivity`). Not included: server/Last.fm logins, downloads, caches
- **Widget** (`NowPlayingWidget.kt`): Home-screen widget (RemoteViews; `res/layout/widget_now_playing.xml`, `res/xml/widget_now_playing_info.xml`): cover, title, artist, previous/play-pause/next as media-button broadcasts to Media3's `MediaButtonReceiver` (so it resumes the saved queue even when the app is closed), Shuffle favorites opens `MainActivity` with `ACTION_SHUFFLE_FAVORITES`. `PlaybackService` calls `update` on song/play-state changes (prefs `widget` keep the last state); `refresh` redraws (accent change)
- **The Stats tab** (`ui/stats/`, 2.1; `StatsTab`, its own page stack: `period/<from>/<to>/<label>`, `entity/<Song|Artist|Album>/<key>`): Month / Year / All Time, Linked Player or Everything (with Last.fm); a recap card (plays, time, top artist and song), a bar chart you drag across (`PlaysChart`, Canvas; tap a bar for that day/week/month's top lists), top songs/artists/albums each opening a page (plays over time, first/last play, Linked vs elsewhere ring, its top songs/albums), Listening Habits (weekday × hour heat map, busiest day, streaks), New to You (artists first heard in the period), One Year Ago Today, Recent Plays, and the Last.fm import. Numbers from `StatsEngine` (pure, tested in `StatsEngineTest`; the iPhone's `StatsEngine.swift` is the same) over `CombinedStats.Play`s (app plays from `PlayLog`, `filesDir/playlog.csv`, written by `PlayStats.recordPlay` from the phone and watch; joined with the Last.fm history for Everything)
- **Combined stats with Last.fm** (`stats/`, 1.64): `ScrobbleHistory` imports the whole Last.fm history (`LastFm.scrobblesSince`, `user.getrecenttracks` 200 a page with `from`, incremental after the first; `filesDir/lastfm_scrobbles.tsv`, prefs `lastfm_history`; reset when the Last.fm user changes; `vm.lastFm.updateHistory()`). `CombinedStats.join` marks a scrobble as from Linked Player when a `PlayLog` play started within 5 s (the app scrobbles with the play's start time; one play claims one scrobble) and adds app plays never scrobbled; `compute` gives plays, % in Linked Player, artists, top songs/artists/albums by name (with app counts and the matched library song via `LovedMatcher`), recent plays. Listening Stats has a Linked Player / Everything switch when signed in (tested in `CombinedStatsTest`). **Built for huge histories (1.66, after a freeze):** the import fetches 4 pages at a time with a fixed `to`, retrying Last.fm's rate-limit errors; `read` streams the file and shares repeated strings; `join` normalizes each name once (cached) and stores the keys on each `Play`; `compute` binary-searches the period start and counts in one pass; and `StatsTab` does all of it in `produceState` on background dispatchers (never in composition). The iPhone's `StatsView` does the same. **Shared through the server (1.68):** the history is imported from Last.fm once for all devices: `HistoryShare` (:core) cuts it into parts of 25,000 (oldest first), each packed `IPH1:` + base64(DEFLATE(JSON)) (`ServerSync.pack`) as the description of a hidden playlist "Linked Player Last.fm history (part N)" (`RemoteLibrary.playlistsNamed` / `playlistComment` / `writePlaylistComment`). `updateHistory` first takes the parts from the server when this device has none (`fetchFromServer`, same Last.fm user only), then asks Last.fm only for newer scrobbles, then uploads the parts it has more of than it last uploaded (`shareToServer`, prefs `lastfm_history/shared`). Same on the iPhone (`LastFmClient.fetchSharedHistory` / `shareHistory`).

Shared code: `:core` (`core/src/commonMain/kotlin/com/linkedplayer/shared/`, also used by the
iPhone and ported to Rust in `desktop-rs/src/core/`) has `LibrarySync.kt` (the server sync format
`SyncData`/`SyncEnvelope` with kotlinx.serialization, `SyncJson`, and the three-way `SyncMerge`;
tested in `LibrarySyncTest`), `LinkedShuffleCore.kt` (`linkedShuffle` for any kind of song,
`nameKey`, `songCount`, `playCount`, `countsAsPlay`), `LinkedStart.kt`, `ScrobbleRules.kt`,
`CoverColors.kt` (album pages in their cover's colors, phones only), and more. The Android library `:shared` (`shared/src/main/java/com/linkedplayer/shared/`) has
`WearProtocol.kt` (`WearPaths` = every Data Layer path, `Framing` = the 64 KB block channel
format), `SwitchingDataSource.kt` (cache for http(s), plain source for local files).

## The iPhone app (`ios/`)

SwiftUI, iOS 26, Swift 5 language mode; the Xcode project is made by XcodeGen from `ios/project.yml` (every file under
`ios/LinkedPlayer` belongs to the app). What it does differently from Android, and why: `PLATFORM_DIFFERENCES.md`.

- **`AppModel`** (`AppModel.shared`) is the app's data in its parts, each a class of its own: `settings`, `library`
  (the songs, joined and sorted off the main thread by `Shelves`), `lists` (`UserLists`: favorites, playlists, links,
  plays, History, with Undo), `server` (`ServerLink`). Making it must not reach `AppModel.shared` or `Player.shared`.
- **`Player`** (`Player.shared`) plays the queue on Apple's AVQueuePlayer. The queue itself is plain data (`PlayQueue`,
  tested by itself). `PlayerWatch` is what happens when music doesn't go as it should.
- **Server songs** never reach Apple's player as an address: `StreamCache` (what comes in, one at a time) →
  `SongDownload` (one song over a connection that may break) → `SongLoader` (hands the player the bytes).
- **Sync:** `SyncEngine` (when, and in what order) works on a `SyncedLibrary` (this iPhone's data under the shared song
  names, for ONE sync) and `SyncDocument` (the shared text), and merges with :core's `SyncMerge`.
- **Shared rules** come from `:core` as the framework `LinkedCore` (a Kotlin `object X` is `X.shared` in Swift).

| Where (`ios/LinkedPlayer/`) | What's in it |
|---|---|
| `App.swift` | The app and its tabs |
| `Core/` | `AppModel`, `Settings`, `UIState` (what's open), `Files` (saving, in the background), `Text` (sorting, matching, `SearchText`), `ArtworkLoader`, `Network`, `DebugLog`, `CrashLog`, `Haptics`, `AppVersion` |
| `Library/` | `Models`, `Library`, `Shelves`, `Sorting`, `DeviceLibrary` (the iPhone's own music), `UserLists`, `Playlists`, `Links` |
| `Server/` | `Subsonic` (the server's API), `ServerLink`, `HiddenPlaylists` (where shared data is kept), `SyncEngine`, `SyncDocument`, `SyncedLibrary` |
| `Stats/` | `LastFm`, `LastFmHistory`, `StatsData` (the joined plays), `StatsEngine` (the numbers) |
| `Playback/` | `Player`, `PlayQueue`, `SongItem` (which copy of a song plays), `PlayTracker` (what counts as heard), `PlayerWatch`, `LockScreen`, `Radio`, `StreamCache`, `SongDownload`, `SongLoader`, `StayAwake` |
| `Views/` | A folder per part of the app (`Library`, `Playing`, `Server`, `Settings`, `Stats`), a file per screen; what they share is in `Parts/` (`Menus`, `SongRow`, `PlayButtons`, `SelectionBar`, `Letters`, `FormParts`, `CoverPage` and `PageColors` for pages in a cover's colors…) |

- **Files** in Application Support/LinkedPlayer: `library.json` (`LibraryState`), `server_library.json`,
  `sync_base.json`, `queue.json`, `scrobble_queue.json`, `lastfm_history.json`, `debug.log`; settings in UserDefaults.
- **Checking it:** it compiles only on GitHub's Mac. In the cloud container, `tools/dev/check.sh iphone` finds typing
  mistakes and tests `SongDownload` (keep that file free of Apple-only things). On the Mac: `ios/LinkedPlayerTests` plays
  songs from a server that fails on purpose (its `play` input for only that, N
  times) and prints what the app was doing whenever it didn't react for a while (`MainWatch`);
  `tools/dev/iphone-tour.py run OUT` takes a picture of every screen there, `compare OUT1 OUT2` lists what differs
  between two builds (the stops are in `ios/LinkedPlayerTour/Tour.swift`).

## Features (current)

**Library**
- Library home: Playlists, Artists, Albums, Songs, Linked, Missing Info; search bar (Genres were
  removed in 2.1, as was the Listening Stats row: it's the Stats tab);
  "Recently added" carousel; + button for a new playlist.
- Sort & filter button (top right) on Songs/Albums/Artists: sort (Songs: Title, Artist with
  albums in order, Recently added; Albums: Year newest/oldest, Artist, Recently added); show All
  or Favorites; filter by one artist; "Where": everything / saved on this phone / streaming only.
- Apple-style **A–Z index bar** on Songs (title/artist sorts), Albums (artist sort), Artists.
- Favorites for songs, albums and artists (stars). Smart playlists: Most Played, Recently
  Played, Never Played, Recently Added.
- Playlists: create, delete, drag to reorder (linked songs move as one block, `LinkedMove`),
  **Add Music** row at the bottom (Apple-style "Add to" sheet: ✕ / ✓ round buttons, search with a
  background index and debounce, Library pages Artists/Albums/Songs/Playlists/Favorites/Downloaded/
  Recently Added, Add all on albums/playlists/artists), per-playlist links.
  Edit dialog (⋮ menu or tap the image): name, description, custom image (`PlaylistArt`, JPEG in
  `filesDir/playlist-art/<id>.jpg`, `artVersion` busts caches). Favorite playlists (star) sort
  first. Song count and total length sit at the bottom of the playlist.
- **Downloaded** (Library home, shown when a server is connected; routes `downloaded`,
  `downloaded/artists|albums|songs`): Apple-style page with Artists/Albums/Songs rows and a
  "Recently Downloaded" album grid (ordered by DownloadManager id, `Downloads.orderOf`). Only
  server downloads count; phone songs are always on the phone.
- Full search across artists, albums, songs and playlists.
- **Letter headers** (A, B, C…, sticky) on Songs (title/artist sorts), Artists and Albums (artist
  sort; years for the year sorts): `letterSections` / `headerPositions` / `LetterHeader` in
  `AlphabetIndex.kt`; the A–Z bar jumps to the headers.
- **Artist page:** a big round picture with the name centered, album/song counts, Play/Shuffle,
  then the albums as large covers (newest first); no song list. On an album page, a track's artist
  only shows when it differs from the album's.
- **Favorite Songs is a playlist** (top of Playlists, `FavoritesPage`, iPhone
  `FavoritesDetailView`): the star on any song feeds it, it can't be deleted, drag to reorder
  (`vm.moveFavorite`), Add Music favorites songs (`AddMusicDialog` takes any list), links made
  there are library-wide.
- Song rows: thin colored bar for linked groups (continuous across the group), playing bars,
  favorite star, download/cloud marks, orange mark for missing title/artist/album.
- **Menus are the same everywhere:** a song's ⋯ (`songActions`) always has Play next, Add to queue,
  Add to playlist… (Add to another playlist… inside a playlist), Favorite, Go to album (not on its
  album page), Go to artist, Edit info, download actions, then page extras. List ⋯ menus
  (`listQueueActions`) have Play next, Add to queue, Add to playlist…, downloads. Selecting songs
  (long-press) on Songs and in playlists shows a ⋯ (`selectionActions`): Link, Play next, Add to
  queue, Add to playlist…, Favorite (+ Remove from playlist). One shared picker:
  `LibraryNav.addToPlaylist(songs, except)`. Counts use `songCount(n)` ("1 song"/"2 songs").
- Albums and playlists both end with "N songs, M minutes" (`playlistLengthText`).

**Linked songs**
- Link songs library-wide (Songs page selection → Link) or only inside one playlist.
- Group colors come from album art (toggle) or a custom color per group.
- Shuffle and Smart shuffle keep groups together and in order; Library → Linked manages groups.

**Playback / Now Playing**
- Media3 ExoPlayer, gapless, background playback, notification + lock screen. `WAKE_MODE_NETWORK`
  (CPU + Wi-Fi locks while playing) so streaming with the screen off isn't throttled.
- Now Playing: artwork shrinks when paused; title/artist; favorite star; ⋮ menu (Up Next,
  Equalizer, Sleep timer, A–B loop) with a red dot when any is active; flat, handle-free
  progress and volume bars that thicken while dragging; compact quality badge (format e.g.
  "FLAC · 24/96", color = quality tier, tap for details) and a same-height source pill (phone /
  downloaded / streaming); transport controls; queue button bottom right. For streamed songs the
  progress bar shows how far ahead the player has loaded (lighter part, `bufferedPosition`) and the
  pill shows how much of the song is loaded into the stream cache (`StreamCache.cachedFraction`)
  as a small ring beside an outlined cloud. Check marks and the word "downloaded" are kept for
  real downloads only: the Downloaded pill is the only filled one.
- Gestures: drag down to close (follows finger, springs back), swipe up for Up Next, swipe down
  to leave it; mini player swipes up to open.
- Up Next (2.1, like Apple Music): opens in place of the cover, with the playing song (small cover,
  title, star, ⋮) at the very top; then wide Shuffle (tap; hold for Smart shuffle / off; the rest
  of the playing song's linked group stays right after it, and the queue's playlist links count via
  `QueueShuffle.playlistId`, set with `fromPlaylist` after `playList`) and Repeat (off/all/one)
  buttons, then (drag, remove) the **Queue** (songs added with Play next / Add to queue, with Clear) and "Continue
  Playing · From <playlist>" with Save as playlist. Both are one list in the player: the Queue's songs carry a mark
  (`MediaItem.byHand`, `Queued.by_hand`, `PlayQueue.byHand`; saved with the queue), and `HandQueue` in :core says where
  they go: after the playing song and the rest of its linked group ("Linked Songs"). `QueueOrderKeeper` keeps them there on
  Android, also when Auto or headphones skip. **History** sits above that (scroll up; last 500 songs played ≥10 s, tap to replay,
  Clear). Letting go between History and the queue snaps back to the queue (2.2, both apps:
  `snapshotFlow { isScrollInProgress }` on Android, `onScrollPhaseChange` on the iPhone, tried by the `up-next…` stops of `iphone-tour.py`). The ⋮ menu no longer has Up Next. The volume bar is thinner and dimmer than progress.
- Smooth volume (continuous slider), ReplayGain or scanned volume leveling (by song/album),
  10/15-band EQ with presets and PEQdB/AutoEq import, sleep timer (minutes or end of song, with
  fade), A–B loop.
- **Resume where you left off:** the queue, song, position, repeat and shuffle state are saved
  (each song change, pause, every 5 s) and restored paused when the player starts; Media3
  playback resumption + `MediaButtonReceiver` let headset/car play buttons resume it.

**Play on DLNA devices** (e.g. the owner's HiBy R1)
- Cast button in the middle of Now Playing's bottom row → "Play on" dialog (This phone + players
  found on the Wi-Fi via SSDP; sockets are bound to the Wi-Fi network so Tailscale doesn't eat them).
- `SessionPlayer` wraps ExoPlayer for the session. While casting, ExoPlayer is stopped but keeps
  the queue; play/pause/seek/volume go to the device (AVTransport/RenderingControl SOAP), position
  comes from polling it every second, and when a song ends there the next queue item is sent, so
  linked groups, shuffle, Up Next, scrobbling, history, notification, Auto and the watch keep working.
  Volume slider, hardware volume keys (remote `DeviceInfo`) and the watch crown control the device.
- `LanServer` serves `/song/<id>.<ext>` (with Range) and `/art/<id>.jpg` behind a random key;
  phone songs/downloads are read locally, server songs are proxied from Navidrome (the device
  isn't on Tailscale). No gapless yet (no SetNextAVTransportURI); EQ/leveling don't apply.

**Music on the phone**
- Tag editor (song and album) writing into the files; artwork from photos or an online search.
- Missing Info page with per-field filters (incl. artwork) and **Suggest Info**: suggestions from
  the rest of the album, from file/folder names, and from MusicBrainz (with Cover Art Archive
  covers), each with a checkbox; nothing is written until Save.
- Loudness scan for songs without ReplayGain.

**Server (Navidrome / Subsonic)**
- Connect with address, username, password (password never stored; token + salt kept).
- Library sync (search3 full sync with getAlbumList2/getAlbum fallback); "Sync now".
- Streaming quality per network (Wi-Fi / mobile): Original or 320/192/128 kbps MP3
  (`estimateContentLength=true` on converted streams); deep buffering, load-ahead preloading,
  on-phone stream cache with size limit. **Load whole songs** (Server tab, on by default,
  `RemoteLibrary.wholeSong`): `StreamCache.loadControl(true)` keeps loading up to 30 min ahead,
  capped by the 96 MB memory target, instead of 5 min ahead with a 1 min refill point; applies at
  the next app start. (A separate CacheWriter for the playing song was rejected: the player's
  open data source holds the cache lock, so both would download it.)
- Downloads to `Music/Linked Player/` via DownloadManager: file names from a tag template
  (`{albumartist}/{album}/[{disc}-]{track} {title}`, presets, `[ ]` optional parts); quality
  choice per download (Original or MP3, with sizes) or a saved default; album download button
  beside Play/Shuffle with progress ring; remove downloads.
- Song cache (Server tab): size 500 MB–5 GB (LRU eviction, so a full cache never blocks streaming;
  size applies on next launch), **Songs in the cache** page (`CacheUi.kt`, `StreamCache.entries`:
  per song size, qualities, % saved, last played first; remove one or Clear all), Clear cache.
- Server copies of phone songs are hidden (toggle in Server tab); playback prefers a phone copy,
  then a download, then streaming, except **Play the better copy** (`BetterCopy.kt`): a compressed
  phone file whose server copy is lossless streams the server copy at Original quality.

**Last.fm**
- "Sign in with Last.fm" (desktop token flow in a Chrome custom tab, polls `auth.getSession`,
  returns to the app by itself); username/password fallback.
- Scrobbling with offline queue (half the song or 4 minutes; >30 s), now playing, Send now.
- Love favorites on Last.fm (toggle), sync loved tracks ↔ favorites, import play counts.

**Android Auto**
- Tabs Playlists (Favorite Songs, Recently Added, user playlists), Albums (grid), Artists,
  Songs. Picking a song plays its whole list from there; every list has a linked-aware Shuffle
  item; search and voice ("play X on Linked Player"). Art via `ArtProvider`.
- Sideloaded apps need Android Auto developer settings → Unknown sources.
- Connecting (`SessionCallback.onGetLibraryRoot`) must be answered at once, never from a background thread (see the
  gotcha in CLAUDE.md). `phone-tour.py run OUT --only Auto` connects like a car does.

**The watch, seen from the phone** (the Wear OS app's own code was deleted in Dec 2026: it's in git up to
release build-131, and its last APK is in build-85. The phone still speaks to a watch that has it.)
- **Sync protocol** (the watch pulls, Data Layer `ChannelClient`): `/linked/watch/manifest` → JSON
  `{songs:[{id,t,a,al,aa,aid,d,n,x}], playlists:[{id,name,songs,groups}], favorites,
  favoriteAlbums, groups, smartShuffle}`; `/linked/watch/file/<songId>` → the file (server songs as
  MP3 320, phone songs as they are). Both framed as [int length ≤ 64 KB][bytes]… then 0 (complete) or
  -1 + writeUTF(reason) (failed). The phone ends a transfer by closing its output stream, never the
  channel (that can drop data in flight). Settings → Watch shows the phone's last sync note
  (`WatchSync.lastEvent`). Covers via `/linked/art`. Phone → watch `/linked-watch/sync` asks it to sync.
- **Streaming on the watch** (needs Tailscale Funnel): Settings → Watch has "Server address for the
  watch" (`WatchSync.watchServerUrl`, default = the phone's address if it's an https …ts.net one). The
  manifest then adds `server {url,u,t,s}` (the phone's Subsonic token), `catalog` (every other server
  song, with `sid`/`ca`), all playlists (`synced` flag), all favorites, and `cacheMb` (its stream cache's
  size; `/linked-watch/clearcache` empties it).
- **Favorites and plays from the watch** arrive as `/linked/watchfav` `[{id,on}]` and
  `/linked/watchplays` `[{id,t,a,al,d,ts}]` in batches of 150; the phone (`WearBridge`) saves favorites +
  Last.fm love, records play counts, History and scrobbles with the original start time. The watch keeps
  them until the phone answers "ok".
- **The phone controls the watch**: the watch pushes its state (message `/linked/watchstate` JSON
  `{has,id,t,a,playing,pos,dur,at,fav,index,queue:[ids from the playing song]}`; `has:false` when its
  player stops). `WatchRemote` (via `WearBridge.onMessageReceived`) shows a "Playing on your watch" bar
  above the mini player (`WatchBar`, while playing or paused <15 min) and a sheet (`WatchRemoteSheet`).
  Controls are requests `/linked-watch/state` and `/linked-watch/control`
  (`toggle|next|prev|fav|jump:<n after current>`), answered with the new state.

**Settings tab**: Appearance (Light/Dark/Match phone; **accent color**: `AccentChoice` Red,
Pink, Orange, Green, Teal, Blue, Indigo, Purple = the default and the app icon's, #AF52DE; `Accent` object, prefs
`settings/accent`, loaded in `MainActivity` before `setContent`; use `AccentColor` /
`MaterialTheme.colorScheme.primary`, never a hard-coded red), Sound (Equalizer, volume leveling, loudness
scan), Library (default sorts, album-art group colors, missing-info marks, rescan), About.

**Backup** (Settings → Backup): Save a backup… / Restore from a backup… (asks first, then
restarts the app); "Back up automatically" into a folder you pick, weekly. Phone songs are kept
by MediaStore id, so links/favorites for phone songs only restore onto the same phone install's
library (server songs use stable ids and restore anywhere).

**Song radio**: "Start radio" in song ⋯ menus, list ⋯ menus (from a random song) and Now
Playing's ⋮. Server songs (or phone songs with a server copy) use Subsonic `getSimilarSongs`
(`RemoteLibrary.similarSongs`); when fewer than 5 come back it falls back to same artist/genre
from the library (`localRadio`). Linked groups are added whole and in order.

**Listening Stats** (the Stats tab) and **Save Up Next as a playlist** (button
in Up Next's header: the playing song and everything after it become a new playlist).

**Home-screen widget** (see the source map).

**Other**: crash reports saved and shown on next launch with Copy; tabs and pages animate;
haptics throughout.

## Data stored on the phone

Database `library.db` (Room, `LibraryDb.kt`): link groups with colors (library-wide and per
playlist), favorite songs (ordered), favorite albums/artists, playlists with their songs. It
replaced the `library` prefs file in 1.61 (moved over automatically on first start).
SharedPreferences files: `settings` (all toggles/sorts/qualities, `downloadQuality`,
`hideStreamingCopies`, `smartShuffle`, `loveOnLastFm`, `songSort`, `albumSort`, …),
`lastfm` (session key, user, scrobble queue), `downloads` (song id → DownloadManager id,
`nameTemplate`), `history`, `saved_queue`, `server` (address, user, token/salt, library cache),
`loudness`, `plays` (play counts), `eq`, `watch` (what the watch copies, its server address and
cache size, last sync note), `backup` (auto-backup folder and last backup time), `widget` (last
song/state shown on the widget), `sync` (server sync on/off, last synced, last error, device id,
which server the base belongs to). Files: `filesDir/playlog.csv` (every counted play, for Listening
Stats), `filesDir/playlist-art/<id>.jpg`, `filesDir/sync_base.json` (state after the last server
sync), `filesDir/sync-art/` (playlist images as sent to the server). Caches: stream cache, `covers`, `auto-art`, `tag-edit`.

On the watch: prefs `outbox` (favorites/plays waiting for the phone), `library.json`, `files/music`,
`files/art`, `files/stream-cache`.

## Protocols and formats worth knowing

- **Android Auto / watch browse ids** (`AutoLibrary`): `root`, `tab:playlists|albums|artists|songs`,
  `album:<id>`, `artist:<name>`, `playlist:<id>`, `smart:fav|recent`; playable
  `play:<context>|<songId>` (plays the context list from that song) and `shuffle:<context>`.
  `SessionCallback` expands these.
- **Watch ↔ phone** (`WearBridge`, Data Layer `MessageClient.sendRequest`, paths `/linked/…`):
  `browse` (JSON `{id, offset}` → `{items, total}`, 60 per page because messages are ~100 KB max),
  `play` (item id), `control` (`toggle|next|prev|fav|volup|voldown`), `state`, `art` (song id →
  JPEG), `watchfav`, `watchplays` (see the Wear OS app section). Phone side is declared with the `REQUEST_RECEIVED` intent filter.
  **All paths are constants in `WearPaths` (`:shared`)**: use them, never string literals, on both
  sides. The phone's manifest intent filters must list the same paths.

## Debug log (Android 2.10 / watch 2.2 / iPhone 2.5 / Windows 1.4)

Every app keeps a debug log the owner can paste when something goes wrong (ask for it!): Settings →
About → **Copy debug log** (iPhone: Settings → Debug Log; Windows: the Debug Log card). One line
per event, `yyyy-MM-dd HH:mm:ss L area: message` (L = I/W/E; areas player, sync, server, lastfm,
watch, network, cast, crash, app, library, download), a week / 5,000 lines kept. Since Android 2.11 /
iPhone 2.8 / Windows 1.5 / watch 2.3 it also records info lines: startup settings, library load counts and
times, server library and sync durations, each song's start time ("Playing … started in N ms"), waits for
data ("Waited N s"), link/unlink/playlist changes, scrobbles sent, downloads, network type, app open/background. Text and redaction (server hosts, Subsonic
`u/t/s/p` and other secret query parameters, IPs, e-mails) are shared: `DebugText` in :core (tested
in `DebugTextTest`). Files: phone and watch `filesDir/debug.log` (`DebugLog` in :shared, started by
`LinkedApp` / `WatchApp`); iPhone `Application Support/LinkedPlayer/debug.log` (`Core/DebugLog.swift`);
Windows `%APPDATA%\Linked Player\debug.log` (`DebugLog.kt`). The phone's copy also asks the watch for
its log (`WearPaths.WATCH_GET_LOG`, answered by `WatchListener`, newest 90 KB). When adding code
that can fail in a way the owner would report, log it (`DebugLog.warn/error`) with the song title
and position where it helps.

## Dependencies

All versions are in `gradle/libs.versions.toml`, which is the truth (the numbers here can be
behind; Media3 is 1.11 since Android 2.8). Compose BOM 2026.12.00 (Material3, material-icons-extended), Room 2.8.5 (with KSP), activity-compose 1.9.3, core-ktx
1.20.0, Media3 1.11 (exoplayer, session, datasource, database), Guava 33.8.0-android, palette
1.1.0, jaudiotagger 3.0.1 (tag writing; `TagOptionSingleton.setAndroid(true)` and proguard
keep/dontwarn rules), sh.calvin reorderable 3.1.0 (drag to reorder; lazy lists only), play-services-wearable
20.0.1, androidx.browser 1.10.0 (Chrome custom tab for Last.fm sign-in).
## Build, CI and testing in detail (as written before the Dec 2026 trim)

- Gradle 9.9.4 wrapper, AGP 9.5.3, Kotlin 2.5.0 (Compose compiler plugin), KSP 2.3 (Room), JDK 17,
  compileSdk 37.1 (`compileSdk { version = release(37) { minorApiLevel = 1 } }`, needed by
  Compose 1.13), targetSdk 35 (kept, so Android's runtime behaviour doesn't change). Phone
  `minSdk 26`.
- AGP 9 compiles Kotlin itself ("built-in Kotlin"): modules don't apply `kotlin-android` and there
  is no `kotlinOptions` (the JVM 17 target comes from `compileOptions`). `gradle.properties` sets
  `android.r8.strictFullModeForKeepRules=false` so R8 keeps the pre-AGP-9 keep-rule behaviour.
- Modules: `:app` (phone), `:shared` (an Android library: Wear Data Layer paths and framing, the debug
  log, `SwitchingDataSource`; it re-exports `:core` with `api`) and `:core` (Kotlin Multiplatform, pure
  Kotlin also built for iOS: linked shuffle, name keys, count wording, the play rule, the server sync
  format and merge; `core/src/commonMain/kotlin`, package `com.linkedplayer.shared`; JVM target for
  Android, iOS targets only build on a Mac, `kotlin.native.ignoreDisabledTargets=true` keeps Linux
  quiet; tests in `core/src/jvmTest`, run by CI as `:core:jvmTest`; `core/src/jvmMain` holds JVM-only
  code: `StatsEngine` + `StatsPlay`). The **iPhone app** lives in `ios/` (SwiftUI; see
  "The iPhone app"). A dependency whose types appear in a shared class's signature must be
  `api(...)`, not `implementation(...)` (media3-common was missing once and broke the build).
- Release builds are minified (R8) and resource-shrunk; the phone APK is about 3 MB.
- **Signing:** both modules sign release *and* debug with the committed `app/debug.keystore`
  (password `android`, alias `androiddebugkey`). This is deliberate: updates install over each
  other, and Wear OS Data Layer only lets the phone and watch apps talk when the package id and
  signing key match. Don't change the key.
- **Versions of libraries and plugins** are all in `gradle/libs.versions.toml` (the version
  catalog; modules use `libs.…` and `alias(libs.plugins.…)`). Add new dependencies there.
- **CI:** `.github/workflows/build-apk.yml` builds a branch when it's started by hand (the release skill has the commands), and Dependabot's pull requests. It publishes nothing. **Only the apps that changed since the last release
  are built:** `tools/release/changed-apps.sh` has the rules. `build` (Linux: unit tests of `:shared`, `:core` and `:app`,
  then the release APK), `ios` (macos-26: the `:core` iOS framework, XcodeGen, `xcodebuild`, an unsigned
  `LinkedPlayer.ipa`; fails unless the log says BUILD SUCCEEDED, printing its `error:` lines), `windows-rs`, `lint` and
  `smoke`. Each app's files are kept for 90 days, with a `version.txt` beside them. The repository was made public
  (Nov 2026) so Actions minutes are free; the Mac build used to use up the private allowance (macOS minutes count
  about 10×).
- **Releases** (since Dec 2026 a step of their own): `.github/workflows/release.yml` runs `tools/release/publish.sh` when
  `released.txt` goes up on `main`. It takes the newest passed build with the same apps and that version, takes the apps
  that didn't change over from the last release (their version and build number come from its "Latest versions" table),
  and tags it `build-<that build's number>`, the number inside the apps. It never builds. Up to 3.0.11, every push to
  `main` that changed an app published a release.
- The Windows job runs its tests in the dev profile (the release profile's LTO made them ~3 min). It uses
  `gradle/actions/setup-gradle@v6`, whose caching is a proprietary component; the owner accepted
  Gradle's terms of use for it (Nov 2026). Commit
  subjects are the "What's new" the owner reads: keep them plain.
  - Release notes start with a **"Latest versions"** table (each app's version and the build it
    was made in, read with `git show <tag>:<file>` from the build each file came from), so the owner
    can check every device's About screen against it.
  - `lint`: Android lint for all modules as a report (`abortOnError = false`); download the
    `lint-reports` artifact from the run page.
  - `smoke`: builds the debug app, starts it on an API 34 emulator
    (`reactivecircus/android-emulator-runner`), taps around with `monkey` (fixed seed) and fails if
    the app crashed or isn't running (`.github/scripts/smoke-test.sh`; screenshots + logcat in the
    `smoke-test` artifact). It runs beside the release, not in front of it: a red smoke job means
    "look before installing".
- **Dependabot** (`.github/dependabot.yml`): weekly Gradle updates (androidx and Kotlin/KSP
  grouped) and monthly Actions updates, as pull requests that CI builds and tests. Its first run
  (1.61) opened ten; all were taken in 1.62 (the androidx and Kotlin groups needed AGP 9 and
  compileSdk 37.1, done on a branch and merged together). Pull requests that edit neighbouring
  lines conflict once one is merged; fold those into one commit instead of waiting for rebases. CI artifacts
  (lint report, smoke screenshots) can't be downloaded from the cloud container (blob storage
  host is blocked); read the job logs instead.
- **Version:** `versionCode` is the GitHub Actions run number (`GITHUB_RUN_NUMBER`, so it always
  goes up and equals the `build-N` tag; local builds get 1). **Since 3.0.0 (Dec 2026) all three
  apps share one version number** `x.y.z`. Each build puts the last released one plus 1 into the apps' files
  (`tools/release/next-version.sh --set`), which only hold a stand-in, 0.0.0. An app that didn't change in a release
  keeps the version it had. About shows "Version 3.0.0 (build N)". Before 3.0.0: Android 1.x–2.23, iPhone 1.0–2.21, Windows (Rust) 2.0–2.5.2.
- **Secrets:** Last.fm API key/secret come from GitHub secrets `LASTFM_API_KEY` /
  `LASTFM_API_SECRET` (or `local.properties` locally) into `BuildConfig`. Never commit them.
- **Commit messages:** a short summary line, a body explaining what changed and why, then the trailers the session gives.
  (Use whatever attribution your current session specifies, if it differs.)
- The latest release: `gh api repos/meeee-p/linked-player/releases/latest -q .html_url`. The release skill has the other commands.

### Testing reality

There has been no device or emulator in the loop. Changes are checked three ways:

0. **`tools/dev/check.sh`** runs the checks that work here (`:core` tests, `cargo test`, the Android
   syntax pass, Music Tools' tests, and with a Swift compiler the iPhone's syntax pass and download tests)
   side by side in about 30 s, downloading the compiler jars from Maven Central into
   `~/.cache/linked-player-check` the first time. Run it before every push.
1. **Syntax pass** in the cloud container: Gradle's bundled `kotlin-compiler-embeddable`
   (`/opt/gradle-8.14.3/lib`) run on each module's sources with `-no-stdlib`, keeping only
   syntax errors (`expecting…`, `unexpected…`); unresolved references are expected there because
   the Android SDK isn't available. Google Maven (dl.google.com) is blocked from the container, so
   Gradle itself can't build locally.
2. **Unit tests** (JUnit 4.13.2), run by CI before every release:
   `app/src/test/.../CoreLogicTest.kt` (linked shuffle, sorting/name keys, download names,
   file-name tag parsing, volume math, …), `app/src/test/.../LibraryLogicTest.kt` (Up Next
   shuffle `QueueOrder`, `Dedup.merge`, backup id matching `IdMatcher`, the pre-1.61 library
   JSON),
   `shared/src/test/.../SharedTest.kt` (shuffle keeps groups whole and in order, framing round
   trip + failure, count wording, the play rule). `unitTests.isReturnDefaultValues = true` lets
   code that touches `android.*` stubs load; the app's tests use the real `org.json` (a
   test dependency) because Android's is only a stub off the device. Pure tests can also be run in the container: download
   junit + hamcrest from Maven Central (reachable), compile the shared sources and the test with
   the embeddable compiler (`-cp kotlin-stdlib:junit.jar`), and run `org.junit.runner.JUnitCore`.
3. **The CI build** (compile errors are in the job's log, grep for `e: `).

Real behaviour is confirmed by the owner on their phone and watch. When adding pure logic, put
it somewhere testable (`:shared` or a plain object) and add a test.
