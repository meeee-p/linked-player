# Linked Player: history and design notes

What each release added and why it was built that way, moved out of `CLAUDE.md` in Dec 2026.
Newest first; the oldest lists (from before Dec 2026) are at the end. Search here (by feature or
file name) before changing something that has a story; new notes go at the top, under this line.

## Music Tools: choosing what goes on the SD card (Dec 2026)

- **Why:** the page only made the card the same as the server. The owner wanted to choose, also from music that's only on the PC,
  and to add files whose names a card refuses. For those it only said they "can't go on a card".
- **Everything goes by its name on the card** (`Plan.files`, `card_names` in `sd_card.py`), and `Plan.source` has the original path
  where that's another one. So matching, moving and copying work the same for renamed files and for the PC's own.
- **Renamed files wait for a tick.** `name_problems` says why in full sentences. The new name comes from `safe_name`, like in Check & fix.
- **Ticks** (`CardChoice`, `sd-card-choice.json`) are "everything" or "nothing" for each list plus the exceptions, so music
  uploaded later still has an answer. Unticked never means "remove from the card".
- **A name given out on the card is kept** ("names" in the same file). Otherwise a new clashing file on the server could take over
  "x (2)", and replace the song that's already there.
- **The server's files are matched with the card first,** then the PC's own: an album renamed on the server is still in its old
  folder on the PC, and has to be moved on the card, not copied twice.
- **Songs that are only on the PC no longer count as "not on the server"** for Remove, or it would offer to delete what was just added.
- **Found with the real WinSCP 6.7.2** (under Wine): with `[` or `?` anywhere in a path, `get` takes the name as a pattern that
  ignores capitals, so "B.flac" also fetched "b.flac" over it. Now every download goes through a short-lived folder of links with
  plain names (0, 1, 2…) in the server's `/tmp`. If a download is stopped, that folder of links stays there until `/tmp` is emptied.

## Music Tools: Unlock key (Dec 2026)

- **Why:** SD card and Upload connect through WinSCP in the background. With a passphrase on the key, WinSCP asks for it, nobody
  can answer, and all the page said was that it couldn't connect.
- **Now** a passphrase question in WinSCP's output shows "Your server key is locked" and an **Unlock key** button. It opens Pageant
  (it comes with WinSCP's installer, not its portable version) with the key's path. Pageant asks for the passphrase, so Music Tools never sees it.
- **Which key:** the one the WinSCP site uses, read from WinSCP's own settings (`WinSCP.ini` or the registry, only its path). If
  that isn't found, the page asks for the `.ppk` once; Settings then shows it, to change it.
- **Why not Windows' ssh-agent:** WinSCP can use it only since its 6.6 test versions. The Server check uses Windows' ssh, so there it does help.
- **Tried with the real WinSCP 6.7.2 and its Pageant** under Wine, against a test server: locked, unlocked, connected. (Wine only
  started with a clean environment, `env -i`.)

## Queue and Continue Playing (Dec 2026)

- **Why:** songs added with Play Next or Add to Queue went into the one list with the whole playlist, so Add to Queue meant
  "after 400 songs", and shuffling mixed them in. The owner asked for two parts, like Apple Music: the Queue for what's added
  by hand, and Continue Playing, which is what the queue was.
- **Still one list in every player,** with a mark on the songs added by hand (`HandQueue` in :core, `core/hand_queue.rs`). Gapless
  playing, casting, Auto, the notification and the watch all go on working from that list. The rule is only where songs sit:
  the playing song, the rest of its linked group, the Queue, the rest of Continue Playing.
- **Linked songs finish first:** Add to Queue used to put songs at the far end, so it never cut a linked group in two. Now that the
  Queue plays next it would, every time. The rest of the group is shown above it as "Linked Songs".
- **Jumping ahead, going back and starting something else keep the Queue,** right after the song that plays then.
- **Each song in it plays once:** around again with Repeat All, the marked songs are taken out.
- Shuffle off with a song from the Queue playing goes on after the last song of the playlist that played.
- `PhoneTourAuto` tries the Queue in the real Android player (adding, jumping, going back, around again, starting something else).

## iPhone: Up Next opened at the top of History (Dec 2026)

- **What happened:** Up Next opened at the oldest song in History, and never snapped to the queue. The 2.x fix (asking to
  scroll again and again while the panel slides in) couldn't help.
- **Why:** the row's `.id("queueTop")` had `.onGeometryChange` and `.onDisappear` after it. A List doesn't find an id below those,
  and `scrollTo` then does nothing, without a word. In a simulator, the same row with `.id` last scrolled at once. The snap uses
  the same `scrollTo`, and the queue's place, learned when the panel opens, was wrong too.
- The same row's clear background was lost for the same reason: a black block behind Shuffle, Repeat and Continue Playing.
- A List's rows don't know a named coordinate space around the List either (they gave their place on the screen), so the
  row's place is now worked out from the screen. Coming from far up in History counts as coming from History.
- **The snap failed in one of the first simulator runs** and worked in the next, with the same code. Not caught in the act, but
  a "disappeared" from the List for a row that's still there (made up on purpose) gives the same picture: no snap from then on.
  So a row that moves counts as shown, and where the queue rests isn't learned on the way any more: it's its start, or as
  far as a short queue can scroll (`belowStart`).
- The tour's `up-next…` stops now fail when the queue isn't where it should be (`?X` and `?-X` steps).
- **Seen failing once more** in the first tour together with the Queue, and then not again: with the panel logging what it
  measured, all 19 let-gos near the queue snapped, and so did a run without the log. A row that really scrolls away was last
  seen outside the panel, so a "disappeared" for a row in the upper half is now ignored (and logged). That's the one known way to
  stop the snap, but it wasn't caught in that failed run. The tour prints the app's debug log now.
- On a busy Mac the simulator loses some of the tour's taps (Up Next not opened, a menu not open): not the app.

## Playlists while the server can't be reached (Dec 2026)

- **Asked for:** a way to see a playlist's cached songs when the home server can't be reached.
- **Android and the iPhone only noticed having no connection at all.** With the server off, or Tailscale off, every song
  still looked playable. They now ask the server (`ServerReach` in `:core`): when the app opens, every minute while it's
  open, and when the network changes. Two misses in a row, 3 seconds apart, turn offline mode on; then every 20 seconds until it
  answers. Only while the app is open, to save battery. Any answer counts, also "wrong password": then the server is there.
  Windows already did this, but took up to two minutes; it now also looks again after 3 seconds.
- **In a playlist and Favorite Songs:** "8 of 12 songs can play" with **Show only these** / **Show all**. The choice is remembered
  (`onlyPlayable`), for every playlist. It isn't on from the start, because a playlist that suddenly has fewer songs looks like
  songs were lost. When none can play, they all show, dimmed. Nothing can be dragged while songs are left out.
- **Converted (MP3) songs never counted as saved on Android:** Navidrome guesses their size 2.4% too big, so the cache
  looked 97.7% full. They're whole from 97.5% now (`StreamCache.isWhole`), and offline a song ends at its real end instead of
  asking the server for the rest (`EndOfSaved`). Offline, a song also plays at whatever quality it was saved in, not only the
  one for the current network. `PhoneTourCache` tries all of this.

## The linked song boxes match the bar (3.0.15, Dec 2026)

- The owner queued a part of a linked group: the bar in Now Playing was right, but the boxes above it still showed the
  whole group. On all three apps the boxes were made from the group's songs, the bar from `GroupProgress.queueRun`.
- Both are now made from that one run, so they can't differ. A box plays its own place in the queue, instead of looking for
  the song nearby. A song of the group on its own in the queue has no boxes, as it already had no bar.

## Android Auto froze the app (Dec 2026)

- **What happened:** connecting the car froze the app, and it froze again when it was reopened with the car still connected.
- **Why:** Media3 1.11 (since Android 2.8) keeps the main thread waiting for `onGetLibraryRoot`, and takes in an answer that
  comes later on that same thread. Ours came from the library's background thread, so both waited forever. Up to
  Media3 1.10.1 that worked. The top of the library is now answered at once, and the songs are read meanwhile.
- `PhoneTourAuto` connects like a car does, browses, and plays. It froze on the old code too.

## Tidying the repository and the docs (Dec 2026)

- **Docs moved to `docs/`:** ten of the fourteen files at the top level were guides and notes. Only what's opened all the time stayed
  there: README, TODO, TO_TEST, CLAUDE. `tools/` wasn't touched, because the server and the PC fetch scripts from those paths.
  Comments in the apps' code still name the files without `docs/`: changing them would rebuild all three apps for nothing.
- README is about all three apps, and no longer says that every change makes a release.

## YouTube Music, a trial on Windows (Dec 2026)

- The owner asked about Aeri (`grapedjuice/ytm-rs`), a YouTube Music player, and whether Linked Player could stream from there
  too. They chose a small trial: a helper on their server, and search and play in the Windows app. Off until turned on.
- **Why a helper on the server, and not in the app:** YouTube changes something every few weeks, and only the
  `yt-dlp` project keeps up. On the server it's one command to update, without a new version of the app, and the phones
  could use the same helper later. A song's address only works from the machine that opened it, so the helper passes the
  sound on as well (`tools/youtube-helper/`).
- **No sign-in, no downloads, nothing in what syncs.** The other devices don't know these songs, so favorites, playlists, links,
  plays and History leave them out (`youtube::without`, `App::set_favorite`, `record_play`, `add_history`). They are scrobbled
  to Last.fm: the owner's choice.
- **The switch in Search** (Your Library | YouTube Music) was picked over a page of its own in the sidebar, from mockups.
- Aeri's code is GPL: it was read for ideas, nothing was copied.

## Music Tools: a page for the music player's SD card (Dec 2026)

- **Why:** the owner's HiBy R1 card had the original files, but in other folders than the server and the PC. The page
  (`tools/sd_card.py`, its jobs in `music_tools.py`) moves them into place, copies what's missing and, with a button of its
  own, removes what the server doesn't have.
- **The server's list** comes from `find`, run there by WinSCP's `call` (the same site as Upload), packed with gzip and
  base64 so names survive every console, with an end mark: a list that isn't complete is an error, never "removed" songs.
- **Finding a song in another folder:** a FLAC holds the MD5 of its sound, so it's found even when its tags changed (moved
  first, then replaced). Other files: size, beginning and end. Size and date alone aren't enough: a trial run mixed up two
  songs that way.
- **Nothing is lost quietly:** the card must be as it was when compared, songs in the way of a move step aside
  ("… (other 1)"), and copies get their name only when complete. The server is asked again before removing.
- **Tried with the real WinSCP 6.7.2** and Windows' Python under Wine. WinSCP says a download went well when the file
  wasn't there, so each one is checked. `[ ]` in a `get` is a pattern in the file's name, but not in its folders.

## A new icon, and purple by default (3.0.13, Dec 2026)

- **The icon** is two play buttons joined like a chain, in purple. The owner picked it from six mockups (Linked play, One play,
  Linked wave, Kept together, Song chain, Linked notes). It replaces three white song rows with a purple bar on near-black.
- `tools/dev/app-icon.py` draws it for all three apps from the same shapes. The smallest Windows sizes are drawn bigger and with
  thicker lines, or they'd be thinner than a pixel; the running window takes them from the exe too (`win32.rs`), as the window
  toolkit would shrink one big picture. Android's themed icon is the same drawing: the gaps where the play buttons
  cross keep them apart in one color.
- **Purple is the default accent** on every platform, to go with the icon (it was red). Only a color that was picked is saved, so
  whoever picked one keeps it, and whoever never did gets purple.

## Merging and releasing apart, and logins from 1Password (3.0.12, Dec 2026)

- **A merge publishes nothing any more.** The owner wants to merge when something is ready, and release when they say so.
  Builds carry the next version by themselves, so a release needs no build: it hands out the files of a finished one.
  `tools/release/` has the scripts, with a test. A branch build now makes only the apps that changed.
- **Logins:** the username and password fields say what they are (Android `LoginFields`, iPhone `textContentType`). On Android
  the password stays in its field until signing in worked: Android offers to save what's in it when the fields go away,
  and it used to be emptied right after the tap. `phone-tour.py --only Login` tries it with a stand-in password manager.
- **`tools/dev/setup.sh`** gets a fresh machine ready. `check.sh` stopped there when Maven Central refused a download;
  it now asks Google's copy too.
- Libraries: Kotlin 2.5.0, Compose BOM 2026.12.00, core-ktx 1.20.0, org.json 20261213, Gradle 9.9.4.

## iPhone: simpler code inside (3.0.11, Dec 2026)

- The last stage of the clean-up. The app looks and works the same; ARCHITECTURE.md → "The iPhone app" has the new map.
- `AppModel` and `Player` did nearly everything. `AppModel` is now four parts (`settings`, `library`, `lists`, `server`),
  and the queue is plain data (`PlayQueue`) that can be tested without a player. A file per screen, shared parts in
  `Views/Parts/`.
- **Seeing it:** `tools/dev/iphone-tour.py` opens the real app in a simulator on GitHub's Mac and takes a picture of every
  screen. The pictures come back as text in the job's log, because its files can't be downloaded in the cloud container.
- Bugs found on the way and fixed:
  - Up Next counted places from the playing song. Right after a song change they were one off: the wrong song was
    removed, or the app closed. They're places in the whole queue now, and shuffle looks up the linked group after
    catching up with the player.
  - Dragging in a playlist with songs that can't be found moved the wrong one; reordering Favorites pushed those to the
    end. The move is :core's `LinkedMove` now, by song instead of by place.
  - Taking one of two copies of a song out of Up Next took both out of the order from before shuffle.
  - Listening time was dropped when the player's check came more than 2 seconds late.
  - Big files (the library, the server's songs, the queue) were written on the main thread; a playlist's own picture was
    decoded again at every redraw.
  - Search finds several words in any order, as on Android.
  - In Select and Edit a tap on a song played it: the row is a button, and the button won over the list's own picking. Links
    were made in the list's order, not in the order picked, as the page says.
  - The bar under the list while selecting let taps through to the song below it: glass isn't something you can tap.
  - After linking songs with Select, one song's bar stayed red. The group's color came from the cover a moment later, and
    a row that just left Select keeps the first color it's given (letting the bar look up its own color didn't help). The
    color is there from the start now when the cover is in memory.
  - Stats didn't scroll from its chart: `chartXSelection` takes every drag (so did a hold-then-drag gesture of our own). A
    tap picks a bar now. The number above it was black on black: see-through materials come out black in a chart.
- The sign-in text on the Server page (iPhone and Windows) says to use the Tailscale address with Tailscale on: Funnel, the
  public address, is being turned off (`SERVER_SECURITY.md`).
- **The app that didn't react for 1 to 9 seconds** at a song change, now and then, in the tests on GitHub's Mac. `MainWatch`
  caught it in 3 of 7 tries on a simulator that was wiped first, and never in 20 tries where only the app started again.
  Both times it got a full answer, the main thread was in Apple's own text drawing, reading from the system font
  (a letter's shape, then the space between two letters), with none of the app's code under way. It couldn't even answer `MainWatch` until it was
  over, which is how a thread behaves that waits for the disk. So most likely: a new simulator hasn't read that font yet,
  and that Mac's disk is slow. A real iPhone should have the font in memory already. Nothing in the app was changed for it. The
  test has seven songs, so it says nothing about how long a big library takes to open.

## Windows: copy titles and artists (3.0.10, Dec 2026)

- The owner wanted to copy the title and artist on album pages and in Now Playing. They're links too, so a drag
  selects, a plain click still opens, and a right-click offers Copy (all of it when nothing is selected).
- How it's built, and what it does to the keyboard: RUST_PORT_NOTES.md → Problems met, "Text that can be selected".

## Android: simpler code inside (3.0.9, Dec 2026)

- The third stage of the clean-up. The app looks and works the same; what changed is how it's put together
  (ARCHITECTURE.md → "The phone app" has the new map).
- **How it was kept the same:** `tools/dev/phone-tour.py` opens the real app on a made-up phone (Robolectric, no
  emulator) and takes ~110 pictures, before and after each step.
- **The biggest files did ten jobs each.** The pages of the four tabs had their own copies of the page stack, bars,
  menus, rows and dialogs: they share `ui/parts/` now. `AppViewModel` and `PlaybackService` were taken apart into
  classes with one job (`state/`, `player/`), and 125 files in one folder became packages.
- What Android starts by name stays in the root package: a widget on a Home Screen, the manifest and the watch know
  those classes by their full name.
- **Undo** used to remember the whole list from before. A sync in between was undone with it, so it now takes back
  only its own change (`ListUndo` in :core).
- **One Smart Shuffle.** Without play times there was a second way to spread artists out, which Android Auto and the
  radio used. Every caller passes play times now, and the second way is gone (Kotlin and Rust).

## Windows: simpler code inside (3.0.8, Dec 2026)

- The second stage of the clean-up the owner asked for ("condense code, find and fix bugs, simplify
  architecture"), after the audit and the faster builds of 3.0.7. The app looks and works the same; what
  changed is how it's put together (ARCHITECTURE.md has the new map, RUST_PORT_NOTES 35 the reasons).
- To be sure of "the same", a tour now clicks through ~95 screens of two builds and compares the pictures
  (`tools/dev/windows-tour.py`), with a made-up server behind it (`fake-server.py`).
- Bugs found on the way and fixed: the list is in TO_TEST.md. The one that shows most: Up Next opened
  somewhere in History after a start, because the songs of History arrive after the panel is drawn. It now
  keeps its place (`rest`) whenever History grows above the queue.

## Streaming on the iPhone that doesn't stop, an audit, and faster builds (3.0.7, Dec 2026)

- **iPhone streaming.** The owner's report had come back several times, and each fix treated what Apple's player
  said went wrong. This time the player itself was watched, on GitHub's Mac, with a server that fails on
  purpose: most of the time it says nothing at all (AUDIT.md has what was found). So the network was taken
  away from it:
  - `SongDownload` fetches a song over one connection into a file. It connects again by itself (after
    15 quiet seconds, or at once when the network changes) and goes on where it was. A converted song can't be
    picked up halfway the first time: it comes from the start again, over the same bytes. It has no size until
    it's whole.
  - `SongLoader` answers the player's questions for bytes from that file (`AVAssetResourceLoaderDelegate`), as they
    arrive. A lost connection is a wait, never an error. The player wants a size before it plays: for a song
    that's being converted it gets a guess, 2 seconds too big, and zeros after the real end. Tried on the Mac: with
    zeros it ends on time and the next song follows without a gap; with nothing there it waits forever.
  - `StreamCache` decides what comes in: the playing song, then the next two, one at a time. So every song that
    plays is saved, and is fetched once (it used to be twice: by the player and for the cache).
  - `Player.keepWatch` looks every 2 seconds whether music that should be playing is. It goes on to the next song
    when the queue ran dry, and loads the song again when the player is stuck with everything there.
  - `StayAwake` plays silence while the music waits, or iOS would freeze the app with the screen off.
  - Never ask for `estimateContentLength` again (Android's player copes with it, Apple's doesn't).
- **Audit:** the list is in AUDIT.md.
- **Builds:** the Windows app took 23 minutes on GitHub, because its compiled libraries were never kept where a new
  branch could find them (`warm-caches.yml` does that on `main` now), and because Slint makes 15 MB of code from
  the screens. Those are their own crate now (`desktop-rs/ui`), which compiles beside the rest: 117 s for the
  app's own part instead of 267 s, the same size of exe. Smaller library settings were tried and thrown out: more
  "codegen units" are faster but make the exe 40% bigger. Android compiles once (the release build is what's tested).
- The code of the watch app and the Kotlin Windows app was deleted (git has it, up to `build-131`).

## Windows: the linked songs strip in Now Playing (3.0.6, Dec 2026)

- The owner's six-song group had the playing song ("New Order") squeezed to a sliver and one long title taking
  half the row. Slint's layout starts from each title's own width and shrinks from there, so stretch and
  `min-width: 0` didn't make the boxes equal. They're now placed by hand at equal widths, as on the phones.
- Under 44 px a box shows the song's number instead of a lone "…" (nothing under 18 px); a cut-off title shows
  in full on hover. The playing box uses `glass::accent_fill`, so its white title is readable on gold.

## Windows: the app's own title bar (3.0.5, Dec 2026)

- Windows' title bar can only be one flat color, so it always showed as a strip above the soft colors
  (3.0.3 gave it their average). The owner asked for one that fits in: now the colors run to the top edge,
  with the title and three round-hover buttons on them. Same places and order as before.
- Windows still does the work (dragging, snapping, snap layouts, the menu, resizing): the app only tells it
  what's under the mouse (`core/title_bar.rs`, `win32::own_title_bar`; RUST_PORT_NOTES 33).
- Now Playing starts below it, so its close arrow doesn't meet the window's buttons.
- **Covers keep their hue** (`glass::shown`): colors too strong for a dark screen were cut off, which turned gold
  and orange into dark red. Now just enough color is taken out. A cover without color still takes the accent.
- Also: the player bar showed Pause with nothing to play (mpv starts out "not paused").

## Album pages in the cover's colors, and glass on the iPhone (3.0.4, Dec 2026)

- The owner picked mockup B (the whole page in the cover's colors) for both phones, with Apple Music's
  buttons (a small round Shuffle, then Play), glass transport buttons on the iPhone's Now Playing, and the
  linked songs bar left as it was. Playlists and Favorites follow the album page.
- **Readable on any cover** ("Are there any steps you can take to keep text readable?"): the math is in
  `:core` (`CoverColors`), so both phones get the same colors. The cover is blurred to its colors, each spot is
  darkened (or lightened, in Light) as far as text needs, and the soft text, the accent and linked groups' bars
  are moved until they pass on the hardest spot. `CoverColorsTest` checks every spot of 28 covers (white,
  black, vivid, half and half, noise) with every accent.
- Play is white with the cover's deep color in Dark, and the other way round in Light, as in Apple Music.
- **Android:** `CoverThemed` swaps the page's `MaterialTheme` colors, so rows, menus and search need no
  changes of their own. The bottom fade and the bars take the page's color too (`PageTone`).
- **iPhone:** `.coverPage(…)` (CoverStyle.swift) hands the colors down through the environment; rows are clear,
  and solid while editing, so a dragged song doesn't show the others through it. It goes before `.sheet`, so
  sheets keep the app's colors. Now Playing's background uses the same math: a white cover used to leave its
  dimmed text hard to read.
- Buttons inside the iPhone's Up Next use drawn glass: that list fades at its edges with a mask, and the
  system's glass may not draw properly inside one.

## Windows glass: no more squares, and it looks like glass (3.0.3, Dec 2026)

- The owner's screenshot of 3.0.2 ("very lackluster, I can see the pixels"): the background was a 256 px
  picture with noise in it, stretched about five times by a renderer that doesn't smooth, so each noise dot
  became a square of 4–8 px. And "Parade", a nearly white cover, was toned down to plain gray.
- **Drawn at the window's own size** now (`glass::Field::draw`): a small grid of colors, a smooth curve
  through it, and the pattern that hides color bands is one screen pixel fine. Drawn again on its own thread
  0.1 s after the last size change. Now Playing's background is made the same way.
- **The cover's strongest colors, not its average** (`glass::palette`): up to four hues weighted by how
  strong they are, so a few marks on white count. They become soft pools, brightest at the corners the
  panels cover, darkest behind the page. No color at all: the accent's.
- **The panels are pictures too** (`glass::panel`, `GlassPanel`): tint, lit edge, sheen, shadow. Settings
  cards keep the plain `Glass`: their height changes with their content.
- The 4.5:1 test now runs over the drawn background itself, on and off the panels and on the sheen.

## Liquid Glass on Windows, and two fixes (3.0.2, Dec 2026)

- **The look** follows the owner's approved mockup: colors behind the whole window, and the sidebar, player
  bar and Up Next as floating rounded panels. Slint can't blur what's behind a panel, so the blur is done
  once, on the cover (`soften`), and the panels are plain see-through tints over it. Nothing sharp ever
  sits behind a panel; menus, dialogs and the bar for selected songs do cover sharp content, so they're
  solid.
- **Readable at 4.5:1:** the colors are toned (`glass::tone`) to a fixed darkest/lightest limit, and the
  accent as text is moved until it passes on the worst gray past that limit. Tested over 216 cover colors,
  both themes, all 8 accents.
- **Windows' "Transparency effects" off** makes every panel solid and drops the colors.
- **Small windows** used to run off the right edge (before this too): under 1080 px the sidebar, Up Next and
  the volume slider get slimmer and a page's buttons go under its title.
- **Sync lost songs** (all apps): the merged result was written down as "last synced" before the library
  had it. If the library changed meanwhile, the result was dropped, and the next sync read songs another
  device had just added as removed here. Now the base stays "what went into the merge" until the result is
  in the library and saved (`SyncMerge.baseUntilApplied`).
- **Play Next on Windows:** the player compared places in the queue, not songs, to see if the next song was
  ready. The screen showed the new song while the old one played (seen in 3.0.1: "Sunday", 0:26 long, with
  Polar Night's 0:15).

## Liquid Glass on Android (3.0.1, Dec 2026)

- The owner picked "tab bar A" from the mockup (four tabs in a capsule, Search as its own round
  button; Library's search box went away because the button does the same) and asked for clearer
  glass than it showed. Only bars and round buttons are glass; lists stay solid.
- **Blur:** Haze 2.3.0. The app's content is one blur source for the bottom bars; each `GlassPage` has
  its own for its top bar (glass can't blur a source it's inside). Blur needs Android 12, and follows
  the phone's own switch (`isCrossWindowBlurEnabled`: Battery Saver, accessibility); without it the
  glass is 94% solid.
- **Readable at 4.5:1:** clear glass over a white cover can't carry white text by itself, so the page
  also fades out behind the bars (`BottomFade`, and at the top once scrolled), and text colors are
  moved until they pass over the worst case (`GlassColors.legible`, tested for both themes and all 8
  accents). The accent as text is adjusted the same way everywhere (`primary`), and solid buttons use
  a deeper accent (`AccentFill`) for their white text.
- **Songs and Artists** start below their top bar instead of scrolling behind it: their letter
  headers stick to the top of the list and would sit under the glass.
- **Cover colors** (album page, Now Playing): the cover shrunk to 48 × 48, box-blurred and toned
  (`ArtColors.wash`), then stretched. That works on every Android version and costs nothing per frame.
- The play count pill got a headphones icon and "1st play" on all three apps.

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

## Audit (Android 2.20 / iPhone 2.18 / Windows 2.4.3, Dec 2026)

`AUDIT.md` lists what was checked, fixed and left. Rules that came out of it:
- Sync must name a device's own song even while it's missing: Windows `sync_keys.json`, Android
  `filesDir/sync_phone_keys.txt` remember each local song's last server id.
- A saved file that can't be read is kept as `<name>.unreadable-<time>` and never silently
  replaced (Windows `store::load_checked`, iPhone `Files.loadChecked`); a damaged library also
  drops `sync_base.json` so the next sync takes the server's copy instead of sending an empty one.
- Tapping History plays the song next and keeps the queue on every app.

## Back keeps your place (Android 2.19 / Windows 2.4.1, Dec 2026)

- Android: `LibraryScreen` and `StatsScreen` wrap each page in `SaveableStateProvider(pageKey(path))`
  (a `rememberSaveableStateHolder`), so `rememberLazyListState` and other `rememberSaveable` state
  come back on Back; `goBack` / tab reselect `removeState` the pages they leave. Windows: `open`
  saves the page's `page-scroll-y` (kept by `ListPage`) and search text in `State.places`; `back`
  hands it to `rebuild_page` via `returning`. The iPhone's NavigationStack keeps earlier pages alive.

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

## Added in Android 2.8 / iPhone 2.3 / Windows 1.2 / watch 2.1 (Dec 2026)

- **Libraries:** Media3 1.11 (was 1.5.1), AGP 9.5.3, Gradle 9.9.2, org.json 20260814,
  download-artifact 8 (the Dependabot PRs, tested on the branch first).
- **Song menus** use one order on every page and app: (Remove from playlist), Add to playlist,
  Play next, Add to queue, Favorite, Start radio, Download, Go to album, Go to artist (Edit info
  last on Android). Icons by label: Android `menuIcon` (LibraryCommon.kt), Windows `menuIcon` +
  `IconContextMenu` (a custom `ContextMenuRepresentation`).
- **Linked groups play from the top:** `LinkedStart.arrange` (Android, `MediaController.playList`
  with library groups from `LinkedStart.libraryGroups`, kept by `AppViewModel.groups`), iPhone
  `LinkedStart` in `Core/LinkedMoves.swift` (from :core since 3.0.11) (`Player.play`), Windows `LinkedBlocks.arrange`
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
