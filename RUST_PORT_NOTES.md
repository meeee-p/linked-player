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

## Measurements

| Build | Working set | Private | CPU idle | Threads | Notes |
|---|---|---|---|---|---|
| Kotlin app (build 72) | ~260 MB a few s after start | | | | 2 processes (launcher ~8 MB + JVM) |
| Rust skeleton, GPU drawing (femtovg/OpenGL) | 127 MB | 109 MB | 0% | 13 | empty window; most of it is the graphics driver |

## Problems met

1. **An empty Slint window on OpenGL already took 127 MB** (meepbox, Dec 14). The OpenGL driver
   loads into the process. Measuring Slint's CPU drawing (`SLINT_BACKEND=winit-software`) next,
   before building the UI on either.

## Not ported yet

Everything (the port is starting).
