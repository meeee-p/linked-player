# To do

Features and fixes that aren't built yet, or are only partly built. This is the opposite of
[TO_TEST.md](TO_TEST.md): that file covers what's built but not yet tried on a device, and this one
covers what isn't built at all. Tell Claude which item you want next. When something gets built,
it moves to TO_TEST.md, and anything you decide against moves to "Decided against" at the bottom.

## Waiting on you (questions and decisions)
Answer any of these whenever you like; nothing below is blocked on them except the item itself.

- [ ] **Opus 192 as a streaming quality?** Android, the watch and Windows can play Opus; the iPhone
      can't (Apple's player doesn't play the Ogg Opus files Navidrome makes), so it stays on MP3.
      Add "Opus 192 kbps" to the quality choices on Android/Windows (and the watch's copies)?
- [ ] **Server drive (Dec 2026 check):** the music drive (Seagate 2.5" laptop drive) has parked its
      heads 703,805 times, past its ~600,000 rating (about once a minute), but has no bad sectors.
      Run `sudo hdparm -B 254 -S 242 /dev/sda` and add the udev rule (SERVER_SETUP.md → "The hard
      drive going to sleep"), check that `Load_Cycle_Count` stops climbing, back up the music, and plan
      to replace the drive (an SSD or a NAS drive).
- [ ] **Run `tools/prepare_converted.py`** after raising Navidrome's TranscodingCacheSize
      (SERVER_SETUP.md → "Converting the library ahead of time").

- [ ] **Same bandwidth savings on Android?** iPhone 2.10 syncs plays every 15 minutes instead of
      after every song, and saves songs one at a time. Android also syncs after every song.
      Want the same there (it matters on mobile data and through the Funnel address)?

- [ ] **Try `Upload music.bat`** (WinSCP mirror of the Lossless folder, preview first;
      SERVER_SETUP.md → "Uploading music from Windows").
- [ ] **Set up the file name check after uploads** on the server (SERVER_SETUP.md → "Checking new
      music automatically"): the watcher service and/or the Windows "Check music" shortcut;
      optional phone notifications with ntfy.
- [ ] **Run the file name check** on the server and fix (or send Claude) the spreadsheet:
      `python3 check_music_names.py /path/to/music` (the script is `tools/check_music_names.py`;
      see SERVER_SETUP.md → "Checking file names").
- [ ] **Turn on "Report Real Path" in Navidrome** for each Linked Player entry under your user
      icon → Players (and/or `DefaultReportRealPath = true` under `[Subsonic]` in navidrome.toml),
      then Sync now in each app. Steps: SERVER_SETUP.md → "Checking file names".
- [ ] **Bring Android 2.8 to the iPhone and/or Windows?** Say which apps (or none) for each:
  - Offline mode (show and play only songs you have without a connection).
  - Link songs from Up Next.
  - Equalizer per headphones (Windows only: the iPhone has no equalizer; on Windows it would be
    per output device, e.g. your DAC vs speakers).
- [ ] **Watch:** tapping the 2nd song of a linked group plays the group from the top on the
      phones and PC now. Same on the watch?

## Ideas you've mentioned but not asked for yet
- [ ] **Lyrics**, Apple Music style (time-synced, scrolling with the song).
- [ ] **Crossfade that respects links:** fade between songs, but never inside a linked group.
- [ ] **Favorites and playlists on the server itself:** Subsonic stars and playlists, so Navidrome's
      own web page and other apps see them. Today they only go into the hidden sync playlist.
- [ ] **ALAC or AAC:** tell the two apart for server `.m4a` files, using the type the server reports.
      Today both show as AAC.
- [ ] **Watch:** send Last.fm "now playing" while the watch plays on its own.
- [ ] **Server setup guide:** add the curl/createAdmin way of making the first user, and a
      "surviving power cuts" section (start on boot, disk checks).

## Suggestions from Claude (not asked for yet)
Ideas that fit how you use the app. Say which ones you want.

**Linked songs (the signature feature)**
- [ ] **Suggested links:** find songs that probably belong together and offer to link them in one
      tap: tracks named "Intro", "Interlude", "Part 1/Part 2", "(Reprise)", "→" or "segue", and
      album tracks with no silence between them (the end of one runs into the next).

**Playback**
- [ ] **Smart downloads:** keep Favorite Songs and chosen playlists downloaded automatically on
      Wi-Fi, and remove downloads you haven't played in a long time.

**Library**
- [ ] **Smart playlists with rules** (artist, genre, year, plays, last played, favorite, format),
      like iTunes, kept up to date by themselves.
- [ ] **Playlist folders**, to keep a long playlist list tidy.
- [ ] **Listen Now / Home page:** recently played, most played this month, "On this day", a
      favorites mix and recently added, in one place.
- [ ] **Duplicate finder:** the same song twice in the library or in a playlist.

**Stats**
- [ ] **Year in review / monthly recap** as a card you can save or share, like Apple Music Replay.

**Safety of your data**
- [ ] **Sync history on the server:** keep the last few versions of the sync data (favorites,
      playlists, links), with "Restore playlist from yesterday". Protects against anything like
      the playlist that lost songs in November.

**Server (Arch + Navidrome + Tailscale)**
- [ ] **Faster song starts:** a bigger Navidrome transcoding cache (`TranscodingCacheSize`, 100 MB by
      default) so converted (320 kbps) songs are made once and reused; stop the hard drive from
      going to sleep (spin-up takes 5–10 s); check whether Tailscale connects directly or through a
      relay; optionally pre-make the 320 kbps copies of favorites/playlists overnight.
- [ ] **Back up Navidrome's database** (`navidrome.db`) every night, keeping a week of copies. It
      holds the hidden sync playlist, so it's the one copy of your playlists, favorites, links,
      play history and Last.fm history parts. Losing it loses all of that on every device.
- [ ] **Back up the music itself:** a second disk or an off-site copy (e.g. restic or rsync to a
      USB drive or a cloud bucket), on a schedule.
- [ ] **ReplayGain tags for the whole library** with `rsgain` (`rsgain easy -S ~/Music/Lossless`),
      also run after each upload by the watcher. The apps then level volume from the tags, and the
      phone no longer needs its own loudness scan.
- [ ] **Let Navidrome rescan by itself after uploads** (its file watcher, `Scanner.WatcherWait`),
      so new albums show up in the apps without a manual scan.
- [ ] **Album art check** in the file name check: every album folder has a `cover.jpg` (or
      embedded art) of a sensible size.
- [ ] **Tag check** next to the file name check: the artist, album, year and track tags match the
      folder and file names, so the library looks the same in the apps as on disk.
- [ ] **Safety on the Funnel address:** the server is reachable from the internet through Tailscale
      Funnel. Use a non-admin Navidrome user for the apps, a long password, and turn off Navidrome
      features you don't use (sharing, public playlists).
- [ ] **Disk health warnings:** `smartd` checks the drives and sends a phone notification
      (the same ntfy topic) when one starts to fail.
- [ ] **Surviving power cuts / reboots:** everything starts by itself, the disk is checked, and
      a notification says the server is back (already listed under "Ideas you've mentioned").
- [ ] **A "server status" line in the apps' Server tab:** Navidrome version, library size, last
      scan, free disk space.

**Windows**
- [ ] **Mini player window** (small, always on top) and a tray icon with play/pause/next.

## Partly done / known limits
- [ ] **DLNA (HiBy R1):** no gapless between songs, because SetNextAVTransportURI isn't sent. EQ and
      volume leveling don't apply while casting.
- [ ] **Undo:** album, artist and playlist favorites have none; songs do.
- [ ] **Tests:** the emulator smoke test only checks that the app starts and survives random taps.
      Real UI tests (Compose testing) would catch more.
- [ ] **Code tidy-up:** move downloads and playlists/links out of `AppViewModel` into their own
      classes, the way Last.fm, server and watch already are.

## Windows app
- [ ] **Windows media overlay (SMTC)** and taskbar play/pause/next buttons. The media keys already
      work, but you said you don't need them.
- [ ] **Tag editor**, Missing Info and Suggest Info, and changing artwork.
- [ ] **Backups to a file.** Server sync covers most of what a backup would.
- [ ] **Import play counts from Last.fm**, and sync loved tracks to favorites (scrobbling and
      loving already work).
- [ ] **Watch link:** probably never, since the watch talks to the Android phone.
- [ ] **DLNA casting.**

## iPhone app
- [ ] **Filter songs by one artist** (Android has it in the sort & filter menu).
- [ ] **Import play counts from Last.fm**, and sync loved tracks to favorites.
- [ ] **Playback health:** glitch counts in the quality details.
- [ ] **"Load whole songs", the "Songs in the cache" page and the cache ring** in the source pill.
      These need a custom stream loader for AVPlayer.
- [ ] **Battery:** if 2.2 still uses much more than Apple Music, look further (screen-on
      animations, the network while streaming).

## Watch app
- [ ] Nothing waiting (the 2.1 changes are built; see TO_TEST.md).

## Decided against (for now)
- **iPhone: left out by choice.** Downloads, equalizer, volume leveling, smooth volume, tag
  editing, backups, widget, CarPlay, Apple Watch.
- **iPhone: not possible on iOS.** DLNA (needs an entitlement a free account can't get) and
  editing songs in the iPhone's library.
- **Windows: media keys.** You don't need them.
- **Daily Last.fm check of loved tracks:** the daily check only brings in the scrobble history.
