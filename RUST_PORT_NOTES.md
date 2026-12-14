# Rust port of the Windows app: problems and decisions

A running log of the port of the Windows app (`desktop/`, Kotlin + Compose) to Rust (`desktop-rs/`).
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

## Measurements

| Build | Working set | Private | CPU idle | Threads | Notes |
|---|---|---|---|---|---|
| Kotlin app (build 72) | ~260 MB a few s after start | | | | 2 processes (launcher ~8 MB + JVM) |
| Rust skeleton, GPU drawing (femtovg/OpenGL) | 127 MB | 109 MB | 0% | 13 | empty window; most of it is the graphics driver |
| Rust full UI, CPU drawing, **Linux build container** (Dec 14) | 131 MB RSS | 60 MB anonymous | 0 ticks in 10 s | | 30-song test library, after opening Songs, Albums, Stats; RSS counts the shared libmpv/FFmpeg libraries. Not comparable with Windows numbers; only to watch for growth |

## Problems met

1. **An empty Slint window on OpenGL already took 127 MB** (meepbox, Dec 14). The OpenGL driver
   loads into the process. Measuring Slint's CPU drawing (`SLINT_BACKEND=winit-software`) next,
   before building the UI on either.
2. **Small things in rows sat at the top instead of the middle** (icons, buttons, covers). Slint's
   row layouts don't center a child that is shorter than the row; each one is now centered
   explicitly. Found by running the app under a virtual screen in the build container and taking
   screenshots (no Windows needed for layout checks).
3. **Up Next opened a few rows into History.** See decision 11.
4. **Library changes made in the last 1.5 s before closing were lost** (saves wait 1.5 s to group
   changes). The app now writes `library.json` when the window closes.
5. **Escape didn't close dialogs** when the cursor was in a text field (the key never reached the
   dialog). Fixed by putting the dialog inside its key handler.

## Not ported yet (or different)

- **Link colors from album art** (`GroupArtColors`): the switch is there, but groups without a
  picked color use the accent color for now. The color dialog has presets and hex, but no cover
  swatches or color wheel yet.
- **Sticky letter headers** on Songs/Artists/Albums: the letters are there, but they scroll away.
- **Dragging** in playlists and Up Next moves one step per row dragged, without the live gap the
  Kotlin app shows.
- **Restoring an earlier sync version** is applied with the next sync; if that sync fails, the
  restore is dropped instead of retried.
- `match_key` (names compared across devices) uses Rust's Unicode tables, which can differ from
  Java's for a few rare letters. Plain Latin, accents and CJK match.
- "Match Windows" theme: follows Windows' setting when the app starts (not yet tested on Windows).
- Not tested on Windows at all yet: everything since the first empty window. Layout, playback (on
  Linux's libmpv), search, playlists, dialogs, Stats, Up Next and dark mode were checked in the
  build container with screenshots; WASAPI, exclusive mode, media keys, the dark title bar, the MSI
  and real libraries are not.
