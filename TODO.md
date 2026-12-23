# To do

Features and fixes that aren't built yet, or are only partly built. This is the opposite of
[TO_TEST.md](TO_TEST.md): that file covers what's built but not yet tried on a device, and this one
covers what isn't built at all. Tell Claude which item you want next. When something gets built,
it moves to TO_TEST.md, and anything you decide against moves to "Decided against" at the bottom.

## Waiting on you (questions and decisions)
Answer any of these whenever you like; nothing below is blocked on them except the item itself.

- [ ] **Add the skills to your Claude account** (claude.ai → Customize → Skills → upload):
      `how-we-work.zip`, `new-app.zip`, `design.zip` and `make-a-skill.zip` from `global-skills/` on main. Then
      start a new session in any project and ask "what skills do you have?" to check they arrived.
- [ ] **Opus 192 as a streaming quality?** Android, the watch and Windows can play Opus; the iPhone
      can't (Apple's player doesn't play the Ogg Opus files Navidrome makes), so it stays on MP3.
      Add "Opus 192 kbps" to the quality choices on Android/Windows (and the watch's copies)?
- [ ] **Server drive:** the music drive (Seagate 2.5" laptop drive) parked its heads 703,805 times,
      past its ~600,000 rating, but has no bad sectors. `hdparm -B 254 -S 242` stopped it (no parks
      or spin-ups in 58 hours, Dec 2026). Still to do: back up the music, and plan to replace the
      drive (an SSD or a NAS drive). Optional: `smartd` phone warnings.
- [ ] **Run `tools/prepare_converted.py`** after raising Navidrome's TranscodingCacheSize
      (SERVER_SETUP.md → "Converting the library ahead of time").
- [ ] **Set up the file name check after uploads** on the server (SERVER_SETUP.md → "Checking new
      music automatically"): the watcher service and/or the Windows "Check music" shortcut;
      optional phone notifications with ntfy. It now also checks cover art and tags: copy
      `music_tags.py` next to `check_music_names.py`.
- [ ] **Set up the nightly Navidrome backup** (SERVER_SETUP.md → "Backing up Navidrome"): a week of
      daily copies of `navidrome.db`, and a phone warning when a disk is nearly full.
- [ ] **Rename the Rust Windows app?** The Kotlin Windows app is no longer built (Dec 2026), so the
      Rust one is now the Windows app, but it still installs as "Linked Player (Rust preview)".
      Should it become plain "Linked Player" (an installer that also removes the old Kotlin app)?
      Until then, uninstall the Kotlin app yourself once you're happy with the Rust one.
- [ ] **Real UI tests:** pick a way (see Claude's answer of Dec 4): Compose UI tests on CI's
      emulator, and/or connecting your PC with Remote Control so Claude can drive a phone over adb.

- [ ] **Older bugs a code review found (Dec 23), not fixed yet. Fix them next?** Found by reading the code;
      the first two were checked twice, none has been tried.
  - **Sync can lose new songs (all apps):** if you change something (a favorite, a playlist) while a sync is
    running, songs another device just added can be removed everywhere by the next sync. The sync writes
    down "done" before it has saved the result.
  - **Windows plays the wrong next song:** Play Next, or moving the next song, doesn't reload the song
    already lined up, so the old one plays while the screen shows the new one.
  - **iPhone:** turning off "Hide server copies of iPhone songs" can take those songs out of playlists on
    your other devices. Changing the sleep timer in its last 10 seconds leaves the music quiet. A jump in a
    linked group can make another song start partway in.
  - **Windows volume leveling:** the next song keeps the old setting after a change, and quiet server songs
    can be turned up too far.
  - **Music Tools:** an upload can delete files on the server without saying so when its preview can't be
    read or is out of date, and a failed check can look like bad music. A folder rename that fails halfway
    keeps a made-up name.
  - **Releases:** an app whose build failed on `main` can be left out of the next release.

## Asked for on Dec 4 (being built)
Each moves to TO_TEST.md as it's released.

- [ ] **Other one-platform features on the rest**, where they make sense (the one-artist filter
      is now on all three).
- [ ] **EQ per headphones on the iPhone:** iOS doesn't let an app apply its own EQ to every output
      the same way; left out for now (the iPhone app has no EQ yet).
- [ ] **Smart playlists with rules** and **playlist folders** (both need new fields in the sync data,
      so every app must be updated together).
- [ ] **Duplicates: remove a copy** from the page (now it shows them; removing a server file would
      need Navidrome to delete files, which the Subsonic API can't do).
- [ ] **Tidy up `:core`.**

## Ideas you've mentioned but not asked for yet
- [ ] **Lyrics**, Apple Music style (time-synced, scrolling with the song).
- [ ] **Crossfade that respects links:** fade between songs, but never inside a linked group.
- [ ] **Watch:** send Last.fm "now playing" while the watch plays on its own.
- [ ] **Server setup guide:** add the curl/createAdmin way of making the first user, and a
      "surviving power cuts" section (start on boot, disk checks).
- [ ] **Liquid Glass on Windows:** the Android app has it since 3.0.1 (mockup:
      https://claude.ai/artifact/Gp6bXLMAq4NXWxbMbJmt1n). Next: see-through tinted panels on Windows
      (its drawing library can't blur behind a panel), as in the mockup.
- [ ] **Liquid Glass touches on the iPhone:** its tab bar and mini player are already the system's glass;
      the album page's cover colors and round glass buttons are still to do.

## Suggestions from Claude (not asked for yet)
- [ ] **Pictures of the Android app without a phone:** the cloud can now build it and draw its real screens
      with a made-up library (done by hand for 3.0.1). Make it a tool in `tools/dev/`, so every Android
      change comes with pictures.
- [ ] **Shorter Windows builds:** run the Windows app's tests on a separate Linux machine at
      the same time as the Windows build (they're plain logic). The Windows job would go from
      about 10 to about 8 minutes, and it's usually the last one to finish.
Ideas that fit how you use the app. Say which ones you want.

**Linked songs (the signature feature)**
- [ ] **Suggested links:** find songs that probably belong together and offer to link them in one
      tap: tracks named "Intro", "Interlude", "Part 1/Part 2", "(Reprise)", "→" or "segue", and
      album tracks with no silence between them (the end of one runs into the next).

**Playback**
- [ ] **Smart downloads:** keep Favorite Songs and chosen playlists downloaded automatically on
      Wi-Fi, and remove downloads you haven't played in a long time.

**Library**
- [ ] **Listen Now / Home page:** recently played, most played this month, "On this day", a
      favorites mix and recently added, in one place.

**Stats**
- [ ] **Year in review / monthly recap** as a card you can save or share, like Apple Music Replay.

**Server (Arch + Navidrome + Tailscale)**
- [ ] **Faster song starts:** a bigger Navidrome transcoding cache (`TranscodingCacheSize`, 100 MB by
      default) so converted (320 kbps) songs are made once and reused; stop the hard drive from
      going to sleep (spin-up takes 5–10 s); check whether Tailscale connects directly or through a
      relay; optionally pre-make the 320 kbps copies of favorites/playlists overnight.
- [ ] **Back up the music itself:** a second disk or an off-site copy (e.g. restic or rsync to a
      USB drive or a cloud bucket), on a schedule.
- [ ] **iPhone: leveling for its own files** that aren't on the server (read ReplayGain from the
      file's tags; today only server numbers are used). And positive gains (turning quiet songs
      up) on the phones, which would need a gain stage before the volume (the players only go to 100%).
- [ ] **Let Navidrome rescan by itself after uploads** (its file watcher, `Scanner.WatcherWait`),
      so new albums show up in the apps without a manual scan.
- [ ] **Safety on the Funnel address:** the server is reachable from the internet through Tailscale
      Funnel. Use a non-admin Navidrome user for the apps, a long password, and turn off Navidrome
      features you don't use (sharing, public playlists).
- [ ] **Disk health warnings:** `smartd` checks the drives and sends a phone notification
      (the same ntfy topic) when one starts to fail.
- [ ] **Surviving power cuts / reboots:** everything starts by itself, the disk is checked, and
      a notification says the server is back (already listed under "Ideas you've mentioned").
- [ ] **Free disk space in the apps' Server status:** Navidrome doesn't report it, so the server
      would have to publish it (the nightly backup already warns by ntfy when a disk is nearly full).

**Windows**
- [ ] **Mini player window** (small, always on top) and a tray icon with play/pause/next.

## Partly done / known limits

- **Keep the server token in the system's safe storage** (from the Dec 2026 audit, AUDIT.md): iPhone Keychain, Windows Credential Manager, Android EncryptedSharedPreferences, instead of plain app settings. Needs a move-over step so nobody has to sign in again; the iPhone part can only be tested on a Mac.
- [ ] **Windows: one copy at a time.** Nothing stops the app from being opened twice; both would
      play, scrobble and save.
- [ ] **The sync data keeps every play** (for play counts and Stats), so it grows over the years.
- [ ] **The sync merge exists twice** (Kotlin in `:core`, Rust in `desktop-rs/src/core`), each with
      its own tests; shared test cases (JSON in, JSON out) would keep them the same.
- [ ] **DLNA (HiBy R1):** no gapless between songs, because SetNextAVTransportURI isn't sent. EQ and
      volume leveling don't apply while casting.
- [ ] **Undo:** album, artist and playlist favorites have none; songs do.
- [ ] **Tests:** the emulator smoke test only checks that the app starts and survives random taps.
      Real UI tests (Compose testing) would catch more.
- [ ] **Code tidy-up (Android):** move downloads and playlists/links out of `AppViewModel` into their
      own classes, the way Last.fm, server and watch already are.

## Windows app (`desktop-rs/`, the Rust one)
- [ ] **Windows media overlay (SMTC)** and taskbar play/pause/next buttons. The media keys already
      work, but you said you don't need them.
- [ ] Missing Info and Suggest Info, and changing artwork (the tag editor came in 2.3.0).
- [ ] **Backups to a file.** Server sync covers most of what a backup would.
- [ ] **Import play counts from Last.fm**, and sync loved tracks to favorites (scrobbling and
      loving already work).
- [ ] **DLNA casting.**

## iPhone app
- [ ] **Import play counts from Last.fm**, and sync loved tracks to favorites.
- [ ] **Playback health:** glitch counts in the quality details.
- [ ] **"Load whole songs", the "Songs in the cache" page and the cache ring** in the source pill.
      These need a custom stream loader for AVPlayer.
- [ ] **Battery:** if 2.2 still uses much more than Apple Music, look further (screen-on
      animations, the network while streaming).

## Watch app
No longer updated (Dec 2026): it isn't built any more, and its last version stays in the releases.
The phone keeps its side of the watch features.

## Decided against (for now)
- **One row for a linked group on Now Playing** (song boxes sized by length that fill as the group
  plays, in place of the boxes plus the group bar): the owner prefers the two rows (Dec 2026).
- **iPhone: left out by choice.** Downloads, equalizer, volume leveling, smooth volume, tag
  editing, backups, widget, CarPlay, Apple Watch.
- **iPhone: not possible on iOS.** DLNA (needs an entitlement a free account can't get) and
  editing songs in the iPhone's library.
- **Windows: media keys.** You don't need them.
- **The watch app and the Kotlin Windows app:** no longer updated (Dec 2026). The Rust Windows app
  replaces the Kotlin one; the code of both stays in the repo (`wear/`, `desktop/`).
- **Daily Last.fm check of loved tracks:** the daily check only brings in the scrobble history.
