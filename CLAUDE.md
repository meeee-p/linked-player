# Linked Player: project guide

Read this first. It has what the app is, the rules, how it's built and checked, and the mistakes
not to repeat. The details live in other files (see "Other docs" at the end): read the part a task
touches instead of guessing. Trimmed in Dec 2026 from a 1,000-line guide; nothing was dropped,
it moved to `ARCHITECTURE.md` and `HISTORY.md`.

## What the app is

**Linked Player** is a personal Android music player (Kotlin, Jetpack Compose) with an Apple
Music-style interface. Its signature feature is **linked songs**: you link songs that belong
together (an intro and the next track, a suite, a medley), and shuffle keeps each linked group
together and in order. It plays music stored on the phone, and streams and downloads from the
owner's own **Navidrome** (Subsonic API) server, reached over **Tailscale**. It scrobbles to
**Last.fm**, works in **Android Auto**, and has a **Wear OS** remote. There is also an iPhone app
(`ios/`, see `PLATFORM_DIFFERENCES.md`) and a **Windows app**: since Dec 2026 the Rust one
(`desktop-rs/`, see `ARCHITECTURE.md` → "Windows app, Rust" and `RUST_PORT_NOTES.md`). The watch app (`wear/`)
and the first, Kotlin Windows app (`desktop/`) stopped in Dec 2026 and their code was deleted (it's in git up
to release `build-131`, their last files in `build-85`); the phone keeps its side of the watch features.

It's a single-user, sideloaded app: there is no Play Store listing. GitHub Actions builds signed
APKs and publishes them as Releases; the owner installs from there.

- Repo: `meeee-p/linked-player` (branch `main`, public). Its history starts at 2.0; everything
  before is in the private archive repo (the old `inorder-player`).
- Package / applicationId / iPhone bundle id: `com.linkedplayer.app` (code packages
  `com.linkedplayer.app`, `com.linkedplayer.shared`). Keep it: changing it makes new apps
  (no updates over the old ones, and a watch that still has its app only talks to the same id).
- **Names over time:** "Linked Shuffle" (`com.linkshuffle.app`), then "Inorder Player" (same id,
  up to Android 1.70 / watch 1.13 / iPhone 1.5), then **Linked Player 2.0** (Nov 2026: new id
  `com.linkedplayer.app` on all three, installed as new apps; the data came back through server
  sync). Things that still read the Inorder name on purpose: backups made by "Inorder Player"
  restore (`Backup.restore`), old downloads in `Music/Inorder Player/` stay hidden from phone songs
  (`Downloads.OLD_FOLDER_MARKER`), and hidden server playlists named "Inorder Player …" (sync data,
  Last.fm history parts) are renamed to "Linked Player …" on first contact
  (Android's `Subsonic.hiddenPlaylists`, the iPhone's `Subsonic.renameOldPlaylists`).
- Owner's phone: Android (Pixel); watch: Pixel Watch 5 (Wear OS 7); server: Arch Linux running
  Navidrome + Tailscale.

## How we work

- **Skills** (`.claude/skills/`) say how the owner wants recurring jobs done; follow them:
  - `release`: how a change that's ready is merged (check, code review, docs, branch build, ask "Should I merge it
    to `main`?"), and how a release is made, only when the owner asks for one. Two separate steps.
  - `verify`: how a change is checked before it's called done (tests, the Windows app on a
    virtual screen with `tools/dev/windows-app.sh`, screenshots of every visual change, phone
    screens through the owner's PC when they agree, a list of what couldn't be checked).
  - The owner's skills for every project are in their Claude account: `how-we-work`, `check-changes` and
    `ship-changes` (the general rules that `verify` and `release` here build on), `new-app`, `design`,
    `home-server` and `make-a-skill`. Their sources are in the private repo `meeee-p/my-claude-skills`.
- The owner asks in plain language, often several things at once and mid-task, tests on their
  devices from the GitHub release, and reports what's off. They want an **Apple Music feel**
  (the `design` skill: Cupertino with Liquid Glass, on Android since 3.0.1, on Windows since 3.0.2), changes that keep
  what works, and exactly what they name moved or removed when they change their mind.
- On-screen text: short, plain, friendly, no jargon ("Songs from your server are fixed on the
  server, then synced from the Server tab."). Explain *why* in help text when it isn't obvious.
- Be honest about what wasn't tried on a real device; say so in every report.
- **`TO_TEST.md`**: everything not yet tried on a real device, per app, newest first; add each
  release's items (same wording as the test list in the report), move items to "Confirmed on a
  device" when the owner says they work.
- **`TODO.md`**: "Waiting on you" first (open questions for the owner; add new ones, remove
  answered ones), then what's not built yet. Built items leave (they go to TO_TEST), new ideas
  the owner mentions go in, declined ones move to "Decided against".
- **When adding a feature to one app, add it to the others or record why not in
  `PLATFORM_DIFFERENCES.md`.** Put logic more than one app needs in `:core` (Kotlin, also used by
  the iPhone) and its Rust copy in `desktop-rs/src/core/`, with tests on both sides.
- When adding code that can fail in a way the owner would report, log it in the app's debug log
  (`DebugLog.warn/error`, with the song title and position where it helps), and ask the owner for
  their debug log ("Copy debug log" in About) or crash details when something misbehaves.

## Rules that must not be broken

- Package / applicationId / iPhone bundle id `com.linkedplayer.app`: never change it (it makes a
  new app that doesn't update the old one).
- **Signing:** every Android build signs with the committed `app/debug.keystore` (password
  `android`, alias `androiddebugkey`), on purpose, so updates install over each other. Don't
  change the key, or suggest a private one: the owner decided to keep it (Dec 2026), as a one-off
  exception for this app only. The Windows MSI's UpgradeCode (`desktop-rs/installer/preview.wxs`) is kept for
  the same reason.
- **Secrets:** the Last.fm key and secret come from GitHub secrets `LASTFM_API_KEY` /
  `LASTFM_API_SECRET` (or `local.properties` locally). Never commit them.
- **Server sync must never wipe a playlist** (see the gotcha below): keep `SyncMerge.guardRemovals`
  and the hand-removal records working, and test any change to the merge in `LibrarySyncTest` and
  `sync_tests.rs`.
- Work on a `claude/…` branch; **merging to `main` needs the owner's OK each time.** It publishes nothing:
  a release is a step of its own, and needs the owner to say "release". No pull requests unless asked.
- **Commit messages:** a short plain summary line (the owner reads them as the release's "What's
  new"), a body saying what changed and why, then the attribution trailers the session gives.

## Build, CI and versions

- **Apps and modules:**
  - `:app`: the Android phone app (Kotlin, Jetpack Compose, Media3). Source map in `ARCHITECTURE.md`.
  - `:core`: Kotlin Multiplatform, pure logic shared by the phone and the iPhone (linked shuffle,
    name keys, wording, the play rule, the sync format and merge, stats, leveling, …); package
    still `com.linkedplayer.shared`; tests in `core/src/jvmTest`. `core/src/jvmMain` holds
    JVM-only shared code (`StatsEngine`).
  - `:shared`: an Android library over `:core` (`api`), Wear Data Layer paths and framing,
    `SwitchingDataSource`. A dependency whose types appear in a shared class's signature must be
    `api(...)`, not `implementation(...)`.
  - `ios/`: the iPhone app (SwiftUI, XcodeGen `ios/project.yml`); see `PLATFORM_DIFFERENCES.md`.
  - `desktop-rs/`: the Windows app (Rust + Slint 1.19 + libmpv); see `ARCHITECTURE.md` and
    `RUST_PORT_NOTES.md`. Installs as "Linked Player (Rust preview)".
- **Toolchain:** Gradle wrapper, AGP 9 (built-in Kotlin: no `kotlin-android` plugin, no
  `kotlinOptions`; JVM 17 from `compileOptions`), Kotlin 2.5, KSP (Room), JDK 17, compileSdk 37.1,
  targetSdk 35 (kept on purpose), phone minSdk 26. Every library and plugin version is in
  `gradle/libs.versions.toml`; add new ones there. Release builds are minified (R8,
  `android.r8.strictFullModeForKeepRules=false`); the APK is about 3 MB.
- **CI** (`.github/workflows/build-apk.yml`): started by hand on a branch, builds only the apps that
  changed since the last release (`tools/release/changed-apps.sh` decides). It publishes nothing. Jobs: `build` (all unit
  tests and the APK, in one Gradle run), `ios` (macos-26: the `:core` framework, `xcodebuild`, an unsigned
  `LinkedPlayer.ipa`), `ios-play` (the real iPhone app in a simulator, playing from a server that fails on
  purpose: `ios/LinkedPlayerTests`, `ios/playback-tests/server.py`), `windows-rs` (`cargo test` in the dev
  profile beside the release build, pinned libmpv checked by SHA-256, WiX →
  `LinkedPlayer-Rust-Preview.msi`), `lint` (a report), and `smoke` (the release APK on an API 34 emulator with
  `monkey`). A release only uses a build in which everything passed.
  - **Releases** (`release.yml`, `tools/release/publish.sh`): when `tools/release/released.txt` goes up on `main`, the
    files of the newest fitting branch build are published as `build-<N>`, with a "Latest versions" table and "What's
    new" from the commit subjects. Apps that didn't change are taken over from the last release.
  - **Caches:** a branch can only use `main`'s and its own, and `main` is never built, so
    `warm-caches.yml` fills them on `main` (when libraries or build settings change, and twice a week). Without it
    the Windows build takes 23 minutes.
  - When the iOS job is cancelled because GitHub had no Mac, re-run it:
    `gh api -X POST repos/meeee-p/linked-player/actions/runs/<id>/rerun-failed-jobs`.
  - CI artifacts can't be downloaded from the cloud container (blob storage is blocked); read the
    job logs (`gh api repos/meeee-p/linked-player/actions/jobs/<job id>/logs`).
  - Dependabot opens weekly Gradle and monthly Actions updates as pull requests; fold ones that
    touch neighbouring lines into one commit.
- **Versions:** all three apps share one number `x.y.z` since 3.0.0. Each build works it out by itself: the last released
  one plus 1 (`tools/release/next-version.sh`). The 0.0.0 in the apps' files is a stand-in: never raise it by hand. An app
  that didn't change in a release keeps the version it had. The build number is the Actions run number (`versionCode`, the
  `build-N` tag). About shows "Version 3.0.0 (build N)". Release link:
  `https://github.com/meeee-p/linked-player/releases/tag/build-N`.
- In a job's log, grep `e: ` for Kotlin errors, `error:` for Swift. The release skill has the commands.

## Checking a change here

There's no phone, iPhone or emulator in the cloud container. After `tools/dev/setup.sh`, Gradle can build and test the
Android app here (`./gradlew :app:testDebugUnitTest`). The `verify` skill has the full steps.

- **The Android screens** can be drawn here too, without a phone: `tools/dev/phone-tour.py run OUT` (~110 pictures of
  every screen, under 2 minutes; add a part's name for less), `compare OUT1 OUT2`. Do it before and after a clean-up. `--only Login` checks that 1Password can fill in the login, `--only Auto` that Android Auto can connect, browse and play
  (run it after any change to the player service or a Media3 update).
- **`tools/dev/setup.sh`** first in a fresh session: it installs the tools (under a minute).
- **`tools/dev/check.sh`** (under a minute, about 11 the first time): the `:core` tests, `cargo test` for the
  Windows app, a compile of it for real Windows (code under `#[cfg(windows)]` isn't seen otherwise), a Kotlin syntax pass over the Android sources (unresolved references are expected there; only
  syntax errors count), Music Tools' tests and the release scripts' tests. Run it before every push.
- **`tools/dev/check.sh iphone`** when `ios/` changed: a syntax pass over the Swift code, and the iPhone's song
  downloads against a failing server. The first time it fetches the Swift compiler (1 GB, about 2 minutes);
  after that it's part of the plain `check.sh`.
- **The Windows app** runs here under Xvfb: `tools/dev/windows-app.sh start|click|type|shot|stop`
  against a made-up library (`tools/dev/fake-library.py`). `tools/dev/windows-tour.py run OUT` takes pictures of
  every screen in a minute, `compare OUT1 OUT2` says which differ (do it before and after a clean-up).
- **The iPhone's screens** can be seen from GitHub's Mac: `tools/dev/iphone-tour.py run OUT` (~95 pictures of the pushed
  branch, about half an hour), `compare OUT1 OUT2`. Only the playing test, N times: `gh api -X POST
  repos/meeee-p/linked-player/actions/workflows/build-apk.yml/dispatches -f ref=BRANCH -f 'inputs[play]=N'` (`N testName` for one test; from the second time on the simulator is wiped first). It also
  prints what the app was doing whenever it didn't react for a while. An older version's pictures: `--at COMMIT`.
- **The GitHub branch build** is the real compile and test of the Android app (unit tests in
  `app/src/test`, `shared/src/test`, `core/src/jvmTest`) and the iPhone app (compiled, and since 3.0.7
  started and played in a simulator by the `ios-play` job).
- Real behaviour is confirmed by the owner on their devices. Put new pure logic somewhere
  testable (`:core`, or a plain object) and add a test.

## Where things are, in one breath

Phone (packages by job since 3.0.9): `MainActivity` (controller + `playList`/`playNext`/`addToQueue`), `state/`
(`AppViewModel` and its parts: `vm.lists`, `vm.settings`, `vm.server`, `vm.sync`, `vm.lastFm`, `vm.downloads`…),
`PlaybackService` with its jobs in `player/` (`PlayTracker`, `PlayerVolume`, `SessionCallback`; `SongSources.resolve`
picks phone copy → download → stream), `library/` (`LibraryData` / `LibraryStore`: links, playlists, favorites in
Room), `server/` (`Subsonic`, `RemoteLibrary`, `ServerSync`), `stats/` (plays, Last.fm), `ui/` (screens; what they
share is in `ui/parts/`). Classes the manifest names stay in the root package.
Phone songs have positive MediaStore ids, server songs **negative** FNV-1a hashes of their server
id. iPhone (`ios/LinkedPlayer/`, a folder per job since 3.0.11): `AppModel.shared` holds the data in its parts
(`settings`, `library`, `lists`, `server`), `Player.shared` plays a `PlayQueue` (server songs come in through
`StreamCache` → `SongDownload` → `SongLoader`), `Server/` (`Subsonic`, `SyncEngine`), `Stats/`, `Views/` (a file per
screen, shared pieces in `Views/Parts/`). Windows: `desktop-rs/src/app/`, `player/`,
`sync/`, `src/ui/`; its screens are a crate of their own, `desktop-rs/ui/` (`*.slint`). Everything else:
`ARCHITECTURE.md`.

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
- **`onGetLibraryRoot` must return a finished answer** (`immediateFuture`): Media3 1.11 blocks the main thread on it and needs
  that thread for a later answer, so the app froze for good when the car connected (Android 2.8 to 3.0.13).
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
  doesn't sync before its own library has loaded (`Library.ready`). The watch never writes
  playlists (it only sends favorites and plays).
  One sync uses ONE set of song names, from reading the library to putting the result in it (3.0.7): a song
  matched to its server copy in between would otherwise look taken out by another device.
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
- iPhone: nothing that runs while `AppModel` is made may reach `AppModel.shared` or `Player.shared` (they read each
  other): Swift's one-time setup is entered twice and iOS closes the app at launch (iPhone 2.21, build 107).
- iPhone: in a List, a row's `.id` and `.listRow…` settings must be its last modifiers: below `.onGeometryChange` or `.onDisappear` they're
  silently ignored (Up Next didn't scroll, and had a black block, Dec 2026).
- **iPhone: never give Apple's player a server address** (3.0.7). It stops for good, without a word, at a lost
  connection or a wrong `Content-Length` (Navidrome's `estimateContentLength` is always too big). Songs go
  through `StreamCache.stream`; anything that waits must be seen by `Player.keepWatch`.
- **The Queue and Continue Playing are one list** (3.0.15), with a mark on songs added by hand. Anything that puts songs in the
  player's list, or changes which one plays, goes through `HandQueue` (:core, `hand_queue.rs`), or the Queue gets skipped or shuffled.
- **Android pages scroll behind the floating bars.** Every scrolling page needs `LocalBars` as its
  content padding (or a spacer), or its last rows stay under the tabs; use `GlassPage` + `BackBar`
  for a new page, `under = false` if its headers stick. Text on glass gets its color from
  `GlassColors` (tested at 4.5:1), never a hard-coded one. Don't put `glass()` on list rows.
- **Pages in a cover's colors** (3.0.4): colors come only from `CoverColors` in `:core` (tested at 4.5:1 on
  every spot). On these pages use `MaterialTheme` colors (Android) or `colors.soft` / `colors.accent(…)` from
  `\.pageColors` (iPhone), never the raw accent or `.secondary`; on the iPhone every row needs `.coverRow`.
- **Windows glass:** text and tint colors come from `Theme` (`ui/theme.slint`), whose numbers are tested in
  `desktop-rs/src/core/glass.rs`; change both together. Slint's CPU drawing doesn't smooth a stretched
  picture (it shows as squares): draw big pictures at the window's real pixel size. See-through panels only go over the soft colors,
  never over a list or a cover (nothing can blur there): use `Theme.container` for those.
- **Windows title bar:** the app draws it, so nothing clickable may sit in the top `Ui.title-h` of the window
  (Windows takes the mouse there), and menus stay below it.
- The widget's buttons are broadcasts to `androidx.media3.session.MediaButtonReceiver` (declared
  in the manifest); that is what lets them start the service and resume when the app is closed.

## Other docs in the repo

- `ARCHITECTURE.md`: how the code is built, in detail: the phone app's architecture and source
  map (every file), every feature, the data each app stores, the protocols, the
  debug log, dependencies, and the Windows app. Read the section a task touches.
- `HISTORY.md`: what each release added and why it was built that way (newest first), the 1.59
  audit notes and older idea lists. Search it before changing something that has a story.
- `AUDIT.md`: the Dec 2026 audit (what was checked, fixed and left).
- `RUST_PORT_NOTES.md`: every problem and decision of the Windows app's Rust port, and the
  Windows measurements. Read it before working on `desktop-rs/`; add to it as you go.
- `WINDOWS_SETUP.md`: installing the Windows app.
- `tools/youtube-helper/README.md`: the YouTube Music trial's helper on the server (install, update, remove). Its songs
  (`youtube:…` ids, Windows only) must never get into what syncs.

- `README.md`: feature overview and setup.
- `SERVER_SETUP.md`: Navidrome + Tailscale on Arch Linux without a web browser (pacman, the
  ProtectHome override, setfacl, `tailscale serve`,
  CLI user creation, scanning, troubleshooting).
- `SERVER_SECURITY.md`: turning Funnel off and securing the home server (updates, Tailscale account,
  open ports, SSH keys, firewall).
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
