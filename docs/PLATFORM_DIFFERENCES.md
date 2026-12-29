# What each app does differently: Android, iPhone and Windows

The iPhone app is meant to match the Android app except where this file says otherwise. **Keep
it up to date:** when a feature is added to one app, add it to the other or list it here, with
the reason. "Owner's choice" means the owner decided to leave it out; "iOS limit" means iOS
doesn't allow it (or not without unreasonable work).

Since 3.0.0 (Dec 2026) the three apps share one version number; TO_TEST.md has the current ones. Since 2.1 both phones
have the same tabs (Library, Stats, Server, Settings + Search), the Stats tab, Favorite Songs as a
playlist, letter headers, the artist page and the Apple Music-style Now Playing / Up Next. The
watch app and the Kotlin Windows app are no longer updated (Dec 2026).

Added to all three in Android 2.16 / iPhone 2.15 / Windows 2.1.0: removals by hand that survive a
sync, one rule for Last.fm errors (`ScrobbleRules`), Play next / Add to queue bringing linked groups
(plus "Add just this song to queue"), the "End of linked group" sleep timer, "Play from here" for a
linked song in the middle of its group, and a less busy Server tab (pages on the phones, tabs on
Windows). Windows also got hover labels on its icon buttons.

Look (3.0.4): album, playlist and Favorites pages are in their cover's colors on both phones, with the same
round Shuffle + Play buttons (Android's Shuffle asks which kind, the iPhone's shuffles right away and asks on
a long press; Android adds a round Download button). The iPhone's glass is the system's own (iOS 26),
Android's is Haze. Now Playing's previous / play / next are in glass circles on the iPhone only (the owner
chose it there). The iPhone's artist page takes its picture's colors at the top; Android's is plain.
Windows has see-through panels over the playing song's colors (it can't blur behind a panel); its album
pages don't take their own cover's colors. Library's search box is gone on Android only.

## How the iPhone app is built

- **Screens:** SwiftUI, native iOS, for the Apple Music look (large titles, inset grouped lists,
  context menus, sheets, swipe-back). Flutter was considered and rejected: it imitates iOS
  controls instead of using them, and shares no code with the Android app.
- **Shared logic:** Kotlin Multiplatform module `:core` (`core/src/commonMain`, package
  `com.linkedplayer.shared`; JVM target for Android, `iosArm64`/`iosSimulatorArm64` → static
  framework `LinkedCore`): linked shuffle (`linkedShuffleIds` for Swift), the play rule
  (`countsAsPlay`), and **server sync** (`SyncData`/`SyncEnvelope`/`SyncJson`/`SyncMerge`; one
  copy of the format and merge, so the two apps can't drift apart). Since 3.0.11 also
  moving a linked group in a playlist (`LinkedMove`). The Subsonic client, name matching (`matchKey`) and Listening
  Stats' joining are written again in Swift (small, and they need the platform's networking/text APIs).
- **Code and checks:** `ARCHITECTURE.md` → "The iPhone app" (source map, files, how it's tested on GitHub's Mac).
- **CI:** the `ios` job (macos-26, Xcode 26) builds the shared framework and the app without signing, and zips it
  into `LinkedPlayer.ipa` for the release. Only the Mac can compile Swift: read the job log's `error:` lines.
- **Playback:** Swift on Apple's audio framework (AVFoundation), with lock screen / Control
  Center controls (`MPNowPlayingInfoCenter`, `MPRemoteCommandCenter`) and background audio.
- **Install:** an unsigned `LinkedPlayer.ipa` from each GitHub release, installed with SideStore
  (see `IOS_SETUP.md`). Built on a GitHub Actions Mac runner; no Mac or iPhone in the loop, so the
  owner tests every build.
- **Library and favorites stay in sync through the Navidrome server** (both apps), instead of
  backup files.

## Left out of the iPhone app

| Feature (Android) | Why |
|---|---|
| Downloading server songs for offline listening, the Downloaded page, download file names | Owner's choice. |
| Equalizer, headphone EQ import (PEQdB / AutoEq / APO) | Owner's choice (would need a custom audio engine). |
| The loudness scan, and leveling of the iPhone's own files without a server copy | Owner's choice. Volume leveling itself is there since 2.21 (Settings → Sound): the server's ReplayGain numbers, turning down only (`AVPlayer.volume`, set as each song starts). |
| Smooth volume (fine in-app trim) | Owner's choice; iOS apps can't set the system volume directly anyway. |
| Tag editor, album tag editor, Missing Info, Suggest Info, change artwork | iOS limit: apps can't change songs in the iPhone's music library. Owner's choice for the rest. |
| Backup / restore / automatic backup to a file | Owner's choice: server sync replaces it. |
| Home-screen widget | Owner's choice (with SideStore a widget would also use up one of the 3 app slots). |
| Android Auto / CarPlay | Owner's choice. |
| Wear OS app / Apple Watch app, and everything watch-related (Settings → Watch, "Playing on your watch") | Owner's choice. |
| The "Songs in the cache" page, the cache ring in the source pill | Not built. Whole songs are always loaded (Android: "Load whole songs"). |
| DLNA casting ("Play on" a HiBy R1 etc.) | iOS limit: finding players on the Wi-Fi (SSDP multicast) needs Apple's multicast entitlement, which a free SideStore account can't have. AirPlay and Bluetooth work through the AirPlay button in Now Playing instead. |
| Import play counts from Last.fm, sync loved tracks ↔ favorites | Not built yet (Listening Stats → Everything shows the Last.fm history instead). |
| Playback health (glitch counts) in the quality details | Not built yet. |
| Crash reports for Swift crashes | Only Objective-C exceptions are caught (iOS doesn't let apps catch Swift crashes themselves). |

## Works differently on the iPhone

| Feature | Android | iPhone |
|---|---|---|
| Music on the device | Every audio file on the phone (MediaStore), editable | The iPhone's music library (synced from iTunes / Finder), read-only, after the owner allows access once. Apple Music subscription downloads (copy-protected) can't be played by third-party apps (iOS limit). |
| Song ids for device songs | MediaStore id | The library's persistent id. Links/favorites/playlists match device songs to server songs by title / artist / album (`Dedup.matchKey`), so one link covers both copies. |
| Lock screen, notification | Media3 notification + lock screen, headset/car resume | Lock screen + Control Center + headphone buttons. |
| Last.fm sign-in | Chrome custom tab | Safari sheet (`SFSafariViewController`) with the same token flow; close it once access is allowed. |
| Streaming an original file the phone can't play | ExoPlayer plays nearly everything | AVPlayer can't play some formats (e.g. some FLAC/Opus/WMA): the song is retried as MP3 320 automatically. |
| Volume | Smooth in-app slider + phone volume | The system volume slider (`MPVolumeView`). |
| Mini player | Above the bottom tabs | iOS 26 tab bar accessory (the bar above the tabs, as in Apple Music). |
| Song filters | Favorites, one artist, Where (everything / on this phone / streaming only) | Same (one artist since 2.12). |
| Song cache | Every streamed song is saved as it plays (ExoPlayer cache) | Same since 3.0.7: the playing song is saved as it plays (the pill goes from "Streaming" to "Saved"), then the next 2 in Up Next, one at a time. The app loads them itself (`SongDownload`) and hands the player the bytes (`SongLoader`), because Apple's player stops for good at a lost connection. Size 500 MB–5 GB, Clear, in the Server tab (`StreamCache.swift`). |
| Offline mode | Phone songs + downloads + songs saved whole in the song cache; by itself with no connection, or when the server can't be reached (`Offline`, 3.0.15) | The iPhone's songs + songs saved in the song cache (the iPhone has no downloads); by itself the same way (`Library.offline`, `ServerLink.watch`) |
| Linking from Up Next | Long-press songs in Up Next (2.8) | Link button in Up Next, tap songs in order (2.12; `Player.linkInUpNext`, gathering by :core `QueueLink`) |
| EQ per headphones | Android 2.8 | Not on the iPhone: it has no equalizer. |
| Copy to Navidrome (stars + ordinary playlists) | Android 2.14 / Windows 1.8 | Not on the iPhone: one device keeping the copy current is enough. |
| Clearing the Queue | Clear, with Undo in its place for 8 seconds (3.0.15) | Clear, no Undo (nothing on the iPhone or in the Windows app has one yet) |
| Queue by swiping | Swipe a song right: short = Play Next, long = Add to Queue (2.4) | Swipe right shows Play Next and Add to Queue buttons; a full swipe is Play Next |
| Linking songs | Long-press to select | Songs page / playlist / Favorite Songs → Select → tap songs in order → Link in the bar at the bottom. |
| Now Playing | Full-screen overlay sliding up, background tinted from the cover | Full screen, zooming out of the mini player (iOS 26 zoom transition), blurred cover behind; pull down to close. Same layout and Up Next. |
| Song to song (gapless) | ExoPlayer, gapless | AVQueuePlayer with the next song loaded behind; the move to it is left to the player (2.1: nothing is reloaded at the change, which caused a stutter in 2.0). Skipping to an already-loaded song uses `advanceToNextItem`. |
| Syncing plays | Android 2.12 / Windows 1.6 / iPhone 2.10: plays and History sync 15 minutes after a song (library changes still after 30 s), to leave the connection to the music | Same; songs come in one at a time, the playing one first |
| Stats charts | Drawn with Canvas; tap a bar or drag across them | Swift Charts; tap a bar (dragging would stop the page from scrolling there). |

## Same on both

- Linked groups have names (automatic from their songs, or given by hand), shared through sync, and the
  Linked page has a search box for group names, song titles and artists (Android 2.18 / iPhone 2.17).

Everything else in the Android app's feature list is on the iPhone too (built in 1.0 unless the
tables above say otherwise): Library pages
(Playlists, Artists, Albums, Songs, Linked, Recently added, smart playlists,
Favorite Songs as a playlist, letter headers, the artist page), the Stats tab, search, sort, linked songs (library-wide and
per playlist, group colors), shuffle and smart shuffle, Now Playing (gestures, quality badge,
source pill, buffered progress), Up Next and History, Save Up Next as a playlist, song radio,
sleep timer, A–B loop, resume where you left off, streaming qualities per network, hide server
copies of device songs, Last.fm (scrobbling, now playing, love, combined Listening Stats), accent
colors and Light/Dark, crash reports, server sync of favorites/playlists/links/plays/History.
Since Android 2.17 / iPhone 2.16 (from Windows 2.2/2.3): the "N songs can't be found" list with
Remove/Replace (`MissingSongs.kt` / `MissingSongsView.swift`), a playlist search box, scrobble
timing (`countsAsScrobble` + `ScrobbleChoices` in :core; prefs `scrobblePercent`,
`scrobbleMinutes`, `scrobbleMinLength` on every app), the Last.fm history brought in by itself when
Stats opens, and Now Playing's "Playing from", play count pill, even-sized transport buttons and
linked group strip (Windows shows song numbers when a big group's titles don't fit, and the full
title on hover, since 3.0.6; the phones cut titles off with "…"). Windows only: the column layout of playlists (a phone is too narrow) and
editing tags of PC files (Android edits tags its own way; the iPhone can't write the Music
library's files).

## Decisions (owner, November 2026)

- **Every song on the Android phone is also on the Navidrome server**, so synced playlists,
  favorites and links can refer to server songs.
- **The iPhone reaches the server through the Tailscale app** (changed Dec 2026: the owner is turning
  Funnel, the public address, off for safety). iOS runs one VPN at a time, so it switches to SideStore's
  LocalDevVPN for each refresh and back.
- **Play counts, History and Listening Stats are shared** between the two phones. The owner also
  wants them **combined with Last.fm**: explore all Last.fm scrobbles and see which plays came
  from Linked Player (either phone) and which from elsewhere.
- **Device:** iPhone 17 on iOS 26.5 → the iPhone app targets **iOS 26** and newer (newest
  SwiftUI, Liquid Glass look). SideStore's guide says iOS 26.4+ may need its nightly build for
  some fixes (see `IOS_SETUP.md`).
- **Settings stay per phone** (accent, sorts, streaming quality, …); not synced.
- **Same Last.fm account on both phones**; each scrobbles what it plays.

## The Windows app

**Now the Rust app (`desktop-rs/`)**; the first, Kotlin app is gone since
Dec 2026. What's below was written for the Kotlin app and holds for the Rust one too, except where
`RUST_PORT_NOTES.md` says otherwise.

Built in November 2026 (Windows 1.0) on Kotlin + Compose for Desktop with libmpv for sound; see
`ARCHITECTURE.md` → "Windows app, Rust" and `WINDOWS_SETUP.md`. Same as the phones: library pages with letter
headers, the artist page, Favorite Songs as a playlist, playlists with their own links, linked
shuffle and smart shuffle, Up Next with History (and the snap), song radio, server sync of
favorites/playlists/links/plays/History, Last.fm (scrobbling, love, the shared history), the Stats
page, downloads, streaming quality, hide server copies, play the better copy, equalizer with
AutoEq/APO import, volume leveling, sleep timer and A–B loop (right-click the song in the player bar).

| Feature | Windows |
|---|---|
| Sound | WASAPI through libmpv. **Bit-perfect** (exclusive mode) is an option the phones don't have; it turns off the volume slider, EQ and leveling. |
| Music on the device | Folders chosen in Settings → Library (tags read with jaudiotagger), not editable. |
| Selecting songs | Click a song to start selecting, then click more (in play order); Shift+click for a range; double-click plays; right-click for the menu. The Link bar is at the bottom of the page. |
| Media controls | The keyboard's media keys (Windows hotkeys). Not yet: the Windows media overlay (SMTC) and taskbar buttons. |
| Copying a title or artist | Since 3.0.10: select it with the mouse on album and playlist pages and in Now Playing, then Ctrl+C or right-click → Copy. Not on the phones, where nobody asked for it yet. |
| YouTube Music (a trial, Dec 2026) | Only on Windows: search and play songs from YouTube Music through a helper on the owner's server, off until turned on (Server → YouTube Music). Not on the phones yet: first the trial has to show that it keeps working. The songs stay out of everything that syncs, so the phones never see them. |
| Menus | Right-click menus, drawn by the app with an icon per item (`IconContextMenu`). |
| Offline mode | 1.7: when the server can't be reached (pinged every minute, two misses) or turned on by hand; PC songs + downloads (`Offline.kt`). It looks again 3 s after a miss since 3.0.15. Playlists have "Show only these" like the phones, but no song cache to count: Windows doesn't keep streamed songs. |
| Link from Up Next / EQ per output | 1.7: link button in the Up Next panel; Settings → Sound → Separate equalizer per output (`eq_devices.json`). |
| Link colors | From the album cover (gray for black-and-white covers), or a custom color; switch in Settings → Linked Songs. |
| Left out (for now) | Tag editor, Missing Info, artwork changes, backups to a file, the watch, DLNA casting, home-screen widget, import play counts from Last.fm. |

**Rust app (`desktop-rs/`, Dec 2026):** the same app rewritten in Rust + Slint for less memory
(3–6× less than the Kotlin app at idle on the owner's PC). Same features and data files; what
differs or isn't ported yet is listed in `RUST_PORT_NOTES.md`. Extras over the Kotlin app: Space
plays/pauses, Escape closes menus/Now Playing/the selection, Ctrl+F goes to Search.

