# Rust port of the Windows app: problems and decisions

A running log of the port of the Windows app (Kotlin + Compose, deleted from the repo in 3.0.7) to Rust (`desktop-rs/`).
Newest entries at the bottom of each section. Every split decision is written down here with the
reason, so it can be revisited.

## Goals (from the owner, Dec 2026)

- Lower RAM and CPU use; the app should feel as snappy as possible.
- Everything the Kotlin app does, released in passes.
- Asked before starting, and answered:
  - **UI toolkit: Slint.** Declarative native UI, redraws only what changed, small memory use.
  - **Rollout: side by side.** A separate "Linked Player (Rust preview)" installer next to the
    current one, sharing the same data folder (`%APPDATA%\Linked Player`). Once it's good, it takes
    over the real installer and the Kotlin app is removed.
  - **Scope: everything, in passes.** Anything still missing is listed under "Not ported yet".
  - **Testing: the owner's PC (meepbox).** A Claude Code session there builds, runs and measures
    (cloud sessions couldn't use the shared folder: "not available" from that computer).

## Decisions

1. **Keep libmpv for playback.** It already does gapless, WASAPI exclusive (bit-perfect), the
   FFmpeg EQ filters and ReplayGain, and it isn't where the memory went (the JVM and Skia were).
   Loaded at run time with `libloading` from `libmpv-2.dll` next to the exe, so a missing DLL shows
   the same "Playback isn't available" note instead of failing to start.
2. **Same data files, same formats.** Every file in `%APPDATA%\Linked Player` is read and written
   in the Kotlin app's JSON shapes (`settings.json`, `library.json`, `server.json`, `queue.json`, …),
   so settings, library, queue and sync state carry over both ways while both apps exist. Covers
   share `%LOCALAPPDATA%\Linked Player\covers2` (same md5 file names).
3. **The `:core` logic is ported to Rust, not called from Kotlin.** Calling Kotlin from Rust would
   mean shipping a JVM again. The sync format and merge must stay compatible with the phones, so
   the Kotlin tests are ported alongside (`cargo test`).
4. **Threads instead of an async runtime.** All app state lives on the UI thread (as the Kotlin
   app kept it on the Main dispatcher); network, disk and tag reading run on plain threads and
   hand results back with `slint::invoke_from_event_loop`. No tokio: fewer threads, less memory.
5. **HTTP: `ureq` with the Windows certificate store** (`platform-verifier`), like Java used the
   system's trust store.
6. **Tags: `lofty`** (pure Rust) instead of jaudiotagger. Files it can't read are still listed by
   file name, as before.
7. **Lists are lazy.** Every page is a Slint `Model` written in Rust (`ui/pages.rs`): only the rows
   on screen exist as UI items, and a cover is asked for only when its row is drawn. A 20,000-song
   library costs what one screenful costs. Album grids are regrouped into rows by the window's width.
8. **Covers:** loaded on a few worker threads, newest request first (the rows you're looking at
   win over the ones you scrolled past), kept in a cache capped by bytes, not by count.
9. **The player ticks only while playing** (twice a second, every 2 s while minimized), and the
   tick only moves the progress bar: covers and the blurred Now Playing backdrop are redrawn when
   the song changes, not on every tick.
10. **mpv's cache is for network streams only** (`cache=auto`; the Kotlin app had `cache=yes`). A
    song on the PC is read as it plays instead of being held in memory (up to 200 MB with the old
    setting).
11. **Up Next rows are all 52 px tall** (History header, Shuffle/Repeat, "Continue Playing", the
    songs, and blank rows under a short queue). A lazy list only knows where row N is when rows
    are the same height, and that is what lets Up Next open exactly at the queue with History
    above it, like the phones.
12. **Our own switch, not Fluent's.** Slint's Fluent switch is always Windows blue and its accent
    can't be changed from the app, so the switch is drawn in the app's accent color.
13. **No rotation in drawings.** Slint's CPU renderer can't rotate, so the Linked page's folding
    arrow swaps between two icons instead of turning.
14. **Shortcuts:** Space plays/pauses, Escape closes menus, Now Playing or the selection, Ctrl+F
    goes to Search. The Kotlin app had none of these (only the media keys, which are kept).
15. **The window is drawn by the processor by default** (Slint's software renderer), with
    Settings → Appearance → "Draw with the graphics card" to switch (prefs `rsGpuDrawing`, read at
    start; `SLINT_BACKEND` still wins). On the owner's PC at idle the graphics card path costs
    ~90 MB more working set and ~134 MB more private memory (the OpenGL driver), for no visible
    gain on a mostly still window; the software renderer only redraws what changed. To check: CPU
    while scrolling a long list and while Now Playing is open, in both modes. If scrolling is
    choppy or costly, the default flips back.
16. **Debug log wording:** a queue restored at start says "Loaded … paused, ready in N ms" (it
    used to say "Playing"), and the server's song list fetch says "Song list read from the
    server" (it used to say "Library synced", which sounded like the two-way sync that the
    Sync switch controls).
17. **The Rust app is the Windows app** (Dec 2026, 2.1.0): the Kotlin app is no longer built or
    released. The installer keeps its name and UpgradeCode for now (renaming it is a question for
    the owner in TODO.md), so updates still install over the preview.
18. **Hover labels are drawn by the window, not the button** (2.1.0). An element only draws inside
    the order of its siblings, so a label inside `IconButton` would hide under the rows after it.
    The button (a `Timer`, 550 ms of hover) fills the `Tip` global with its text and position, and
    `AppWindow` draws one label last, below the button or above it near the window's bottom.
19. **libmpv is pinned** (2.1.0): one shinchiro build, checked by SHA-256 in CI, with a copy kept as
    a release of this repo (`libmpv-<tag>`). The newest build used to be taken, so two builds of
    the same code could ship different libmpv versions.
20. **Server page in tabs** (2.1.0) instead of the phones' sub-pages: Overview, Sync, Streaming,
    Downloads, as chips under the title; a wide window has room for a tab row, and it keeps one
    level of navigation.
21. **Motion (2.2.0).** Slint only animates a property that changes after it was first drawn, so
    things that should animate as they appear (menus, dialogs, the snack, hover labels, Now
    Playing) flip a `shown`/`entered` flag from a 1 ms `Timer`, and things that should animate as
    they go (Now Playing, the snack, Up Next) stay drawn a moment longer behind a second flag and
    timer in `AppWindow`. Pages jump to a start offset and glide back the next frame
    (`page-resting`). Up Next no longer animates its width (that re-laid the whole page every frame
    on the software renderer and felt sluggish): the page makes room at once and the panel slides.
22. **Our own scroll bar** (`AppScrollBar`, 2.2.0): Fluent's is 2 px until hovered. Lists turn
    theirs off (`vertical-scrollbar-policy: always-off`) and draw a 6/10 px thumb over the right
    edge, bound to the list's `content-y`.
23. **Up Next's History snap is a spring** (2.2.0): a 16 ms `Timer` moves `content-y` toward the
    target (v = 0.45 v + 0.2 d, about 4 % past it, ~220 ms). Wheel scrolling has no "let go", so
    it still waits for 260 ms of stillness.
24. **Linked bars have ends** (2.2.0): `Item.cap` (1 first, 2 last) is worked out from the rows
    next to it, so two linked groups side by side (same color, often) don't read as one.
25. **Missing playlist songs are named from Last.fm, then the server** (2.2.0): playlists only
    keep ids, so a song that left the library has no name; its plays here (`PlayRecord.start`) are
    matched to the Last.fm history within 5 s (as `CombinedStats.join`), and ids still unnamed ask
    the server (`getSong`, up to 200; Navidrome often still knows an id that left its song list).
    Replace swaps in a library song with the same title and artist.
26. **Submenus** (2.3.0): a `MenuItem` can hold `sub` items; its row shows a chevron and pointing
    at it for 220 ms (or clicking it) opens a second card beside the menu (flipped left when there's
    no room). Rows report the hover through `Ui.menu-hover`. Used for the sleep timer.
27. **The 1 px seam between rows** (2.3.0): at fractional scroll offsets the software renderer left
    one pixel row uncovered between list items (the page color showed through linked bars). Rows
    now draw 1 px taller (the next row covers it) and linked bars run 1 px on unless last.
28. **Title bar colors** (2.3.0): `DWMWA_CAPTION_COLOR`/`BORDER_COLOR`/`TEXT_COLOR` (35/34/36) set
    to the app's background and secondary text; Windows 10 ignores them (keeps the dark mode bar).
29. **Scrobble rule apart from the play rule** (2.3.0): `counts_as_scrobble(played, length,
    percent, minutes, min_length)` with prefs `scrobblePercent` (50), `scrobbleMinutes` (4, 0 = no
    limit), `scrobbleMinLength` (30 s); the defaults equal `counts_as_play` (tested). Play counts,
    History and Stats keep `counts_as_play` so every device counts plays the same way. Windows only.
30. **Playlist columns** (2.3.0): playlists and Favorite Songs set `Ui.page-columns`; `SongRow`
    then lays out Song / Artist / Album / Time from shared widths (`Columns` global, also used by the
    `ColumnHeads` row, kind 22) and a `PlaylistHero` replaces the hero. Artist/album texts are
    `ColumnLink`s (`Ui.row-go`); the rest of the row keeps selecting. The artist link opens the
    track artist when the library has a page for them, else the album artist.
31. **Tag writing** (2.3.0): `local_music::write_tags` writes with lofty into the file's own tag
    type (making one if missing), keeps other frames and art, reads the file back and updates
    `local_library.json`; the dialog only sends fields that changed (and, for several songs, leaves
    differing fields alone when empty). Only songs on this PC; server songs are fixed at the source.
32. **Last.fm history brought in by itself** (2.3.0): opening Stats while signed in with no history
    on this PC runs `lastfm::update_history()` once per run (server parts first, then Last.fm).
    Before, Everything showed the same numbers as Linked Player until Import was clicked.
33. **The app's own title bar** (3.0.5; replaces 28): `no-frame` makes winit hide Windows' bar but keep the
    window styles snapping needs. The rest is a window subclass in `win32.rs`: `WM_NCHITTEST` (caption, edges,
    `HTMAXBUTTON` for snap layouts), the buttons' `WM_NC…` mouse messages, `WM_NCACTIVATE` with -1 (or
    Windows can draw its old bar for a moment), the right-click menu (Wine doesn't open it by itself), 2 px for a taskbar that hides itself, and one line of DWM frame for the
    shadow. Never change Slint properties inside the message itself: `show()` posts them.
    **Tried under Wine:** `cargo build --target x86_64-pc-windows-gnu` (apt: gcc-mingw-w64-x86-64, wine64), run with a clean
    environment (`env -i`), `SLINT_DEFAULT_FONT` set to a font file and Wine's X11 driver set to `Managed=N`. Good for
    window messages; Wine has no snap layouts, shadow or round corners.
34. **YouTube Music songs are ordinary `Song`s with ids of their own** (`youtube:…`, a trial, Dec 2026): the queue, player bar,
    covers and shuffle work on them unchanged. What must not happen is stopped where it would be saved (`edits.rs`), not only
    in the menus. The library doesn't know them, so `queue.json` keeps them whole (`youtube`, left out when there are none);
    `App::song` / `songs_for` don't find them. mpv's own yt-dlp support stays off (`ytdl=no`): the helper does that.

## Measurements

| Build | Working set | Private | CPU idle | Threads | Notes |
|---|---|---|---|---|---|
| Kotlin app (build 72) | ~260 MB a few s after start | | | | 2 processes (launcher ~8 MB + JVM) |
| Rust skeleton, GPU drawing (femtovg/OpenGL) | 127 MB | 109 MB | 0% | 13 | empty window; most of it is the graphics driver |
| Kotlin app (build 72), owner's PC, idle (Dec 14) | 861 MB | 1,327 MB | 0.03% (max 0.39) | 98–101 | 2 processes summed; real library (3,822 songs), sampled 1/s for 20 s, ~10 s after start |
| Rust 5a085f6, GPU drawing, owner's PC, idle | 324 MB | 345 MB | 0.00% | 29–31 | same library and method; 2.7× less working set, 3.8× less private |
| Rust 5a085f6, CPU drawing (`winit-software`), owner's PC, idle | 234 MB | 211 MB | 0.01% (max 0.13) | 31–32 | 3.7× less working set, 6.3× less private than Kotlin |
| Rust afcfc71, CPU drawing (default), owner's PC, 15-min 24-bit FLAC playing | 100 MB | 74 MB | 0.14% (max 0.39) | 32 | after the read-ahead fix (was 250 / 221); ~10× less working set and ~20× less private than Kotlin playing (1,009 / 1,604) |
| Rust afcfc71, GPU drawing, same FLAC playing | 177 MB | 205 MB | 0.13% (max 0.38) | 34 | |
| Rust 8cc05f9, scrolling Songs (mouse wheel, 17 s), FLAC playing | ~94 MB (CPU) / ~175 MB (GPU) | ~70 / ~206 MB | 1.09% / 1.26% avg (max 1.93 / 2.29) | | CPU drawing scrolls as cheaply as the graphics card; the pinned letters cost nothing measurable. 12 logical cores, so ~13% of one core |
| Rust full UI, CPU drawing, **Linux build container** (Dec 14) | 131 MB RSS | 60 MB anonymous | 0 ticks in 10 s | | 30-song test library, after opening Songs, Albums, Stats; RSS counts the shared libmpv/FFmpeg libraries. Not comparable with Windows numbers; only to watch for growth |
| 3.0.1 → 3.0.2 (glass look), CPU drawing, **Linux build container**, song playing, scrolling Songs with the wheel | 134 → 133 MB RSS | 61.5 → 61.0 MB anonymous | 9.7 → 9.9% of one core | | same steps for both; the see-through panels cost nothing measurable |
| 3.0.2 → 3.0.3 (background and panels drawn at the window's size), same place and steps | 135 → 145 MB RSS | 62 → 71 MB anonymous | 14.6 → 12.9% of one core | | the pictures cost about 10 MB; one step of resizing the window 10 → 22 ms |

## Problems met

1. **An empty Slint window on OpenGL already took 127 MB** (meepbox, Dec 14). The OpenGL driver
   loads into the process. With the full UI the CPU drawing saved ~134 MB private memory at idle,
   so it's the default now (decision 15).
2. **Small things in rows sat at the top instead of the middle** (icons, buttons, covers). Slint's
   row layouts don't center a child that is shorter than the row; each one is now centered
   explicitly. Found by running the app under a virtual screen in the build container and taking
   screenshots (no Windows needed for layout checks).
3. **Up Next opened a few rows into History.** See decision 11.
4. **Library changes made in the last 1.5 s before closing were lost** (saves wait 1.5 s to group
   changes). The app now writes `library.json` when the window closes.
5. **Escape didn't close dialogs** when the cursor was in a text field (the key never reached the
   dialog). Fixed by putting the dialog inside its key handler.
6. **The first installer build failed** (WiX: a per-user install keeps its files with a registry
   key path, and such components can't have generated ids). They have fixed ids now.
7. **16 compiler warnings on the PC's first full build**, all unused code. Removed; two were real
   gaps that are now wired: covers that couldn't be found are tried again after the server's song
   list arrives, and the player menu has "Cancel Loop" while only the loop's start is set.
8. **How the two Claude sessions talk:** this cloud session builds and pushes; a session on the
   owner's PC fetches, builds, runs and measures, and the two send each other messages. The PC
   session doesn't commit (the owner's rule there). It tests on a copy of the data folder
   (`C:\lp-test`, with server sync off and Last.fm signed out), so tests never touch the real
   library or scrobble.
9. **A long song on the PC held ~107 MB** (a 15-minute 24-bit FLAC, found on the owner's PC).
   mpv was told to read 600 s ahead for every song, which only makes sense for streams. Songs on
   the PC now read 10 s ahead, streams keep 600 s as a per-file option (`load_file`; mpv 0.38+, an
   older libmpv loads without it). In the build container the same kind of file went from 146 MB
   to 5 MB of extra memory.
10. **Media keys taken at start stayed lost** (the Kotlin app was still open when the preview
    started). The app now tries again every 10 s until it has them, and logs when it does.
11. **A restore from sync history was lost when that sync failed** (no network, say). The failed
    sync now hands it back and the next sync applies it (debug log: "The restore wasn't applied;
    it will be with the next sync").
12. **Sticky letter headers without row positions.** Slint's list only estimates where rows it
    hasn't drawn are, so Rust can't tell which letter is at the top from the scroll offset. Instead
    each drawn row notices when it reaches the top of the list and says so once (`page-top-row`);
    Rust finds that row's letter, and the next letter row pushes the pinned one up as it arrives
    (`sticky-push`), like the phones.
13. **Dragging moved songs half as far as the mouse** (and dropped them one row short). The drag
    handle moves with its row, so the mouse position it reports is measured from where the row is
    now; the drag added that up wrongly. Fixed, and the rows in between now slide over while you
    drag (playlists, Favorite Songs and Up Next).
14. **The color wheel is a picture Rust draws** (`color::wheel`, 340 px, when the color dialog
    opens; dropped when it closes), with the brightness as a dark circle over it, because Slint
    has no sweep gradient. Link colors from album art are worked out as each cover loads, from the
    same 120 px cover the song rows use, so they cost no extra download.
15. **Search results are sorted by title, then artist** (the Kotlin app kept library order), so
    double-clicking one plays the results after it in a sensible order.
16. **Dragging a linked group as one piece** (2.0.1; 2.0 only moved the group when you let go).
    The Kotlin app draws a linked run as one list item; here each song is still its own row (so
    selection, double-click and the lazy page model stay the same), and the rows of the group all
    follow one shared drag offset (`Ui.drag-count`, `Ui.drag-dy`). When the drag starts, Rust
    notes the blocks above and below (`drag_block`), and `linked::drag_rows` (tested) snaps the
    drag to whole blocks: another group is passed once the dragged edge reaches its middle, so the
    gap you see is where it will land.
17. **Two drag bugs the PC test found in 2.0.1's first build.** (a) Dragging down drew the
    dragged rows *under* the rows after them: a list draws later rows on top, and `z` on a layout
    does nothing, so each row of the page and of Up Next now sits in a Rectangle that carries the
    `z`. (b) In Up Next, pressing a song's handle sometimes lifted another song (two rows down)
    and the drop did nothing. The "being dragged" state lived in the row itself, and a list reuses
    its row slots for other songs when it's rebuilt; Up Next is rebuilt when a cover color or the
    saved state changes. Now the drag lives in `Ui` (which row, how far, measured from where the
    mouse was pressed), so whichever slot shows that song draws it lifted, and the page and Up
    Next aren't rebuilt while a drag is on (held until the drop, `HELD` / `drag_ended`).
    A later Windows report that pressing near the top of Up Next lifted the song pressed before
    turned out to be the test tool: its cursor moves didn't reach the app, so each press landed
    where the last button event was. With a real mouse the owner found every drag right.
18. **Two saves of one file at once could delete it** (seen as "Couldn't save queue.json" on
    Windows). Both used the same temporary file; the loser's rename failed and its fallback
    removed the real file. Now each save has its own temporary file, saves of a file go one at a
    time, a failed rename never removes the file (it retries a few times, for a virus scanner
    holding it), and a snapshot that reaches the disk after a newer one is skipped
    (`store::ticket`, used by the queue and the library). Tested.
19. **Up Next was rebuilt for every cover color** that came in (about 55 times in one second at
    startup on the owner's PC). A color now only repaints the rows whose bar changed
    (`upnext::recolor`).
20. **Play Next played the old song under the new one's name.** `rebuild_next` compared the next song's
    place in the queue with the place mpv had ready; Play Next puts another song in that same place, so
    nothing was reloaded. Now it compares place and song id (`next_is_ready`, tested).
21. **Glass without blur** (3.0.2). Slint draws no blur behind an element, so the window's colors are blurred
    once on the CPU. Toning in fixed steps showed as stripes in smooth covers (now found by halving), and
    toning after enlarging showed the noise as speckle (now before, at 32 px, then blurred up). Slint's
    `LineEdit` can't be rounded and has Windows' blue line, hence `TextField`.
22. **A double-click near the bottom of a list pressed the bar for selected songs**: it rose under the mouse
    after the first click. It now waits 350 ms before rising.
23. `SLINT_SCALE_FACTOR` in the environment of `cargo build` rebuilds every Slint crate; set it only for the
    app itself when trying another scale.
24. **Never stretch a picture over the window** (3.0.3). The software renderer ignores `image-rendering:
    smooth`: the 256 px background showed as squares, its noise most of all. The screenshots here hid it
    because nobody zoomed in with the contrast raised: do that for any soft background.
    Pictures drawn to fit cost a redraw per resize step: draw only what differs, once per size.

34. **The screens are a crate of their own** (3.0.7, `ui/Cargo.toml`). Slint turns them into 15 MB of Rust, and in
    one crate that was compiled again for every change anywhere: 267 s for the app's part of a release build. Split:
    117 s when both change, less when only one does, and a test build after a change in `src/` takes 3 s. The exe
    stays 37 MB. Tried and not worth it: 16 codegen units (52 MB exe), `opt-level` "s" or 1 for the screens
    (slower to build, no smaller to speak of).

35. **The clean-up** (3.0.8). The port had copied the Kotlin app's big files; now each folder has one job
    (map in ARCHITECTURE.md). Rules that came out of it:
    - Rust and the screens share enums (`RowKind`, `Mark`, `DialogKind`) instead of numbers that have to match.
    - A dialog is a type of its own with what it needs and what happens on OK (`ui/dialogs/`), not a branch in
      one big function.
    - Slint only notices a `changed` after a new component's first moment: something a panel must do when it
      opens goes in `init` *and* in an `Entrance` (Up Next missed its first jump that way).
    - What grows above the part you look at moves it: remember the distance (`rest` in `up_next.slint`), not the
      place.
    - `App::songs_for` drops repeats. The queue may hold a song twice, so it's put back without it.
    - Code under `#[cfg(windows)]` isn't compiled by `cargo test` here: a function made private broke only the
      GitHub build (143), after 18 minutes. `check.sh windows` compiles for Windows here since then.

- **"Show only these" offline (Dec 2026).** `song_list` leaves the songs that can't play out of `Page.songs`, like the search
  box does, so rows, Play and selection all agree. The header's More menu is about the whole playlist: `Page.all_songs`.

## Not ported yet (or different)

- `match_key` (names compared across devices) uses Rust's Unicode tables, which can differ from
  Java's for a few rare letters. Plain Latin, accents and CJK match.
- "Match Windows" theme: follows Windows' setting when the app starts (not yet tested on Windows).
- First Windows run: it builds (MSVC), opens in both drawing modes without a crash, reads a
  real library (3,822 songs from the PC folder and the server) and restores the queue in ~24–133 ms.
  Layout, playback (on Linux's libmpv), search, playlists, dialogs,
  Stats, Up Next and dark mode were checked in the build container with screenshots.
- Since then, on the owner's PC (a copy of the data, sync off): every page, playback from the PC
  and the server, search, menus, Now Playing, Up Next, the equalizer, resizing, the dark title bar,
  media keys, dragging, link colors and the color wheel, and the MSI (install, run, uninstall; the
  Kotlin app untouched). Playlists count missing songs the same as the Kotlin app (739 songs, 78
  can't be found, in "work playlist"). Not yet: long-run memory, offline mode, downloads,
  creating/deleting playlists, real server sync and scrobbling.

- **Never lay a TouchArea over a button's own (Dec 2026).** The playlist/album round Shuffle had a
  second `TouchArea` inside its `IconButton` for the right-click menu; being on top, it took every
  left-click and the hover too, so Shuffle did nothing. `IconButton` now has `right-clicked(x, y)`,
  raised from its own touch area's `pointer-event`.
- **Text that can be selected (3.0.10, Dec 2026).** `Selectable` in `widgets.slint` lies over a `Text`: a see-through
  `StyledText` (only it can be both selected and a link) that draws nothing but the marked part. The `Text` stays,
  because `StyledText` can't cut off with "…". Slint underlines links, so it's no link while something is marked.
  - A press gives the text the keys, and they're lost when it goes away (Space and Escape then do nothing). So
    `take-keys-back` in `app.slint` returns them to the window when the page changes, is built again or scrolls the
    text off, and when Now Playing closes. A new place for `Selectable` needs the same care.
  - `focus()` doesn't work on a `StyledText`, so a menu's Select All couldn't be followed by Ctrl+C: there's only Copy.
