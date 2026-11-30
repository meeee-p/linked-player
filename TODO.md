# To do

Features and fixes that aren't built yet, or are only partly built. This is the opposite of
[TO_TEST.md](TO_TEST.md): that file covers what's built but not yet tried on a device, and this one
covers what isn't built at all. Tell Claude which item you want next. When something gets built,
it moves to TO_TEST.md, and anything you decide against moves to "Decided against" at the bottom.

## Waiting on you (questions and decisions)
Answer any of these whenever you like; nothing below is blocked on them except the item itself.

- [ ] **Bring Android 2.3–2.7 to the iPhone and/or Windows?** For each, say which apps (or none):
  - One drag handle per linked group in playlists, and dragging the group as one piece (2.5).
  - The playlist song menu order: Remove from playlist, Add to playlist, Play next, Add to queue,
    Favorite, Start radio, Download, Go to album, Go to artist (2.5).
  - Icons in every ⋯ menu (2.5).
  - No linking tip under a playlist's Play/Shuffle buttons (2.6).
  - Daily automatic Last.fm history check (2.6).
  - Gray bar for black-and-white album art (2.7).
  - The new group color picker: album-cover colors, color wheel, hex codes (2.7).
  - Folding sections on the Linked page (2.7).
  - (Swipe right to queue (2.4) is already on the iPhone. Windows uses right-click instead.)
- [ ] **Song menus outside playlists:** they kept the old order (Play next, Add to queue, Start
      radio, Add to playlist, Favorite, Go to…, Edit, Download). Use the new playlist order
      everywhere so all menus match?
- [ ] **Daily Last.fm check:** also sync loved tracks ↔ favorites every day, or only the history?
- [ ] **Watch:** bring it the 2.1 changes (Favorite Songs as a playlist, letter headers, new Up Next)?
- [ ] **Dependabot updates:** OK to take the four waiting updates (tried on a branch first)?
- [ ] **Media3 upgrade** (the Android player library, still 1.5.1): newer versions fix bugs like
      the 2.3 headphone-button crash at the source. It's a bigger change, tried on a branch
      first. OK to do?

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
- [ ] **Start a linked group from the top:** when you tap the 2nd song of a linked group, offer to
      start at the group's first song (or always do it, as a setting).
- [ ] **Link from Up Next:** link songs straight from Up Next (select → Link), for
      when you notice a pair while listening.

**Playback**
- [ ] **EQ per headphones:** remember an equalizer profile (e.g. an AutoEq one) for each Bluetooth
      or USB device and switch automatically when it connects.
- [ ] **Offline mode:** one switch (or automatic with no network) that shows only songs that can
      play right now: phone songs, downloads and songs in the cache.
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
- [ ] **Songs keep their links when Navidrome rescans:** match server songs by MusicBrainz id or
      file path as well as the server id, so new server ids can't orphan playlist entries.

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

## Decided against (for now)
- **iPhone: left out by choice.** Downloads, equalizer, volume leveling, smooth volume, tag
  editing, backups, widget, CarPlay, Apple Watch.
- **iPhone: not possible on iOS.** DLNA (needs an entitlement a free account can't get) and
  editing songs in the iPhone's library.
- **Windows: media keys.** You don't need them.
