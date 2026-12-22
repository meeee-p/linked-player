# Linked Player: project guide

Read this first. It describes what the app is, how it's built, how the code is laid out, and how
the owner likes to work. It was written when development moved from a Claude chat to Claude Code
(November 2026, at build 39 / versionName 1.30).

## What the app is

**Linked Player** is a personal Android music player (Kotlin, Jetpack Compose) with an Apple
Music-style interface. Its signature feature is **linked songs**: you link songs that belong
together (an intro and the next track, a suite, a medley), and shuffle keeps each linked group
together and in order. It plays music stored on the phone, and streams and downloads from the
owner's own **Navidrome** (Subsonic API) server, reached over **Tailscale**. It scrobbles to
**Last.fm**, works in **Android Auto**, and has a **Wear OS** remote. There is also an iPhone app
(`ios/`, see `PLATFORM_DIFFERENCES.md`) and a **Windows app**: since Dec 2026 the Rust one
(`desktop-rs/`, see "Windows app, Rust" below and `RUST_PORT_NOTES.md`). **No longer updated
(Dec 2026):** the Wear OS app (`wear/`) and the first, Kotlin Windows app (`desktop/`). Their code
stays in the repo but is left out of `settings.gradle.kts` and CI (each folder has a README saying
how to bring it back); the phone keeps its side of the watch features. Don't add features to them.

It's a single-user, sideloaded app: there is no Play Store listing. GitHub Actions builds signed
APKs and publishes them as Releases; the owner installs from there.

- Repo: `meeee-p/linked-player` (branch `main`, public). Its history starts at 2.0; everything
  before is in the private archive repo (the old `inorder-player`).
- Package / applicationId / iPhone bundle id: `com.linkedplayer.app` (code packages
  `com.linkedplayer.app`, `.wear`, `com.linkedplayer.shared`). Keep it: changing it makes new apps
  (no updates over the old ones, and the phone and watch only talk when the ids match).
- **Names over time:** "Linked Shuffle" (`com.linkshuffle.app`), then "Inorder Player" (same id,
  up to Android 1.70 / watch 1.13 / iPhone 1.5), then **Linked Player 2.0** (Nov 2026: new id
  `com.linkedplayer.app` on all three, installed as new apps; the data came back through server
  sync). Things that still read the Inorder name on purpose: backups made by "Inorder Player"
  restore (`Backup.restore`), old downloads in `Music/Inorder Player/` stay hidden from phone songs
  (`Downloads.OLD_FOLDER_MARKER`), and hidden server playlists named "Inorder Player …" (sync data,
  Last.fm history parts) are renamed to "Linked Player …" on first contact
  (`RemoteLibrary.renameOldPlaylists`, `Subsonic.renameOldPlaylists`).
- Owner's phone: Android (Pixel); watch: Pixel Watch 5 (Wear OS 7); server: Arch Linux running
  Navidrome + Tailscale.

## How the owner likes to work

- Asks for features in plain language, often several at once, and often mid-task. They test on
  their phone from the GitHub release, then report what's off ("the carets are a bit to the
  left", "it says 320 kbps but it's a FLAC download").
- Wants an **Apple Music feel**: large titles, inset grouped cards, red/accent tint, subtle
  motion, haptics, swipe gestures with real transitions, no clutter. When asked for "UX polish",
  look for missing transitions, stale wording, layout gaps and inconsistent controls.
- Prefers changes to keep what already works; when they say "I changed my mind", move or remove
  exactly what they name.
- **Releasing follows the owner's own steps in `.claude/skills/release/SKILL.md`** (Dec 2026):
  `tools/dev/check.sh`, a code review, one shared version number, docs, a branch build, then ask
  "Should I merge it to `main`?", merge, and report (link, versions, what changed, to test, your
  call, not tried on a device). Release link: `https://github.com/meeee-p/linked-player/releases/tag/build-N`.
- **Skills** live in `.claude/skills/` (`release`, `verify`, `make-a-skill`): `verify` is how a
  change is checked (tests, the Windows app on a virtual screen with `tools/dev/windows-app.sh`,
  screenshots of every visual change, phone screens through the owner's PC when they agree).
  Skills for every project (`how-we-work`, `new-app`, `design`) live in `global-skills/` with ZIPs the owner
  uploads to their Claude account (claude.ai → Customize → Skills); remake a ZIP after editing. When the owner wants a job
  done the same way every time, `make-a-skill` turns it into one by asking them.
- On-screen text: short, plain, friendly, no jargon ("Songs from your server are fixed on the
  server, then synced from the Server tab."). Explain *why* in help text when it isn't obvious.
- Be honest about what wasn't tested on a real device (see "Not yet verified" below).
- **`TO_TEST.md`** (repo root) is the owner's checklist of everything not yet tried on a real
  device, per app, newest first, with a "Confirmed on a device" section at the bottom. Add the new
  items with every release (same wording as the test list given with the release link), and move
  items to Confirmed when the owner reports they work. Keep it current: it's how the owner knows
  what to test.
- **`TODO.md`** (repo root) starts with "Waiting on you" (every open question or decision for the owner: add new ones there, remove answered ones) and lists features and fixes not built yet (ideas the owner mentioned,
  known limits, what each app is missing). Remove items when built (they go to `TO_TEST.md`), add
  new ideas the owner mentions but doesn't ask for yet, and move declined ones to "Decided against".

## Build, release, versioning

- Gradle 9.8.1 wrapper, AGP 9.4.1, Kotlin 2.4.21 (Compose compiler plugin), KSP 2.3 (Room), JDK 17,
  compileSdk 37.1 (`compileSdk { version = release(37) { minorApiLevel = 1 } }`, needed by
  Compose 1.13), targetSdk 35 (kept, so Android's runtime behaviour doesn't change). Phone
  `minSdk 26`; watch `minSdk 30`.
- AGP 9 compiles Kotlin itself ("built-in Kotlin"): modules don't apply `kotlin-android` and there
  is no `kotlinOptions` (the JVM 17 target comes from `compileOptions`). `gradle.properties` sets
  `android.r8.strictFullModeForKeepRules=false` so R8 keeps the pre-AGP-9 keep-rule behaviour.
- Modules: `:app` (phone), `:wear` (Wear OS app), `:shared` (an Android library both depend
  on: Wear Data Layer paths and framing, `SwitchingDataSource`; it re-exports `:core` with `api`)
  and `:core` (Kotlin Multiplatform, pure Kotlin also built for iOS: linked shuffle, name keys,
  count wording, the play rule, the server sync format and merge; `core/src/commonMain/kotlin`,
  package still `com.linkedplayer.shared`; JVM target for Android, iOS targets only build on a Mac,
  `kotlin.native.ignoreDisabledTargets=true` keeps Linux quiet; tests in `core/src/jvmTest`, run by
  CI as `:core:jvmTest`; `core/src/jvmMain` holds JVM-only shared code: `StatsEngine` + `StatsPlay`,
  used by the phone and the Windows app). `settings.gradle.kts` includes `:app`, `:shared` and `:core` (`:wear` and `:desktop` are commented
  out since they're no longer built). The **iPhone app** lives in
  `ios/` (SwiftUI); everything about it is in `PLATFORM_DIFFERENCES.md`. Put logic the phone and watch
  both need in `:shared` (package `com.linkedplayer.shared`) instead of copying it; a dependency
  whose types appear in a shared class's signature must be `api(...)`, not `implementation(...)`
  (media3-common was missing once and broke the build).
- Release builds are minified (R8) and resource-shrunk; the phone APK is about 3 MB.
- **Signing:** both modules sign release *and* debug with the committed `app/debug.keystore`
  (password `android`, alias `androiddebugkey`). This is deliberate: updates install over each
  other, and Wear OS Data Layer only lets the phone and watch apps talk when the package id and
  signing key match. Don't change the key.
- **Versions of libraries and plugins** are all in `gradle/libs.versions.toml` (the version
  catalog; modules use `libs.…` and `alias(libs.plugins.…)`). Add new dependencies there.
- **CI:** `.github/workflows/build-apk.yml` runs on every push to `main` (and on pull requests,
  e.g. Dependabot's, without releasing). **Only the apps that changed are built:** `changes`
  (Linux) compares the push with the previous commit: `app/` and `shared/` → phone, `ios/` →
  iPhone, `desktop-rs/` → Windows, and `core/`, `gradle/`, root Gradle files, `gradlew` → phone and
  iPhone, `.github/` → all three (Run workflow → all). `build` (Linux, if the phone changed: unit
  tests of `:shared`, `:core` and `:app`, then the release APK), `ios` (macos-26, if the iPhone
  app changed: the `:core` iOS framework, XcodeGen, `xcodebuild`, an unsigned `LinkedPlayer.ipa`;
  fails unless the log says BUILD SUCCEEDED, printing its `error:` lines), `release` (main only:
  writes the release notes, and for each app not built this time (the Windows app included, job
  `windows-rs`, see below) downloads the newest earlier
  release's file with `gh release download`, listed under "Not rebuilt (no changes)"; the watch APK
  and the Kotlin Windows MSI aren't attached any more, the notes link the last release that has
  each ("No longer updated"); no release
  when no app changed; a failed `build` stops it, a failed `ios` adds a note), `lint` (if the phone
  changed), `smoke` (if the phone app changed). The repository was made public (Nov 2026) so
  Actions minutes are free; the Mac build used to use up the private allowance (macOS minutes count
  about 10×). **A push to `main` reuses the branch build of the same commit** (Dec 2026): when a successful
  Run workflow build of that exact commit still has its three files, `changes` sets `reuse_id`,
  building/lint/smoke are skipped, and `release` downloads its files (only for the apps the push
  changed) and tags the release `build-<that run's number>` (the number inside the apps); it only
  does this when that number is above the last `build-*` tag. Otherwise main builds as before.
  The Windows job runs its tests in the dev profile (the release profile's LTO made them ~3 min).
  A branch can be built by hand with Run workflow
  (`gh workflow run build-apk.yml --ref <branch>`): it builds and tests but only `main` publishes
  a release, which is how a big upgrade can be tried before it reaches `main`. It uses
  `gradle/actions/setup-gradle@v6`, whose caching is a proprietary component; the owner accepted
  Gradle's terms of use for it (Nov 2026). Three jobs:
  - `build`: `./gradlew testDebugUnitTest` (all modules' unit tests; a failure stops the release),
    `assembleRelease`, copies `app-release.apk` → `LinkedPlayer.apk`, writes release notes from the commit subjects since the previous
    `build-*` tag ("What's new"), and publishes a GitHub Release tagged `build-<run_number>`
    (marked latest). Commit subjects are what the owner reads there: keep them plain.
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
  apps share one version number** `x.y.z`: each release takes the highest of the three, adds 1 to
  the last digit and gives it to every app the release rebuilds; the others keep theirs (details in
  the release skill). Phone `versionName` in `app/build.gradle.kts`, iPhone `MARKETING_VERSION` in
  `ios/project.yml`, Windows `version` in `desktop-rs/Cargo.toml`. About shows "Version 3.0.0
  (build N)". Before 3.0.0: Android 1.x–2.23, iPhone 1.0–2.21, Windows (Rust) 2.0–2.5.2.
- **Secrets:** Last.fm API key/secret come from GitHub secrets `LASTFM_API_KEY` /
  `LASTFM_API_SECRET` (or `local.properties` locally) into `BuildConfig`. Never commit them.
- **Commit messages:** a short summary line, a body explaining what changed and why, then these
  trailers:
  ```
  Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>
  Claude-Session: https://claude.ai/code/session_01JbjUysiCUfiY5thiMvpns4
  ```
  (Use whatever attribution your current session specifies, if it differs.)
- Useful commands: `gh run list -R meeee-p/linked-player -L 1`, `gh run watch <id> --exit-status`,
  `gh run view <id> --log-failed`, `gh api repos/meeee-p/linked-player/releases/latest -q .html_url`.

### Testing reality

There has been no device or emulator in the loop. Changes are checked three ways:

0. **`tools/dev/check.sh`** runs the three checks below that work here (`:core` tests, `cargo
   test`, the Android syntax pass) side by side in about 30 s, downloading the compiler jars from
   Maven Central into `~/.cache/linked-player-check` the first time. Run it before every push.
1. **Syntax pass** in the cloud container: Gradle's bundled `kotlin-compiler-embeddable`
   (`/opt/gradle-8.14.3/lib`) run on each module's sources with `-no-stdlib`, keeping only
   syntax errors (`expecting…`, `unexpected…`); unresolved references are expected there because
   the Android SDK isn't available. Google Maven (dl.google.com) is blocked from the container, so
   Gradle itself can't build locally.
2. **Unit tests** (JUnit 4.13.2), run by CI before every release:
   `app/src/test/.../CoreLogicTest.kt` (linked shuffle, sorting/name keys, download names,
   file-name tag parsing, volume math, …), `app/src/test/.../LibraryLogicTest.kt` (Up Next
   shuffle `QueueOrder`, `Dedup.merge`, backup id matching `IdMatcher`, the pre-1.61 library
   JSON), `wear/src/test/.../WatchShuffleTest.kt`,
   `shared/src/test/.../SharedTest.kt` (shuffle keeps groups whole and in order, framing round
   trip + failure, count wording, the play rule). `unitTests.isReturnDefaultValues = true` lets
   code that touches `android.*` stubs load; the app's tests use the real `org.json` (a
   test dependency) because Android's is only a stub off the device. Pure tests can also be run in the container: download
   junit + hamcrest from Maven Central (reachable), compile the shared sources and the test with
   the embeddable compiler (`-cp kotlin-stdlib:junit.jar`), and run `org.junit.runner.JUnitCore`.
3. **The CI build** (compile errors show in `gh run view <id> --log-failed`, grep for `e: `).

Real behaviour is confirmed by the owner on their phone and watch. When adding pure logic, put
it somewhere testable (`:shared` or a plain object) and add a test.

## Windows app, Kotlin (`desktop/`, no longer updated since Dec 2026)

Kept for reference; replaced by the Rust app below. What follows describes it as it was.


- **Stack:** Kotlin JVM + Compose Multiplatform for Desktop (`org.jetbrains.compose`, version in the
  catalog), Material 3, `:core` for linked shuffle / sync format+merge / history parts / stats,
  jaudiotagger for the PC's tags, reorderable for drag-to-reorder, JNA for libmpv and Windows
  hotkeys. Package `com.linkedplayer.desktop`. `BuildInfo.kt` (version, build number, Last.fm keys
  from the secrets) is generated by the `buildInfo` Gradle task. `appVersion` in
  `desktop/build.gradle.kts` is the version shown in About (bump it with user-visible changes); the
  MSI version is `appVersion.<run number>`; keep `upgradeUuid` (it's what lets a new MSI replace
  the old one).
- **Playback:** libmpv (`Mpv.kt`: JNA bindings to `mpv_create`, `mpv_command`, properties, events)
  with `ao=wasapi`; `audio-exclusive` for **bit-perfect** (volume 100, no `af`, no ReplayGain),
  `af=lavfi=[…]` for the EQ (`Equalizer.kt`: 10-band graphic with presets, or AutoEq/APO/PEQdB
  import as FFmpeg equalizer/lowshelf/highshelf), `replaygain` for leveling, `audio-device` for
  the output. mpv's playlist only holds the playing song + the next (gapless, prefetched);
  `Player.kt` keeps the queue and maps mpv's playlist entry ids to queue positions (`START_FILE`
  events move the queue on). Play counting / History / Last.fm / resume as on the phones; ticks
  every 0.5 s, 2 s while minimized. CI downloads `libmpv-2.dll` from shinchiro/mpv-winbuild-cmake
  (`mpv-dev-x86_64-2*.7z`) into `desktop/resources/windows` (not committed; too big) and the
  installer carries it (`compose.application.resources.dir`).
- **Data:** `%APPDATA%\Linked Player` (`settings.json` = `Prefs`, `library.json` = `LibraryState`,
  `server.json`, `server_library.json`, `local_library.json` (tag cache per file), `sync_base.json`,
  `queue.json`, `downloads.json`, `scrobble_queue.json`, `lastfm_history.json`, `peq.json`),
  covers cached in `%LOCALAPPDATA%\Linked Player\covers`.
- **Library:** server songs (`Subsonic.kt`, same requests as the phones) + the PC's music folders
  (`LocalMusic.kt`, ids `file:<path>`, albums `file-album:<artist|album>`); server copies of PC songs
  hidden by the same title/album/artist/length match as the iPhone (`App.rebuildLibrary`), and the PC
  song syncs under its server copy's id (`Sync.kt`, a port of the iPhone's `SyncEngine`). Downloads
  (`Downloads.kt`) go to `Music\Linked Player\Artist\Album` and are skipped by the folder scan.
- **UI** (`Ui.kt`, `LibraryPages.kt`, `PlaylistUi.kt`, `PlayerUi.kt`, `StatsUi.kt`, `SettingsUi.kt`):
  Apple Music for Windows layout: sidebar (search, Library, Playlists incl. Favorite Songs and the
  smart lists, Stats, Server, Settings), player bar on top, Up Next as a right-hand panel (History
  above, snap like the phones), full-window Now Playing (click the cover). Click selects, Ctrl/Shift
  for more, double-click plays, right-click = the song menu (`songMenu`, `ContextMenuArea`).
  Since 1.1: once a song is selected, each click adds or removes one (like the phones' selection
  mode; the order picked is the link order), and the selection bar sits at the bottom of the page.
  Dragging a linked song in a playlist brings its group along (`gatherGroup`, tested). PC albums are
  told apart by folder (`LocalMusic.albumIdFor`), covers are cached by album (`covers2`, md5 names).
  The folder scan reads tags on several threads and shows its progress in the sidebar.
- **Not on Windows yet** (see `PLATFORM_DIFFERENCES.md`): the system media overlay (SMTC), album-art
  link colors, tag editing, Missing Info, backups, the watch, casting.

## Windows app, Rust (`desktop-rs/`, Dec 2026)

A port of the Windows app to Rust, for less memory and CPU and a snappier feel. It is now the
Windows app (the Kotlin one is no longer built), but still installs as **"Linked Player (Rust
preview)"** (`LinkedPlayer-Rust-Preview.msi`) next to the Kotlin app; renaming it is an open
question in TODO.md. It reads and writes the same `%APPDATA%\Linked Player` files. Every problem
and decision of the port is in **`RUST_PORT_NOTES.md`** (read it first; add to it as you go).
Work happens on a `claude/…` branch; merging to `main` needs the owner's OK.

- **Stack:** Rust 2021, **Slint 1.19** (Fluent style; `ui/*.slint`, compiled by `build.rs`; drawn by
  the software renderer by default, Settings → Appearance → "Draw with the graphics card" switches
  to femtovg/OpenGL at the next start, prefs `rsGpuDrawing`; `SLINT_BACKEND` wins), libmpv through
  `libloading` (`mpv.rs`; `libmpv-2.dll` next to the exe, `libmpv.so.2` on Linux), `ureq` + rustls
  for HTTP, `lofty` for tags, `image` for covers, `windows-sys` for the dark title bar and media
  keys (`win32.rs`), `rfd` for folder pickers. `version` in `desktop-rs/Cargo.toml` is the version
  in About; BUILD comes from `GITHUB_RUN_NUMBER`, Last.fm keys from the env or `local.properties`.
- **Layout:** `src/core/` is the Rust port of `:core` (linked shuffle, sync format + merge + path
  matching, history parts, sync history, stats, duplicates, mirror, audio format, debug text; unit
  tests beside each, `cargo test`). Backend: `app.rs` (library state, favorites, playlists, links,
  settings), `player.rs` (queue + mpv), `subsonic.rs`, `sync.rs`, `lastfm.rs`, `local_music.rs`,
  `downloads.rs`, `artwork.rs` (cover workers, byte-capped cache), `equalizer.rs`, `offline.rs`,
  `store.rs` (JSON files + prefs), `debug_log.rs`. UI glue in `src/ui/` (`mod.rs` routes and the
  player bar, `pages.rs` every page as one lazy `Model`, `upnext.rs`, `stats.rs`, `settings.rs`,
  `dialogs.rs`). **Threading:** UI state lives on the window thread; background work goes through
  `runtime::bg_then`, changes are announced with `runtime::notify(changed::…)` bits and redrawn
  once per frame.
- **Testing in the cloud container:** `cargo test`; the app runs under Xvfb with
  `SLINT_BACKEND=winit-software` (apt: xvfb, libxkbcommon-x11-0, libmpv2, xdotool, x11-utils,
  imagemagick), driven with `xdotool` and checked with screenshots, against a made-up library in a
  temporary `APPDATA`. Windows itself is tested by a Claude session on the owner's PC that builds
  the branch and measures memory/CPU (`RUST_PORT_NOTES.md` → Measurements); it works on a copy of
  the data folder with sync off and Last.fm signed out.
- **CI:** job `windows-rs` (when `desktop-rs/` or `.github/` changed): `cargo test --release`,
  `cargo build --release`, libmpv from shinchiro: **one pinned build** (`MPV_TAG`, `MPV_FILE`,
  `MPV_SHA256` in the workflow; the file is checked with `sha256sum -c`), taken first from this
  repo's own release `libmpv-<tag>` (made by the first build after a new pin, since shinchiro's
  builds don't stay up); to update, change the three values. WiX 5 (`desktop-rs/installer/preview.wxs`,
  per-user, its own UpgradeCode: keep it) → `LinkedPlayer-Rust-Preview.msi`, carried in releases
  like the other apps with its own "Latest versions" row.

## Dependencies

All versions are in `gradle/libs.versions.toml`. Compose BOM 2026.11.01 (Material3, material-icons-extended), Room 2.8.5 (with KSP), activity-compose 1.9.3, core-ktx
1.15.0, Media3 1.5.1 (exoplayer, session, datasource, database), Guava 33.8.0-android, palette
1.1.0, jaudiotagger 3.0.1 (tag writing; `TagOptionSingleton.setAndroid(true)` and proguard
keep/dontwarn rules), sh.calvin reorderable 3.1.0 (drag to reorder; lazy lists only), play-services-wearable
20.0.1, androidx.browser 1.10.0 (Chrome custom tab for Last.fm sign-in).
Wear: wear compose material/foundation/navigation 1.4.0, lifecycle-runtime-compose 2.8.7,
kotlinx-coroutines-play-services 1.11.0, WorkManager 2.12.0, Tiles 1.6.2, ProtoLayout 1.4.2,
complications 1.3.0.

## Architecture

- **One activity** (`MainActivity`) hosting Compose. It connects a Media3 `MediaController` to
  `PlaybackService`. Helper extensions `playList`, `playNext`, `addToQueue` live there.
- **`AppViewModel`** holds the app state as Compose `mutableStateOf`: songs, albums, artists,
  genres, playlists, link groups, favorites (songs/albums/artists), sort orders, play stats,
  settings, downloads, snackbars (with Undo). Four areas live in their own classes, reached
  through the view model: `vm.lastFm` (`LastFmState`: sign-in, scrobble queue, loved tracks,
  import; `vm.lastFm.client` is the `LastFm` web client), `vm.server` (`ServerState`: connect,
  sync, qualities, cache), `vm.watch` (`WatchSettings`: what the watch copies/streams, sync,
  clear cache), `vm.loudness` (`LoudnessScan`). Each takes the view model for shared things
  (`showSnack`, `loadSongs`, `songs`, favorites).
  Settings live in SharedPreferences `settings`. Note: properties read during `init` must be
  declared before the `init` block (property initialisation order bit us once).
- **`PlaybackService`** is a Media3 `MediaLibraryService` (so Android Auto can browse). It owns the
  ExoPlayer, the EQ, ReplayGain/scanned leveling, sleep timer, A–B loop checks, preloading,
  Last.fm scrobbling and play counts, play history, and queue saving/restoring. The session
  exposes `SessionPlayer` (Cast.kt, a ForwardingPlayer): it falls back to the library length when a
  stream doesn't report one, and drives a DLNA device while casting. Service code that needs
  "is it playing / where is it" reads `sessionPlayer`, not the ExoPlayer.
- **Item resolution:** the app and Auto send `MediaItem`s with only a media id (the song id).
  `PlaybackService.resolve()` gives each its URI, in this order: a phone copy of a server song
  (`Dedup.phoneCopy`), a finished download, the stream (with a stable custom cache key), or the
  MediaStore URI.
- **Song ids:** phone songs use their positive MediaStore id. Server songs use **negative**
  FNV-1a hashes of their server id (`RemoteLibrary.isRemote(id) = id < 0`).
- **Library loading:** `MusicRepository.loadSongs` (MediaStore; skips paths containing
  `/Linked Player/`, the downloads folder) + `RemoteLibrary.songs` (cached server library), then
  `Dedup.merge` hides server songs that are also on the phone, then `Sorting` builds albums,
  artists and genres.
- **Navigation:** bottom tabs **Library, Stats, Server, Settings** and a **Search** button
  (`Ui.kt`, `Tab` enum; Search opens the Library's `search` route; since 2.1, same on the iPhone).
  Last.fm sign-in and options are a Settings page (`SettingsPage.LastFm`); the Last.fm history
  import is on the Stats tab (greyed out until signed in).
  Tabs keep their state via `rememberSaveableStateHolder`; tapping the current tab again returns
  to its root (`OnTabReselect`). Library has its own string-route stack with slide transitions
  (`LibraryScreen` in `LibraryUi.kt`). Routes: `songs`, `artists`, `albums`, `playlists`,
  `search`, `favorites` (Favorite Songs as a playlist page, `FavoritesPage`), `linked`, `missing`, `suggest/all|album:<id>`,
  `smart/most|recent|never|added`, `artist/<name>`, `album/<id>`, `playlist/<id>`.
  Now Playing is a full-screen overlay sliding up from the mini player.

### Source map (`app/src/main/java/com/linkedplayer/app/`)

| File | What's in it |
|---|---|
| `MainActivity.kt` | Activity, controller connection, queue helper extensions, `CrashLog.install` |
| `AppViewModel.kt` | App state and actions (library, favorites, links, playlists, downloads, settings) |
| `LastFmState.kt`, `ServerState.kt`, `WatchSettings.kt`, `LoudnessScan.kt` | The view model's Last.fm, server, watch and loudness-scan parts (`vm.lastFm`, `vm.server`, `vm.watch`, `vm.loudness`) |
| `LibraryDb.kt` | Room database for links, playlists and favorites (`LibraryDatabase`, `LibraryDao`, row entities), `LibraryData` (the one in-memory copy; writes in the background; moves the old `library` prefs in once; old JSON format for backups) |
| `Models.kt` | `Song`, `LinkGroup`, `Playlist`, `Album`, `Artist`, `Genre`, `MusicRepository`, `LibraryStore` (load/save API over `LibraryData`), `Song.toMediaItem()` |
| `Sorting.kt` | Theme/leveling enums, `SongSort`, `AlbumSort`, `nameKey` ("The " ignored), album/artist/genre grouping |
| `LinkedShuffle.kt` | Shuffle that keeps link groups together; smart mode spreads artists out |
| `QueueShuffle.kt` | Up Next shuffle toggle (reshuffle rest of queue / restore queued order); `QueueOrder` = the pure ordering logic (tested) |
| `Ui.kt` | Theme, `App` scaffold + tabs, mini player host, `SongRow`, artwork cache, group colors, Linked screen, Last.fm section, crash dialog, `openInBrowser` |
| `LibraryUi.kt` | Library tab: `LibraryNav`, route stack (`LibraryScreen`), `BackBar`, Library home |
| `LibraryCommon.kt` | What the pages share: `songActions` / `listQueueActions` / `selectionActions` menus, `SongMenu`, Play/Shuffle/Download buttons, `SearchField`, sort & filter (`SortFilterButton`), `SelectionBar`, playlist pickers |
| `SongsUi.kt`, `AlbumsUi.kt`, `PlaylistsUi.kt`, `BrowseUi.kt`, `TagEditUi.kt` | Songs page; Artists/Albums/artist/album/Downloaded pages; Playlists and a playlist; song lists (Favorites, smart, genre), Search, Genres; tag editors, `rememberTagSaver`, Missing Info |
| `NowPlaying.kt` | `PlayerUi` state, mini player, Now Playing (flat sliders, badges, ⋮ menu, swipe gestures), Up Next with History |
| `SettingsUi.kt` | Server tab, Last.fm tab, Settings categories (Appearance, Sound, Library, About), download file names dialog |
| `PlaybackService.kt` | Player service (see above) |
| `Remote.kt` | Subsonic client (`RemoteLibrary`: login token, sync, stream URLs, cover art), `StreamQuality`, `ArtLoader` |
| `StreamCache.kt` | SimpleCache + caching data source, deep-buffer load control, `Preloader` |
| `Downloads.kt`, `DownloadNames.kt`, `DownloadDialog.kt` | DownloadManager downloads, file-name templates, quality picker |
| `Dedup.kt` | Hide server copies of phone songs; `phoneCopy` map |
| `Metadata.kt` | `SongSource`, `SourceFilter`, `InfoField`, `MissingInfo` |
| `TagSuggest.kt`, `SuggestUi.kt` | Suggest missing tags (album siblings, file/folder names, MusicBrainz + Cover Art Archive) |
| `TagWriter.kt` | Writes tags/art into files with jaudiotagger via a cache copy and MediaStore write-back |
| `ArtworkUi.kt` | Artwork dialog (photo picker, iTunes Search API covers), `prepareArt` |
| `ArtColors.kt` | Palette colors from album art for link groups |
| `AudioInfo.kt` | Format/bit depth/sample rate/bitrate probing and quality tiers for the badge |
| `Equalizer.kt`, `EqualizerUi.kt`, `Peq.kt` | 10/15-band EQ on DynamicsProcessing (API 28+), presets, PEQdB/AutoEq/Equalizer APO import via RBJ biquads |
| `Loudness.kt` | EBU R128 loudness scanner (for songs without ReplayGain) |
| `FineVolume.kt` | Smooth volume: phone volume step + in-player trim |
| `LastFm.kt`, `LastFmConfig.kt`, `LovedMatcher.kt`, `PlayStats.kt` | Last.fm client (browser token sign-in + password fallback, scrobble queue, love), play counts |
| `PlayHistory.kt`, `SavedQueue.kt` | Listening history; saved queue for resume |
| `AutoLibrary.kt`, `ArtProvider.kt` | Android Auto browse tree; content provider serving art |
| `WearBridge.kt` | Data Layer RPC service answering the watch; also serves watch sync channels |
| `WatchRemote.kt`, `WatchRemoteUi.kt` | The watch's own playback seen from the phone: state from the watch, controls to it, the "Playing on your watch" bar and sheet |
| `WatchSync.kt` | What the watch copies (chosen playlists, Favorite Songs, favorite albums; prefs `watch`), the manifest JSON, and framed file sending (server MP3 320 via `StreamQuality.High`, else the phone file as is) |
| `Dlna.kt`, `LanServer.kt`, `Cast.kt`, `CastUi.kt` | Play on DLNA devices: SSDP discovery + SOAP control, the phone-side HTTP server the device fetches songs/art from, `Cast` UI state and `SessionPlayer` (the session's player; drives the device while casting), the "Play on" dialog |
| `PlaybackHealth.kt` | Per-song glitch counts (audio underruns, rebuffers, load errors) from an ExoPlayer `AnalyticsListener`, shown in the quality details dialog |
| `ServerSync.kt` | **Server sync** (1.63): favorites (songs/albums/artists), playlists (with their links, favorite flag, image), library links and colors, the play log and History, kept the same on every device through the server. One document (`SyncEnvelope`, :shared `LibrarySync.kt`) as the description of a hidden playlist `RemoteLibrary.SYNC_PLAYLIST`, encoded `IPS1:` + base64(raw DEFLATE(JSON)), written with form POST (`RemoteLibrary.writeSyncData`) and read back to check it was kept whole; `rev`/`writer` detect two devices writing at once (retry up to 3). Three-way merge (`SyncMerge.merge(base, local, remote)`) against the last synced state (`filesDir/sync_base.json`, per server+user). Songs are named by server ids (`SyncIds`: phone songs via `Dedup.serverCopyOf`, albums via `RemoteTrack.albumServerId`, artists by `nameKey`); songs without a server copy stay local only (kept on apply). Plays from other devices go through `PlayStats.addSyncedPlays` (counts + `PlayLog`); History via `PlayHistory.replaceFromSync` (+ `clearedAt`). Playlist images as 600 px JPEG base64 (`SyncArt`, cached per image version in `filesDir/sync-art`). Runs while the app is open: first library load, 30 s after a change (`LibraryData.onChanged`, `PlayStats.onPlayRecorded`, `PlayHistory.onCleared`), `MainActivity.onStop`, `onStart` if >1 min, after the Server tab's Sync now; toggle + status in the Server tab (prefs `sync`). |
| `BetterCopy.kt` | **Play the better copy** (1.67, same as the iPhone app 1.3; Server tab switch, prefs `better_copy`, on by default): a phone song whose file is compressed (read once by `AudioInfoReader.probeFile` in `scan`, run in the background after each library load, results remembered) and whose server copy (`Dedup.serverCopyOf`) is lossless streams the server copy instead, while `RemoteLibrary.currentQuality` is Original and there's a network. `streamIdFor` is the one check: `PlaybackService.resolve` (stream URI + cache key of the server id), `AudioInfoReader.read` (badge describes the server copy), Now Playing's source pill (Streaming, cache ring of the server id) and DLNA's mime all use it. `Song.source()` stays Device (library filters). |
| `Backup.kt` | Settings → Backup: one JSON file with the library (as the old `library` prefs entries, from `LibraryData.exportLegacy`), prefs `settings`, `plays`, `history`, `eq`, `watch`, `loudness` (typed entries), playlist images (base64) and the play log, plus `phoneSongs`/`phoneAlbums` (id → title/artist/album key) so `IdMatcher` can move phone ids to another phone's songs on restore; save/restore via the system file picker, restart after restore; weekly automatic backup into a chosen folder (SAF tree, persistable permission, file "Linked Player backup.json" replaced each time, `autoBackupIfDue` from `MainActivity`). Not included: server/Last.fm logins, downloads, caches |
| `NowPlayingWidget.kt` | Home-screen widget (RemoteViews; `res/layout/widget_now_playing.xml`, `res/xml/widget_now_playing_info.xml`): cover, title, artist, previous/play-pause/next as media-button broadcasts to Media3's `MediaButtonReceiver` (so it resumes the saved queue even when the app is closed), Shuffle favorites opens `MainActivity` with `ACTION_SHUFFLE_FAVORITES`. `PlaybackService` calls `update` on song/play-state changes (prefs `widget` keep the last state); `refresh` redraws (accent change) |
| `StatsUi.kt`, `StatsEngine.kt` | **The Stats tab** (2.1; `StatsScreen`, its own page stack: `period/<from>/<to>/<label>`, `entity/<Song|Artist|Album>/<key>`): Month / Year / All Time, Linked Player or Everything (with Last.fm); a recap card (plays, time, top artist and song), a bar chart you drag across (`PlaysChart`, Canvas; tap a bar for that day/week/month's top lists), top songs/artists/albums each opening a page (plays over time, first/last play, Linked vs elsewhere ring, its top songs/albums), Listening Habits (weekday × hour heat map, busiest day, streaks), New to You (artists first heard in the period), One Year Ago Today, Recent Plays, and the Last.fm import. Numbers from `StatsEngine` (pure, tested in `StatsEngineTest`; the iPhone's `StatsEngine.swift` is the same) over `CombinedStats.Play`s (app plays from `PlayLog`, `filesDir/playlog.csv`, written by `PlayStats.recordPlay` from the phone and watch; joined with the Last.fm history for Everything) |
| `ScrobbleHistory.kt` | **Combined stats with Last.fm** (1.64): `ScrobbleHistory` imports the whole Last.fm history (`LastFm.scrobblesSince`, `user.getrecenttracks` 200 a page with `from`, incremental after the first; `filesDir/lastfm_scrobbles.tsv`, prefs `lastfm_history`; reset when the Last.fm user changes; `vm.lastFm.updateHistory()`). `CombinedStats.join` marks a scrobble as from Linked Player when a `PlayLog` play started within 5 s (the app scrobbles with the play's start time; one play claims one scrobble) and adds app plays never scrobbled; `compute` gives plays, % in Inorder, artists, top songs/artists/albums by name (with app counts and the matched library song via `LovedMatcher`), recent plays. Listening Stats has a Linked Player / Everything switch when signed in (tested in `CombinedStatsTest`). **Built for huge histories (1.66, after a freeze):** the import fetches 4 pages at a time with a fixed `to`, retrying Last.fm's rate-limit errors; `read` streams the file and shares repeated strings; `join` normalizes each name once (cached) and stores the keys on each `Play`; `compute` binary-searches the period start and counts in one pass; and `StatsUi` does all of it in `produceState` on background dispatchers (never in composition). The iPhone's `StatsView` does the same. **Shared through the server (1.68):** the history is imported from Last.fm once for all devices: `HistoryShare` (:core) cuts it into parts of 25,000 (oldest first), each packed `IPH1:` + base64(DEFLATE(JSON)) (`ServerSync.pack`) as the description of a hidden playlist "Linked Player Last.fm history (part N)" (`RemoteLibrary.playlistsNamed` / `playlistComment` / `writePlaylistComment`). `updateHistory` first takes the parts from the server when this device has none (`fetchFromServer`, same Last.fm user only), then asks Last.fm only for newer scrobbles, then uploads the parts it has more of than it last uploaded (`shareToServer`, prefs `lastfm_history/shared`). Same on the iPhone (`LastFmClient.fetchSharedHistory` / `shareHistory`). |
| `WearNodes.kt` | The phone's one way to find watch nodes and send them messages/requests (`all`, `nearest`, `message`, `request`) |
| `AlphabetIndex.kt`, `AddMusicUi.kt`, `Search.kt`, `Motion.kt`, `Loop.kt`, `SleepTimer.kt`, `CrashLog.kt` | A–Z bar, playlist Add Music picker, search index, press/bounce animations + composition locals, A–B loop, sleep timer, crash report |

Wear module (`wear/src/main/java/com/linkedplayer/app/wear/`):

| File | What's in it |
|---|---|
| `PhoneNode.kt` | The watch's one way to reach the phone (`id`, `request`, `message`) |
| `PhoneLink.kt` | Remote-mode requests to the phone (browse, play, control, state, art) |
| `WearActivity.kt` | Navigation (home, library pages, Now Playing, queue, remote mode); `EXTRA_OPEN` handling from the Tile/complication |
| `WatchUi.kt` | Home ("Now playing", "Library", "Shuffle all", "Stream from server", "Control phone", sync status), library pages, watch Now Playing, `WatchQueueScreen` (Up Next + "Radio from this song"), `WatchPlayer` controller wrapper |
| `WatchLibrary.kt` | `library.json` + `files/music/<id>.<ext>` + `files/art/<albumId>.jpg`; `WServer` (stream/cover/similar URLs); `WatchShuffle` (thin wrapper over shared `linkedShuffle`); `watchRadio` |
| `WatchSyncer.kt` | The sync itself (manifest, outbox flush, copying files from the server over Wi-Fi or from the phone channel); used by `SyncService` and `NightlySyncWorker`. Since watch 1.13: 3 songs at a time from the server (phone-channel fallback one at a time, `phoneLock`), covers 4 at a time; songs the manifest marks `r:1` download with `WServer.rawUrl` (`format=raw`, no converting: the phone's `WatchSync.copyAsIs` = server file MP3/AAC/Ogg/Opus ≤ 330 kbps, also used by `writeSong`); a file already there under another type is renamed, not copied again |
| `SyncService.kt` | Foreground dataSync service running a `WatchSyncer` + `SyncState` |
| `NightlySyncWorker.kt` | WorkManager periodic work (every 4 h, only while charging on unmetered network) so the watch is up to date in the morning; scheduled from `WearActivity.onCreate` (KEEP) |
| `LinkedTile.kt` | Wear Tile: what's playing, play/pause + next (handled in `onTileRequest` via `lastClickableId`), Shuffle favorites chip |
| `ShuffleComplication.kt` | Watch-face complication (short text / monochrome image) that opens Shuffle favorites |
| `WatchPlayerService.kt` | Media3 `MediaSessionService`; `setSuppressPlaybackOnUnsuitableOutput(true)` so music waits for Bluetooth headphones; counts plays with shared `countsAsPlay` |
| `WatchCache.kt` | Stream cache (`SimpleCache`, LRU) + shared `SwitchingDataSource` |
| `Outbox.kt`, `PhoneReport.kt`, `WatchListener.kt` | Queued favorites/plays for the phone; state pushes to the phone; phone → watch messages (sync now, clear cache, state/control requests) |

Shared code: `:core` (`core/src/commonMain/kotlin/com/linkedplayer/shared/`, also used by the
iPhone and ported to Rust in `desktop-rs/src/core/`) has `LibrarySync.kt` (the server sync format
`SyncData`/`SyncEnvelope` with kotlinx.serialization, `SyncJson`, and the three-way `SyncMerge`;
tested in `LibrarySyncTest`), `LinkedShuffleCore.kt` (`linkedShuffle` generic over the song type,
`nameKey`, `songCount`, `playCount`, `countsAsPlay`), `LinkedStart.kt`, `ScrobbleRules.kt`, and
more. The Android library `:shared` (`shared/src/main/java/com/linkedplayer/shared/`) has
`WearProtocol.kt` (`WearPaths` = every Data Layer path, `Framing` = the 64 KB block channel
format), `SwitchingDataSource.kt` (cache for http(s), plain source for local files).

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
  buttons, "Continue Playing · From <playlist>" with Save as playlist, then the queue (drag,
  remove). **History** sits above that (scroll up; last 500 songs played ≥10 s, tap to replay,
  Clear). Letting go between History and the queue snaps back to the queue (2.2, both apps:
  `snapshotFlow { isScrollInProgress }` on Android, `onScrollPhaseChange` on the iPhone). The ⋮ menu no longer has Up Next. The volume bar is thinner and dimmer than progress.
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

**Wear OS app** (`:wear`, see `WEAR_SETUP.md`; no longer updated or built since Dec 2026, described as it was)
- Home: Now playing (watch), Music on watch, Shuffle all, Control phone, Sync now (status).
- **Plays on its own** through Bluetooth headphones: synced music from the phone (Settings →
  Watch on the phone: Favorite songs, Favorite albums, chosen playlists; playlist ⋮ "Copy to
  watch"). Server songs arrive as MP3 320 (server-converted); phone-only songs as their own file.
  Library pages Favorite Songs / Playlists / Albums / Artists / Songs, linked-aware Shuffle and
  Smart shuffle (`WatchShuffle`, playlist links first), Now Playing with crown volume and a
  "Connect headphones" prompt. Syncs when opened (if last sync >10 min ago or the phone asked).
- **Sync protocol** (watch pulls, Data Layer `ChannelClient`): `/linked/watch/manifest` → JSON
  `{songs:[{id,t,a,al,aa,aid,d,n,x}], playlists:[{id,name,songs,groups}], favorites,
  favoriteAlbums, groups, smartShuffle}`; `/linked/watch/file/<songId>` → the file. Both framed as
  [int length ≤ 64 KB][bytes]… then 0 (complete) or -1 + writeUTF(reason) (failed). The phone ends
  a transfer by closing its output stream, never the channel (that can drop data in flight); the
  watch closes the channel after reading. Settings → Watch shows the phone's last sync note
  (`WatchSync.lastEvent`). Covers via the existing `/linked/art`
  request. Phone → watch `/linked-watch/sync` message asks it to sync.
- **Streaming on the watch** (needs Tailscale Funnel): Settings → Watch on the phone has "Server
  address for the watch" (`WatchSync.watchServerUrl`, default = the phone's address if it's an
  https …ts.net one). The manifest then adds `server {url,u,t,s}` (the phone's Subsonic token),
  `catalog` (every other server song, with `sid`/`ca`), all playlists (`synced` flag), all
  favorites. The watch lists copied + streamable songs (cloud icon), streams MP3 320 via
  `WServer.streamUrl`, fetches covers via `coverUrl`, has a "Stream from server" switch on its
  home screen (`WatchLibrary.streamingOn`), and the sync downloads copied songs straight from
  the server over Wi-Fi (`requestNetwork` TRANSPORT_WIFI), falling back to the phone channel.
- **Favorites and scrobbles from watch playback**: a star in the watch's Now Playing
  (`WatchLibrary.setFavorite`, shown at once); `WatchPlayerService` counts a play at half the song
  or 4 min (>30 s). Both go into `Outbox` (prefs `outbox`, survives restarts) and are sent to the
  phone when reachable (after each change, at sync start before the manifest, on app open) as
  `/linked/watchfav` `[{id,on}]` and `/linked/watchplays` `[{id,t,a,al,d,ts}]` in batches of
  150; the phone (`WearBridge`) saves favorites + Last.fm love, records play counts, History and
  queues scrobbles with the original start time. Items stay queued until the phone answers "ok".
- **Phone controls the watch**: the watch player pushes its state on changes (`PhoneReport`,
  message `/linked/watchstate` JSON `{has,id,t,a,playing,pos,dur,at,fav,index,queue:[ids from the
  playing song]}`; `has:false` when its player stops). The phone (`WatchRemote`, via
  `WearBridge.onMessageReceived`) shows a "Playing on your watch" bar above the mini player
  (`WatchBar`, while playing or paused <15 min) and a sheet (`WatchRemoteSheet`: cover, progress,
  prev/play/next, favorite, Up Next on watch with tap-to-jump). Controls are requests
  `/linked-watch/state` and `/linked-watch/control` (`toggle|next|prev|fav|jump:<n after
  current>`) answered by the watch's `WatchListener` with the new state.
- **Up Next on the watch**: queue button in the watch's Now Playing → `WatchQueueScreen`.
- **Stream cache on the watch** (`WatchCache.kt`): Media3 `SimpleCache` in files/stream-cache, LRU,
  size from the phone (Settings → Watch: 500 MB default / 1 GB / 2 GB, sent as `cacheMb` in the
  manifest, applies when the watch player next starts); streams use custom cache key
  `watch:<sid>`; local files bypass the cache (switching data source). Watch song lists: note =
  copied, filled cloud = streamed and saved, outlined cloud = stream only. Phone → watch message
  `/linked-watch/clearcache` empties it.
- Remote mode ("Control phone"): Now Playing with blurred art, progress ring, play/pause/skip,
  favorite, crown = phone volume; browse library pages and play (shuffle keeps links).
  Installed via adb wireless debugging.

**Settings tab**: Appearance (Light/Dark/Match phone; **accent color**: `AccentChoice` Red default,
Pink, Orange, Green, Teal, Blue, Indigo, Purple = app icon #AF52DE; `Accent` object, prefs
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
from the library (`localRadio`). Linked groups are added whole and in order. The watch has the
same from its Up Next ("Radio from this song", streaming only).

**Listening Stats** (the Stats tab) and **Save Up Next as a playlist** (button
in Up Next's header: the playing song and everything after it become a new playlist).

**Home-screen widget** and, on the watch, a **Tile** and a **complication** (see the source maps).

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
  `PlaybackService.onSetMediaItems` expands these.
- **Watch ↔ phone** (`WearBridge`, Data Layer `MessageClient.sendRequest`, paths `/linked/…`):
  `browse` (JSON `{id, offset}` → `{items, total}`, 60 per page because messages are ~100 KB max),
  `play` (item id), `control` (`toggle|next|prev|fav|volup|voldown`), `state`, `art` (song id →
  JPEG), `watchfav`, `watchplays` (see the Wear OS app section). Phone side is declared with the `REQUEST_RECEIVED` intent filter.
  **All paths are constants in `WearPaths` (`:shared`)**: use them, never string literals, on both
  sides. The phone's manifest intent filters must list the same paths.

## Gotchas learned the hard way

- Android's regex engine (ICU) needs `}` and `]` escaped in patterns that work on desktop JVM
  (`\{(\w+)\}`); an unescaped one crashed the Server tab.
- `SongRow` takes `trailing` before `modifier`; callers pass `trailing = …` by name.
- Declare view-model properties used in `init`/`loadSongs` before the `init` block.
- Snapshot-state reads/writes from the playback service happen in the same process (no
  `android:process`), which several objects rely on (`Downloads.states`, `QueueShuffle`,
  `PlayHistory`, `FineVolume`, `WearBridge.onFavoritesChanged`).
- Android 10 and older don't report genre from MediaStore; MissingInfo skips genre there.
- Converted (transcoded) Subsonic streams have no length unless `estimateContentLength=true`;
  the extractor uses constant-bitrate seeking and the session falls back to library lengths.
- A download that finishes while the app is closed is re-checked in `Downloads.localUri`.
- Tag edits on Android 11+ need `MediaStore.createWriteRequest` consent (see `rememberTagSaver`).
- `WearBridge` (a short-lived `WearableListenerService`) must build its `MediaController` with the
  **application context** and only touch it on the main thread. One built with the service's own
  context was unbound by Android when the service stopped, and releasing it later crashed the app
  ("IllegalArgumentException: Service not registered", 1.48).
- Data Layer: messages/requests are ~100 KB max; channel data must be framed (`Framing`), the
  sender closes only its *output stream* (closing the channel can drop data still in flight), and
  the receiver closes the channel after reading. A single 256 KB-max read of the manifest broke
  sync once.
- Song ids for the same music can change meaning: a server song hidden because the phone has a
  copy is shown as the phone song. Look songs up with `vm.songById` / `vm.songsFor` (they map a
  hidden server id to its phone copy via `Dedup.canonical`) instead of building your own
  `associateBy { it.id }` maps, and compare queue ids through `Dedup.canonical`.
  `AppViewModel.adoptPhoneCopies` moves favorites/links/playlist entries over after each load.
- **Server sync must never wipe a playlist** (Nov 2026: the owner's 400+ song playlist, mostly
  streamed songs, ended up with 83 on both phones; cause not proven, the leading suspect being
  server song ids that changed, after which only the phone files still resolved). Since 1.70 /
  iPhone 1.5: `SyncMerge.guardRemovals` ignores removals by one side of more than 20 songs and more
  than a quarter of a playlist (or of Favorites), and playlists always merge song by song
  (`alwaysCombine`); playlists say "N songs can't be found" instead of hiding them; the iPhone
  doesn't sync before its own library has loaded (`AppModel.libraryReady`). The watch never writes
  playlists (it only sends favorites and plays).
- The "counts as a play" rule (>30 s long, half or 4 minutes played) is `countsAsPlay` in
  `:shared`; play counts, Listening Stats, scrobbles and watch plays all use it.
- Favorites reach Last.fm only through `LastFm.loveIfWanted` (checks the setting and sign-in).
- Library data goes through `LibraryStore` / `LibraryData` only: one shared copy in memory, so
  the player, Auto and the watch bridge see a change the moment it's made; the database write
  follows on a background thread. Something that must be on disk before the process ends (backup
  restore, which restarts the app) uses `LibraryData.replaceAllNow`. Adding a column means a Room
  migration (bump `version` in `@Database` and add a `Migration`), or users lose their links.
- Backups keep the old JSON shapes on purpose (any backup restores in any version). Phone ids
  are matched by title/artist/album through `Dedup.matchKey` (same matching as hiding copies);
  an old id that now belongs to a different song is parked on an unused id rather than reused.
- Wear Tiles: a click with `LoadAction` comes back as `requestParams.currentState.lastClickableId`
  in `onTileRequest`; act on it there (on the main thread for the player) before building the layout.
- iPhone: `AppModel` is `@Observable`, so its `didSet`s also run while `init` loads the settings.
  One must never reach `Player.shared` (or anything else that reads `AppModel.shared`) during
  `init`: `AppModel.shared` isn't made yet, Swift's one-time setup is entered twice and iOS closes
  the app at launch (iPhone 2.21, build 107, via `leveling`). Guard such calls with `loaded`.
- The widget's buttons are broadcasts to `androidx.media3.session.MediaButtonReceiver` (declared
  in the manifest); that is what lets them start the service and resume when the app is closed.

## Not yet verified on a device

Recently added and only build-tested: **the whole iPhone app** (iPhone 1.0, never run on an iPhone
yet), the `:core` module move (1.65), Last.fm combined stats (1.64), server sync (1.63; whether Navidrome keeps a large playlist
description whole is checked at run time), the 1.62 toolchain and library upgrade (AGP 9, Kotlin 2.4,
Compose 1.13, Room 2.8, Wear services 20, Browser 1.10, reorderable 3), backup/restore and automatic backup, song radio, the
home-screen widget, the watch Tile/complication/overnight sync, Listening Stats, Save Up Next,
the :shared module refactor (1.59), the Room library database and its migration from prefs,
backup restore onto a different phone, the view-model/LibraryUi split (1.61), standalone watch playback + sync, DLNA casting (HiBy R1), Wear OS remote, Android Auto browsing/voice, MusicBrainz
suggestions (the build environment couldn't reach musicbrainz.org), Last.fm browser sign-in,
resume-where-you-left-off, history, Add Music picker, download quality dialog, duplicate hiding,
A–Z bar, stream-length fix. Ask the owner for crash details (the in-app crash dialog's
"Copy details") or specifics when something misbehaves.

## Other docs in the repo

- `README.md`: feature overview and setup.
- `SERVER_SETUP.md`: Navidrome + Tailscale on Arch Linux without a web browser (pacman, the
  ProtectHome override, setfacl, `tailscale serve`, optional **Tailscale Funnel** public https,
  CLI user creation, scanning, troubleshooting).
- `IOS_SETUP.md`: setting up SideStore on an iPhone from Windows (iTunes from Apple, iloader →
  Install SideStore, LocalDevVPN, trust + Developer Mode, 7-day refresh, free-account limits of 3
  apps / 10 App IDs a week, installing an `.ipa`, troubleshooting). Written ahead of an iOS app
  (Nov 2026): the owner wants an iPhone-only version (no CarPlay, no Apple Watch), leaning
  towards Kotlin Multiplatform sharing the Android app's logic.
- `PLATFORM_DIFFERENCES.md`: **what the iPhone app does differently from the Android app** (left
  out, works differently, how it's built, open questions). Read it before touching either app's
  features; when adding a feature to one app, add it to the other or record it there.
- `WEAR_SETUP.md`: installing the watch app with adb wireless debugging from a Windows PC
  (Platform-Tools zip in `C:\platform-tools`, PowerShell `.\adb`), with troubleshooting.

## Added in Android 2.8 / iPhone 2.3 / Windows 1.2 / watch 2.1 (Dec 2026)

- **Libraries:** Media3 1.11 (was 1.5.1), AGP 9.5.3, Gradle 9.9.2, org.json 20260814,
  download-artifact 8 (the Dependabot PRs, tested on the branch first).
- **Song menus** use one order on every page and app: (Remove from playlist), Add to playlist,
  Play next, Add to queue, Favorite, Start radio, Download, Go to album, Go to artist (Edit info
  last on Android). Icons by label: Android `menuIcon` (LibraryCommon.kt), Windows `menuIcon` +
  `IconContextMenu` (a custom `ContextMenuRepresentation`).
- **Linked groups play from the top:** `LinkedStart.arrange` (Android, `MediaController.playList`
  with library groups from `LinkedStart.libraryGroups`, kept by `AppViewModel.groups`), iPhone
  `LinkedStart` in `Core/LinkedMoves.swift` (`Player.play`), Windows `LinkedBlocks.arrange`
  (`Player.play`). Tested.
- **One drag handle per linked group:** playlists render each linked run as one lazy item
  (`LinkedMove.blocks` Android, `LinkedBlocks` Windows); iPhone uses `.moveDisabled` on all but the
  first song and `LinkedMove.move` (Swift) moves the whole block.
- **Group colors:** gray (#8E8E93) for black-and-white covers (`ArtColors.GRAY`,
  `GroupColors.gray`, `GroupArtColors.GRAY`); color picker with cover colors, presets, wheel and hex
  (`GroupColorPicker.kt` Android, `GroupColorSheet.swift`, desktop `GroupColors.kt`). Windows got
  album-art link colors (Settings → Linked Songs). Linked page sections fold (prefs
  `linkedCollapsed` on each app).
- **Daily Last.fm history check:** `refreshIfDue` (Android `LastFmState`, called from
  `MainActivity.onStart`; iPhone `LastFmClient` on launch/foreground; Windows hourly loop in
  `App.start`), only once the history has been imported.
- **Android only (asked about the others in TODO.md):** `Offline.kt` (offline mode, Server tab,
  automatic with no network; `Offline.canPlay` filters pages and `playList`/`playNext`/`addToQueue`,
  dims rows), EQ per output (`EqSettings.perDevice`, `OutputDevice.kt`, prefs `eq/devices`), linking
  from Up Next (long-press in `UpNext`, gathers them in the queue).
- **Path matching:** `SyncData.paths` (server id → path) and `SyncMerge.mergeKeepingPaths` (:core,
  tested) rename songs whose server id changed by their path before merging; every app passes the
  server's current id → path map (Android `RemoteLibrary.currentPaths`, iPhone `Song.serverPath`,
  Windows `Song.serverPath`). Android also keeps `filesDir/server_ids.txt` (every server id seen) so
  `SyncIds.songKey` still names a song whose id vanished. `tools/check_music_names.py` audits the
  server's file names (format `Lossless/Artist/YYYY - Album/NN - Title`, multi-disc albums
  `D-NN - Title` on every track, one-disc albums never; SERVER_SETUP.md → Checking file names);
  `--changed` checks only albums changed since its last run (state file keeps still-flagged
  folders), `--notify URL` posts to ntfy. `tools/check-music` (bash wrapper, settings in
  `~/.config/linked-player/check-music.conf`) runs it; `tools/watch-music` (inotifywait, 60 s quiet
  debounce) runs it after uploads as the user service `tools/systemd/music-name-watch.service`;
  `tools/windows/Check music.bat` runs it over SSH from the owner's PC (uploads were FileZilla SFTP);
  `tools/windows/Check music on this PC.bat` runs it on the PC's own Lossless folder with `--html … --open`
  (a browser report; `library_root` accepts Lossless itself, its parent, or any folder of Artist folders);
  since Dec 2026 it runs `--serve`: `tools/music_fix.py` serves the report on 127.0.0.1 (key in the page,
  Host checked) with Rename/Fix buttons (renames via temp names, no overwrites; tags via mutagen), Undo
  and a changes log; each fix re-derives the change from a fresh `check_folder` of that album;
  `tools/windows/Upload music.bat` mirrors the PC's Lossless folder to the server with WinSCP
  (`synchronize remote -delete -criteria=time,size`, preview + y/n first; SERVER_SETUP.md →
  Uploading music from Windows).
  **Music Tools** (Dec 2026, `tools/music_tools.py`, started by `tools/windows/Music Tools.bat` with
  pythonw, or the desktop shortcut it makes; icon `tools/windows/music-tools.ico`): one window for
  all of these. A `ThreadingHTTPServer` on 127.0.0.1 (key in the page, Host checked) shown in Edge
  `--app` mode; pages Check & fix (`music_fix.Library` + the report in an iframe, same `/api/fix`),
  Upload (rsgain, then a WinSCP `-preview` through a `/script=` file, parsed by `parse_preview`,
  then the real sync with progress from its `| 100%` lines), Server check (`ssh -o BatchMode=yes`),
  Settings (`%APPDATA%\Linked Player\Music Tools\settings.json`, first read from the .bat files'
  `set` lines). One job at a time (`Job`: output lines polled by the page). It stops 8 s after the
  page's `pagehide` beacon or 3 min without a request, never during a job; `running.json` lets a
  second start open the running one.
- **Watch 2.1:** Favorite Songs at the top of Playlists, letter headers on Songs/Artists, Up Next
  with the playing song, Shuffle (rest of the queue, links kept) and Repeat.

## Added in Android 2.16 / iPhone 2.15 / Windows (Rust) 2.1.0 (Dec 2026)

- **Removals by hand survive a sync:** `SyncData.removed` (`SyncRemoval(list, song, at)`, list =
  playlist id or `SyncData.FAVORITES_LIST`) records songs taken out of a playlist or Favorite Songs
  by hand, kept 30 days (`REMOVAL_DAYS`) while the song stays out. `SyncMerge.guardRemovals` only
  puts back removals nobody recorded (the safety net against devices that can't see songs).
  Recorded by Android `HandRemovals.kt` (`filesDir/sync_removed.json`), iPhone `HandRemovals`
  (Sync.swift, `sync_removed.json`), Windows `App::note_removed` (`sync_removed.json`). Tested in
  `LibrarySyncTest` and `sync_tests.rs`.
- **Last.fm errors, one rule:** `ScrobbleRules` (:core, Rust `core/scrobble_rules.rs`): 9 → sign out,
  keep the queue; 8/11/16/29 (busy) and 4/10/13/14/15/26 (the app refused) → keep everything, try
  later; anything else → send the batch again one by one, drop only a single scrobble still refused
  (logged). Scrobbles Last.fm accepts but ignores are logged with `ignoredReason`. Android
  `LastFm.flush`, iPhone `LastFmClient.flush` (`LastFmError` carries the code), Windows `flush_now`.
- **Queuing keeps linked groups:** `LinkedStart.withGroups` (selected songs bring their groups);
  song menus offer "Add just this song to queue" for a linked song.
- **Sleep timer "End of linked group":** `LinkedStart.stopsAfter(current, next, group)`; Android
  `SleepTimer.endOfGroup` (checked in `PlaybackService.runSleepTimer` through
  `pauseAtEndOfMediaItems`), iPhone `Player.sleepAtEndOfGroup`, Windows `sleep_at_end_of_group`.
- **Play from here:** a linked song that isn't its group's first gets it in its menu; plays the
  list from that song without `LinkedStart.arrange` (Android `playList(…, groups = emptyList())`,
  iPhone `Player.fromHereOnce`, Windows `player::play_from(…, false)`).
- **Server tab pages:** Android `ServerPage` (Sync, Streaming, Downloads, Song cache, Phone songs,
  Server status) like `SettingsPage`; iPhone NavigationLinks (`ServerSyncView`, `StreamingView`,
  `SongCacheView`, `IPhoneSongsView`); Windows tabs on `ServerPage` (settings.slint).
- **Windows hover labels:** `Tip` global (widgets.slint), set by `IconButton`/`QueueToggle` after
  550 ms of hover, drawn last in `AppWindow`; give every icon-only button a `tooltip`.

## Added in Android 2.17 / iPhone 2.16 (Dec 2026, from Windows 2.2/2.3)

- **Scrobble timing** (Settings → Last.fm, all three apps): `countsAsScrobble` and `ScrobbleChoices`
  (:core, tested in `ScrobbleRulesTest`); Android `ScrobbleTiming.kt` (checked in
  `PlaybackService`), iPhone `LastFmClient.scrobbleDue`, Windows `counts_as_scrobble`. Play counts
  and Stats keep `countsAsPlay`.
- **Songs that can't be found:** tapping "N songs can't be found ›" on a playlist lists them (names
  from a play matched to its scrobble within 5 s, then `getSong` on the server) with Remove,
  Replace (same title + artist in the library) and Remove All: Android `MissingSongs.kt`
  (`vm.replaceInPlaylist`), iPhone `MissingSongsView.swift` (`AppModel.replaceInPlaylist`).
- **Playlist search box** (Android `Song.matches` in PlaylistsUi.kt, iPhone `.searchable`).
- **Stats** brings the Last.fm history in by itself once per run when signed in with none
  (`LastFmState.importIfMissing`, iPhone `LastFmClient.autoImportTried`).
- **Now Playing:** "Playing from <playlist>", a play count pill, play/pause the same size as
  previous/next, and `LinkedGroupStrip` (the playing song's group; tap one to jump in the queue).

## Added in Android 2.18 / iPhone 2.17 / Windows (Rust) 2.4.0 (Dec 2026)

- **Linked group names:** `SyncGroup.name` (:core, Rust `SyncGroup.name`; omitted when unset, so older
  apps just ignore it) and `LinkGroup.name` on every app (Android: Room column `link_groups.name`,
  database version 2 with `MIGRATION_1_2`; backups write `name`). The merge takes songs from this
  device and color/name from whichever side changed them. No name = the automatic one,
  `LinkedNames.auto` ("A → B", "A → … → C"; Rust `core::linked::auto_name`); `LinkedNames.matches` /
  `group_matches` is the Linked page's search (group name, song titles, artists). Rename: Android
  `RenameGroupDialog` (Ui.kt, also from a playlist's Linked list), iPhone `LinkedView` alert, Windows
  `dialogs::rename_group` (the page's filter box is reused, `page-filter-hint`). Tested in
  `LinkedNamesTest`, `LibrarySyncTest`, `linked.rs` and `sync_tests.rs`.

## Back keeps your place (Android 2.19 / Windows 2.4.1, Dec 2026)

- Android: `LibraryScreen` and `StatsScreen` wrap each page in `SaveableStateProvider(pageKey(path))`
  (a `rememberSaveableStateHolder`), so `rememberLazyListState` and other `rememberSaveable` state
  come back on Back; `goBack` / tab reselect `removeState` the pages they leave. Windows: `open`
  saves the page's `page-scroll-y` (kept by `ListPage`) and search text in `State.places`; `back`
  hands it to `rebuild_page` via `returning`. The iPhone's NavigationStack keeps earlier pages alive.

## Audit (Android 2.20 / iPhone 2.18 / Windows 2.4.3, Dec 2026)

`AUDIT.md` lists what was checked, fixed and left. Rules that came out of it:
- Sync must name a device's own song even while it's missing: Windows `sync_keys.json`, Android
  `filesDir/sync_phone_keys.txt` remember each local song's last server id.
- A saved file that can't be read is kept as `<name>.unreadable-<time>` and never silently
  replaced (Windows `store::load_checked`, iPhone `Files.loadChecked`); a damaged library also
  drops `sync_base.json` so the next sync takes the server's copy instead of sending an empty one.
- Tapping History plays the song next and keeps the queue on every app.

## Linked group progress bar (Android 2.21 / iPhone 2.19 / Windows 2.5.0, Dec 2026)

- While a linked group plays, Now Playing shows a second bar under the group strip: one piece per
  song (as long as the song), filled as the group plays, the group's time played and left; dragging
  it seeks across the group (another song only when it's in the queue next to the playing one).
  Numbers: `GroupProgress` (:core, tested in `GroupProgressTest`; Rust `core::linked::group_*`).
  Android `GroupProgressBar` (NowPlaying.kt), iPhone `GroupProgressBar` (NowPlayingView.swift,
  `Player.jump(toIndex:at:)`), Windows `refresh_group_bar` / `np-group-pieces` (shell.slint,
  `player::jump_to_index_at`).
- iPhone fixes: Now Playing ignores the keyboard's safe area (a keyboard left up behind the full
  screen cover squashed it into the top; the mini player also puts the keyboard away first, and the
  debug log notes a squashed layout), and Up Next keeps asking to scroll to the queue while it slides
  in (one early `scrollTo` was ignored, so it opened at the top of History).
- The bar covers only the group's songs queued one after another around the playing one, in the
  group's order (all or some): `GroupProgress.queueRun` (:core, tested; Rust `core::linked::queue_run`,
  iPhone's Swift copy `queueRun` in NowPlayingView.swift), and is labelled with the group's name
  (`LinkedNames.shown`). The queue keeps played songs, so going back within the group keeps it.
- **Smart Shuffle leans towards what you haven't heard in a while** (all three apps; reworked in
  Android 2.22 / iPhone 2.20 / Windows 2.5.1 for long playlists reshuffled every 100-200 songs):
  `linkedShuffle(…, lastPlayedSec)` → `ShuffleFreshness.order` (:core, notes there; Rust `fresh_order`
  in shuffle.rs). Weight = 1 + 1000·r⁶, r = the share of the list heard more recently (rank, not days,
  so it works at any amount of listening); weighted draw u^(1/w); artists spaced while the list is
  built (an artist with k of n blocks waits n/(2k) places). Tuned by simulation: 1000 songs, 150 per
  shuffle → all heard after ~12 shuffles (7 is the minimum; a plain shuffle ~38). Stronger weights
  went faster but brought the same songs back together. The first version (months since the last
  play, artists' start pulled forward) barely helped heavy listening and squeezed big artists out
  of short runs. Without play times Smart Shuffle is the old one exactly (Auto, radio). Tested in
  `ShuffleFreshnessTest` and shuffle.rs. Android passes `playStats[id].lastPlayed`, iPhone
  `AppModel.lastPlayed`, Windows `App.last_played`.
- **Reordering without accidental taps:** Android `DragHandle` (LibraryCommon.kt, 44 dp × row height;
  invisible on a linked group's other songs) and `DragGuard` (row taps ignored during and 0.5 s after a
  drag); Up Next rows show `GroupBar`s. iPhone playlists and Favorite Songs move songs only in Edit
  (`.onMove(editing ? … : nil)`, the toolbar button reads Edit); Up Next rows are keyed by song + copy
  (`queueEntries`, not by place, which made reordering flicker) and ignore taps 0.6 s after a drop.
- Windows: the page's round Shuffle (and the Shuffle pill) shows `Ui.hero-shuffle` (0 grey, 1 accent,
  2 sparkle) when the queue came from this page (`Player.from_page`, set by `mark_page_playing`; a
  restored queue matches by playlist id) and cycles like the player bar (`cycle_shuffle`); otherwise
  the first click starts the page shuffled.
- iPhone link bars stop short with rounded ends at a group's first and last song (`LinkBar`,
  `LinkBarBackground(first:last:)`; `SongRow(around: neighbors(list, i))`, `QueueRow(barFirst:barLast:)`),
  so two groups next to each other don't run together; Android (`GroupBar` joinTop/joinBottom) and
  Windows (`cap`) already did.

## Volume leveling from the server (Android 2.23 / iPhone 2.21 / Windows 2.5.2, Dec 2026)

- Navidrome reports the ReplayGain tags it read with each song (OpenSubsonic `replayGain`:
  `trackGain`, `albumGain` in dB); it doesn't measure loudness itself. Every app keeps them
  (Android `RemoteTrack.trackGain/albumGain`, parsed from the raw `server_library.json`; iPhone
  `Song.trackGain/albumGain`; Windows `Song.track_gain/album_gain`), so converted streams, which
  lose the file's tags, are still leveled. The rule is `VolumeLeveling` (:core, tested in
  `VolumeLevelingTest`; Rust `core::leveling::pick`): by album prefers the album's number, by song
  the song's, each falling back to the other; volume = 10^(dB/20), turn down only, never below 5%.
- Android `PlaybackService.applyLeveling`: the stream/file tags, else the server's numbers (a phone
  song uses its server copy's), else the loudness scan; a prefs listener applies a change at once.
  iPhone (new, Settings → Sound, `AppModel.leveling` "Off"/"Track"/"Album"): `Player.applyLeveling`
  sets `AVQueuePlayer.volume` as each song starts (after a gapless change it lands a moment late);
  the sleep timer fades from `levelVolume`. Windows: mpv levels by tags; each `loadfile` also passes
  `replaygain-fallback=<server gain>` as a per-file option (mpv applies the fallback even with
  leveling off, so it's 0 then and with bit-perfect; on libmpv < 0.38 nothing is passed).
- The tags are written on the PC before upload (`tools/windows/Upload music.bat`, `REPLAYGAIN=yes`,
  `rsgain easy -S -m 4`), not on the server, so the WinSCP mirror and the server stay the same.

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

## Added in Android 2.12 / iPhone 2.11 / Windows 1.6 / watch 2.4 (Dec 2026)

- **Bandwidth:** plays and History alone sync 15 minutes later (`PLAYS_SYNC_DELAY_MS` in
  `AppViewModel`, `Sync.syncSoon(afterMs)` on Windows, iPhone since 2.10); a sync already due
  sooner is kept, so library changes still go within 30 s.
- **Cache "No limit"** (`CacheLimit` in :shared, size 0 = up to the device's free space minus 2 GB,
  read when the cache opens; phone, watch, iPhone `StreamCache.trim`). Windows has no song cache.
- **Server status** (Server tab on every app): `ping` (software, version, answer time) +
  `getScanStatus` (songs, folders, last scan), and **Scan for new music** (`startScan`, admins only).
  Navidrome doesn't report disk space.
- **ALAC vs AAC:** `AudioFormat` (:core, tested) names a server file's codec from suffix + bit depth
  + bit rate (an `.m4a` with a bit depth or > 400 kbps is ALAC) and describes it in plain words for
  the quality details; used by all three apps.
- **Server tools:** `tools/music_tags.py` (pure-Python tag/art reader) lets the name check flag
  missing/small/huge cover art and tags that don't match the names (`--no-art`, `--no-tags`);
  `tools/backup-navidrome` + `tools/systemd/navidrome-backup.{service,timer}` keep 7 daily copies
  of `navidrome.db` (sqlite3 `.backup`, integrity check, ntfy warnings, low-disk warning).

## Added in Android 2.13 / iPhone 2.12 / Windows 1.7 / watch 2.5 (Dec 2026)

- **Sync history:** `SyncHistory` (:core, tested): the first sync of each day saves the merged sync
  data as a hidden playlist "Linked Player sync history (yyyy-MM-dd)" (same `IPS1:` packing), and
  deletes copies beyond 7 days (pref `historyDay|server` / `syncHistoryDay|url|user` so it's once a
  day per server). Server tab → Sync → Earlier versions lists the days and compares each playlist /
  Favorite Songs with the last synced state; Restore sets `pendingRestore`, applied to the merged
  data in the next sync (`restorePlaylist` / `restoreFavorites`: a union, so `guardRemovals` on
  other devices can't undo it). Android `ServerSync`, Windows `Sync.kt`, iPhone `SyncEngine`.
- **Shared in :core:** `LinkedStart.arrange` (a linked group plays from its top; Android, Windows
  and the watch call it; the iPhone keeps its Swift copy) and `QueueLink.gather` (linking from Up
  Next gathers the picked songs after the first; Windows and the iPhone use it).
- **Offline mode** on Windows (`Offline.kt`: server ping every 60 s, offline after two misses, or by
  hand) and the iPhone (`AppModel.offline`: no connection or by hand; songs saved in the song cache
  count, `StreamCache.savedIds`). **Link from Up Next** on both; **EQ per output** on Windows
  (`Equalizer.perDevice`, `switchDevice` from `Player.changeDevice`). iPhone Songs got the
  one-artist filter.

- **Copy to Navidrome** (Android 2.14 / Windows 1.8, Sync card switch, off by default): after a sync,
  `NavidromeMirror.plan` (:core, tested) works out stars to set/remove (only ones this device set
  itself: `copySongs`/`copyAlbums` prefs on Android, `navidrome_copy.json` on Windows) and ordinary
  playlists to make/rewrite/rename/delete, found by their description `Linked Player playlist <id>`;
  rewritten when the song count or this device's last-written hash differs (`createPlaylist` with
  `playlistId` replaces the songs). Skipped when `dataHash` is unchanged. One way only: nothing is
  read back, and links never become playlists. Repeated parameters (`id`, `songId`) go as form POSTs
  (`multi` in the Subsonic call helpers).
- **Duplicates** page (Android `DuplicatesPage` route `duplicates`, Windows `Route.Duplicates`,
  iPhone `DuplicatesView`): `Duplicates.find` (:core, tested; same title without remaster notes,
  same first artist, lengths within 3 s), over the library after hidden server copies are removed.

## Ideas the owner has discussed but not asked for yet

- Adding the curl/createAdmin method and a "surviving power cuts" section to `SERVER_SETUP.md`.
- Watch: Last.fm "now playing" from the watch.
- Feature suggestions from the earlier list the owner skipped (for now): Apple Music-style lyrics,
  keeping favorites/playlists on the server too (Subsonic star/playlists), crossfade that respects
  links. Also not built: gapless DLNA (SetNextAVTransportURI).
- Engineering suggestions from the 1.59 audit: built in 1.61. See "Audit notes" below.

## Audit notes (1.59, November 2026)

A full pass over the phone, watch and shared code. What was found and what's left:

- **Done:** one copy of shared logic in `:shared` (shuffle, names, wording, play rule, Wear paths,
  framing, data source); one node lookup per side (`WearNodes`, `PhoneNode`); one song lookup
  (`vm.songById`); one Last.fm request helper and one love path; one size formatter
  (`sizeText`) and time formatter (`formatTime`); favorites/links/playlists follow songs when a
  server copy becomes hidden behind a phone copy; watch plays land in History at the time
  played; the widget recolors with the accent; the watch Outbox can't double-send.
- **Done in 1.61** (from the audit's suggestions): version catalog, Dependabot, lint report in
  CI, emulator smoke test, versionCode from the run number, release notes from commits,
  portable backups (title/artist/album matching), `AppViewModel` and `LibraryUi.kt` split,
  Room for library data, more unit tests (`LibraryLogicTest`).
- **Known limits worth fixing later:**
  - Album/artist/playlist favorites have no Undo; songs do.
  - `AppViewModel` could lose downloads and playlists/links into holders the same way.
  - The smoke test only checks that the app starts and survives random taps; real UI tests
    (Compose testing) would catch more.
  - DLNA has no gapless and EQ/leveling don't apply there.
