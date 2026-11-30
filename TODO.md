# To do

Features and fixes that aren't built yet, or are only partly built. This is the opposite of
[TO_TEST.md](TO_TEST.md): that file covers what's built but not yet tried on a device, and this one
covers what isn't built at all. Tell Claude which item you want next. When something gets built,
it moves to TO_TEST.md, and anything you decide against moves to "Decided against" at the bottom.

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
- [ ] **Link colors from album art.** Today it uses custom colors or the accent only.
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
- [ ] **The 2.1 changes don't reach the watch.** Favorite Songs as a playlist, letter headers and
      the new Up Next are phone and iPhone only. Ask before doing this; it would be a separate
      choice.

## Housekeeping
- [ ] **Dependabot updates waiting** in the new repo: Gradle wrapper 9.9.2, AGP 9.5.3,
      org.json 20260814, actions/download-artifact 8. Try them on a branch first.

## Decided against (for now)
- **iPhone: left out by choice.** Downloads, equalizer, volume leveling, smooth volume, tag
  editing, backups, widget, CarPlay, Apple Watch.
- **iPhone: not possible on iOS.** DLNA (needs an entitlement a free account can't get) and
  editing songs in the iPhone's library.
- **Windows: media keys.** You don't need them.
