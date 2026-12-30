# To test

Everything that has been built but not yet tried on a real device, newest first within each app.
Tick items off (or tell Claude) as you try them; Claude moves confirmed items to the bottom and
adds new ones with every release.

Current versions: **Android 3.0.14 · iPhone 3.0.13 · Windows (Rust) 3.0.14** (one shared number since 3.0.0: an app that didn't change in a release keeps its last number) · no longer updated: Watch 2.5, Windows (Kotlin) 1.9
(latest release: https://github.com/meeee-p/linked-player/releases/latest)

## Windows app, Rust (LinkedPlayer-Rust-Preview.msi)

### 3.0.15 (not released yet: Queue and Continue Playing)
- [ ] Up Next has two parts: **Queue**, with only the songs you added with Play Next or Add to Queue, and **Continue Playing**, with the rest of your playlist or album. With nothing added, there's only Continue Playing, as before.
- [ ] Play Next puts a song at the top of the Queue, Add to Queue at its end. The Queue plays first, then Continue Playing goes on where it was.
- [ ] Shuffle, on and off, only changes Continue Playing. The Queue stays in your order.
- [ ] Add a song while linked songs are playing: the rest of the linked songs finish first (they're under "Linked Songs"), then the Queue plays.
- [ ] Start another playlist, or tap a song further down in Continue Playing: that song plays, and your Queue comes after it.
- [ ] Drag a song from Continue Playing into the Queue, and one out of it: it lands where you let go, and nothing skips.
- [ ] With Repeat All, songs from the Queue play once and don't come back the next time around.
- [ ] Close the app with songs in the Queue and open it again: both parts are as you left them.
- [ ] Clear empties the Queue.
- [ ] A song from the Queue follows the one before it without a gap.

### 3.0.15 (not released yet)
- [ ] With the server off (or Tailscale off), wait about a minute and open a playlist: it says how many songs can play (on the PC or downloaded). **Show only these** hides the rest, **Show all** brings them back.
- [ ] Now Playing, with only a part of a linked group in the queue: the song boxes show just those songs, like the bar under them. With one song of the group alone, there are no boxes. Clicking a box still plays that song.

### 3.0.14 (YouTube Music, a trial)
First put the helper on your server: [tools/youtube-helper/README.md](tools/youtube-helper/README.md).
- [ ] The helper's own check on the server ends with "All good." (it reads a whole song from YouTube).
- [ ] Server → YouTube Music: turn it on, type the helper's address, press Check. It says "Working" and how long a test song took.
- [ ] Search for something: Your Library and YouTube Music are above the results, and YouTube Music finds songs with covers.
- [ ] Double-click one: it starts within a few seconds and plays to its end, a song longer than 5 minutes too. The next one follows.
- [ ] Drag along the song, also far ahead: it goes on from there.
- [ ] Pause for 10 minutes, then play: it goes on.
- [ ] The song shows up on Last.fm, but not in Listening Stats or History, and not on your phone.
- [ ] Turned off again, the app is as it was: no choice above the search results.

### 3.0.13 (new icon, purple by default)
- [ ] The new icon (two linked play buttons, purple) is in the taskbar, the Start menu, the title bar and Alt+Tab. If the old one stays, restart the PC: Windows remembers icons.
- [ ] The app is purple if you never picked a color. If you did pick one, it's still that one, and Settings (accent color) changes it.

### 3.0.12 (only the number changed)
- [ ] Starts and plays as before, and About says 3.0.12.
- [ ] Signing in to your server: copy the username and the password from 1Password, and paste each with Ctrl+V. Tab goes from one to the next.

### 3.0.11 (one line of text)
- [ ] Starts and plays as before: this release is about the iPhone app. Server (in the sidebar), when not connected, now says to use the Tailscale address (no more Funnel).

### 3.0.10 (copy titles and artists)
- [ ] An album or playlist page: drag over the title (or an album's artist) to select it, then Ctrl+C copies it.
- [ ] Now Playing: the same for the song's title and artist.
- [ ] Right-click one of them → Copy copies all of it, also a long title that's cut off with "…".
- [ ] A plain click still opens the album or the artist, as before.
- [ ] After selecting text, Space, Escape and Ctrl+F still work.

### 3.0.9 (one small fix)
- [ ] Songs sorted by artist: a song without a year stays with the rest of its album (it could sit apart from it).

### 3.0.8 (simpler code inside; it should look and work as before)
- [ ] A normal day with it: playing, shuffling, linking, playlists, search, Stats, Settings and server sync all work as before.
- [ ] Starting the app: Up Next opens at the queue, not somewhere in History, and stays where you scroll it while songs play.
- [ ] A linked group's color window: all 12 color dots fit on one line.
- [ ] Right-click Shuffle on an album: "Smart Shuffle (artists spread out)" can be read in full.
- [ ] Escape closes "Edit Info…" and any open menu right away.
- [ ] Edit Playlist shows the cover the playlist has now.
- [ ] Stats has no "Search this playlist" box when you come from a playlist, and a song's own page there shows its cover.
- [ ] Offline, playing or queuing songs that are only on your server says "Offline: none of these songs are on this PC."
- [ ] Turning off a sleep timer during its last seconds brings the volume back up.
- [ ] A song on your PC that plays the server's better copy still plays (from the PC) when the server fails.

### 3.0.7 (bug fixes)
- [ ] Volume leveling: change it (Settings → Sound) while a song plays, and the next song has the new setting too. Quiet server songs are no louder than with leveling off.
- [ ] Reopening the app after songs were removed from your library: it's on the song you left, at the same spot. Turning shuffle off still puts the old order back.
- [ ] Your server is off and you play a server playlist: it stops after 5 songs with a message, instead of running through the whole list.
- [ ] A sleep timer that ran out while the music was paused doesn't stop it the next time you press play.
- [ ] Scrobbles made while the PC was offline are sent by themselves after you start the app again.
- [ ] Settings → "Hide copies" off, then a server sync: your PC songs stay in their playlists, here and on your phones.
- [ ] Put a song that's new on your PC (and on your server) in a playlist, then sync: it stays in the playlist, and shows up on your phones.

### 3.0.6 (the linked songs strip)
- [ ] Now Playing with a linked group of several songs: every song's box is the same width, and the playing song's title can be read (it could shrink to a sliver).
- [ ] Resting the mouse on a cut-off title shows it in full, and clicking a box still plays that song.
- [ ] A big group, or a small window: the boxes show the songs' numbers when titles don't fit.
- [ ] With a bright cover (gold, yellow), the playing song's box is dark enough to read its white title.

### 3.0.5 (the app's own title bar)
- [ ] The title bar is part of the window: the colors run up to the top edge, with no strip, in Light, Dark and Now Playing.
- [ ] It still works like any window: drag it, drag it to a screen edge to snap, double-click to maximize, right-click for the menu, and resize from every edge and corner.
- [ ] Resting on the maximize button shows Windows 11's snap layouts.
- [ ] The window still has round corners and a shadow, also with "Draw with the graphics card" on.
- [ ] Maximized: nothing is cut off, the top right corner closes the window, and a taskbar that hides itself still comes up.
- [ ] Moving the window to a screen with another scale: the buttons still react exactly where they're drawn.
- [ ] Gold, orange and green covers give the window their own color (gold and orange used to turn it dark red).
- [ ] With nothing playing yet, the player bar shows Play (it could show Pause).

### 3.0.3 (clearer glass)
- [ ] No squares or dots in the colors behind the window or behind Now Playing, at your screen's scale.
- [ ] The panels look like glass: a bright edge along the top, a light sheen and a soft shadow, with the colors showing through.
- [ ] A nearly white cover ("Parade") gives the window its few colors instead of plain gray. A black-and-white cover, or nothing playing, takes your accent color.
- [ ] Making the window bigger or smaller, and moving it to a screen with another scale: a moment later everything is sharp again.

### 3.0.2 (Liquid Glass)
- [ ] The new look: the window takes soft colors from the playing song's cover and fades to the next song's; the sidebar, player bar and Up Next float over it as see-through rounded panels. Text is easy to read on every page, in Light and Dark, with your own covers.
- [ ] Windows Settings → Personalization → Colors → Transparency effects off, then restart Linked Player: everything is solid instead of see-through.
- [ ] Scrolling a long list is as smooth as before, also with "Draw with the graphics card" on.
- [ ] Play Next plays the right song: while a song plays, right-click another → Play Next and let the first one end. The song you hear is the one on screen. The same after dragging another song to the top of Up Next.
- [ ] Double-clicking a song near the bottom of a list plays it (the bar for selected songs used to rise under the mouse and take the second click).
- [ ] A small window: the sidebar and Up Next get slimmer, and nothing runs off the right edge.
- [ ] Search fields have a × that clears them, and the server password field has Show / Hide.
- [ ] Server sync no longer loses songs: change something (a favorite, a playlist) while a sync is running, right after adding songs on another device. Those songs stay, here and everywhere, after the next syncs.

### 3.0.1
- [ ] Now Playing: the play count pill has a headphones icon, and a song you haven't played yet says "1st play" (was "First play").

### 3.0.0
- [ ] About shows Version 3.0.0. Installing it over 2.5.2 replaces the old one (no second copy in Start or in Apps), and your library and settings are all still there.

### 2.5.2
- [ ] Settings → Sound → Volume leveling (By song or By album): loud and quiet songs play at about the same volume. Server songs work at every streaming quality (not only Original), once your files have ReplayGain tags and the server has scanned them.
- [ ] Turning leveling on or off changes the playing song's volume at once. With Bit-perfect on, leveling stays off.

### 2.5.1
- [ ] Smart Shuffle on a long playlist, reshuffled every 100–200 songs: you get through the whole playlist in about twice the fewest shuffles possible (1000 songs, 150 at a time: about 12 shuffles instead of 7), and songs from your last shuffle hardly ever come back in the next. Artists stay spread out; an artist with many songs still turns up in each shuffle.

### 2.5.0
- [ ] The round Shuffle button on a playlist (and on an album) works like the player's: grey when this page isn't shuffling; click to start it shuffled (accent color), click again for Smart Shuffle (sparkle icon), again to turn shuffle off. Playing another playlist, its button is grey and the first click starts it shuffled. Right-click still offers Shuffle / Smart Shuffle.
- [ ] While a linked group plays, Now Playing shows a second bar under the group's songs: one piece per song (as long as the song), filling up as the group plays, with the group's **name** and its time played and left. Drag it (or click it) to move through the group; letting go in another song's piece plays that song from that point.
- [ ] The group bar only shows while the group's songs are queued one after another (all of them, or just some, in the group's order): shuffle so they're apart, or queue only one, and it's gone. Skip ahead and go back within the group: the bar stays.
- [ ] Smart Shuffle favors songs and artists you haven't heard in a while (it's still random: press it a few times and the songs you played recently should turn up later, not never).

### 2.4.3 (audit fixes, see docs/AUDIT.md)
- [ ] Tapping a song in History (above Up Next) plays it now and keeps the rest of the queue (it used to replace the queue with that one song).
- [ ] Playlists still sync normally (a new file, `sync_keys.json`, appears in the data folder after a sync).

### 2.4.2
- [ ] Back on a very long list (Artists, a big playlist) lands exactly where you were, not a bit short.
- [ ] Dragging a song in a playlist: when you let go, the list goes straight to the new order (no flash of the old order first). Same in Up Next.
- [ ] Drag a song from the bottom of a long playlist up to the top edge and hold: the list scrolls by itself (faster nearer the edge) and the song follows the mouse as a card; let go and it lands where the gap was.
- [ ] Select several songs (e.g. on an album), then right-click one of them: the menu is for all of them ("Add 3 Songs to Playlist…", Play Next, Favorite, Link).
- [ ] Adding songs to a playlist says how many were added, and how many were already there (those aren't added twice).
- [ ] Album pages have the same buttons as playlists: round Shuffle (right-click for Smart Shuffle), the Play pill, the star, and ⋯ on the right.

### 2.4.1
- [ ] Back returns to where you were: scroll down Artists (or Albums, a playlist…), open something, do things there, press Back: the list is where you left it, and a playlist's search text is still there. Picking a page in the sidebar still starts at the top.

### 2.4.0
- [ ] Linked groups have names: on the Linked page each group is called after its songs ("Intro → Song", or "First → … → Last" for three or more) unless you give it one.
- [ ] Rename a group: **Rename…** on the group's bar. Leave the name empty, or pick **Use Automatic Name**, to go back to the automatic one. The name reaches your other devices with the next sync.
- [ ] The search box on the Linked page finds groups by their name, a song's title or an artist; sections with a match open by themselves while you search.

### 2.3.0
- [ ] Playlists (and Favorite Songs) look like Apple Music: a big cover, the title, a round Shuffle button (right-click it for Smart Shuffle), a Play pill, a star, and the pencil and ⋯ on the right (Delete Playlist is now in ⋯). Songs sit in columns (Song, Artist, Album, Time) with thin lines between them.
- [ ] In a playlist, click a song's artist to open the artist's page, or its album to open the album with that song lit. Clicking anywhere else on the row selects the song; double-click plays it.
- [ ] Sleep Timer is one row in the ⋯ menus: point at it (or click it) and a second menu opens beside it with 15/30/45 minutes, 1 hour, 1½ hours, End of Song, End of Linked Group (for a linked song) and Turn Off. The row says how long is left.
- [ ] No more thin dark line across linked groups (and between rows) in Up Next and playlists while scrolling.
- [ ] The window's title bar is the app's own dark (or light) color instead of the Windows default (Windows 11).
- [ ] The sidebar is wider, with bigger icons and text; the player bar at the top is taller with a bigger cover. Tell me if anything still feels squished or too small.
- [ ] Settings → Last.fm (signed in): choose when a song is scrobbled: after 25/50/75/90 % of it, or after 1/2/4 minutes (or no time limit), whichever comes first, and skip songs of 30 s / 1 min / 2 min or less. Play counts in Stats keep the usual rule.
- [ ] Edit Info… in a song's ⋯ menu (songs on this PC): change title, artist, album, album artist, track, disc, year and genre; Save writes them into the file. On an album from this PC, ⋯ → Edit Album Info… changes album, album artist, disc, year and genre on every song (fields that differ stay as they are unless you type something).
- [ ] Stats: when you're signed in to Last.fm and this PC doesn't have your Last.fm history yet, it's brought in by itself the first time you open Stats (from your server if a phone already imported it). Until it's in, Everything says so instead of repeating Linked Player's numbers.
- [ ] Now Playing: play/pause is the same size as previous/next, and the volume bar lines up with its speaker icons.
- [ ] Now Playing shows more: "Playing from <playlist>" at the top left, and next to the quality badge where it plays from and how many times you've played the song.
- [ ] Now Playing with a linked song: its group is shown under the volume, one box per song with the playing one lit in the group's color. Click another to play it.

### 2.2.0
- [ ] Up Next opens and closes quicker and smoother: the page makes room at once and the panel slides in (no more squeezing).
- [ ] Pages slide in when you open an album, artist or playlist, slide the other way on Back, and fade when you pick something in the sidebar. Menus, dialogs, the bottom message and hover labels fade in; buttons and rows fade their hover color.
- [ ] Now Playing slides up when opened and back down when closed (✕, Escape).
- [ ] Shuffle button (player bar and Up Next): click once for Shuffle, again for Smart Shuffle (sparkle icon, artists spread out), again to turn it off. A message at the bottom says which.
- [ ] Linked groups in a playlist (and Up Next): each group's bar is rounded off with a small gap at its ends, so two groups next to each other read as two.
- [ ] The scroll bar on pages and Up Next is wider and easier to see; it widens under the mouse, drag it or click beside it to jump.
- [ ] Select songs in a playlist: the bar at the bottom slides up, and its buttons line up with the text and the ✕.
- [ ] A playlist with songs that can't be found: click **"N songs can't be found ›"** under its details. The list shows what each was (its name from your server or your Last.fm history, or the file it was on this PC), with **Remove**, **Replace** (when your library has a song by that name, e.g. a retagged file) and **Remove All**.
- [ ] Search box at the top right of a playlist (and Favorite Songs): only matching songs show (title, artist or album); dragging is off while it has text.
- [ ] Now Playing's background is a smooth blur (no squares).
- [ ] Now Playing has a volume bar under the buttons (says "Bit-perfect" instead when that's on).
- [ ] Now Playing: click the cover → its album; the title → its album with the song lit up for a moment; the artist → the artist's page. Song menus' **Go to Album** lights the song up too.
- [ ] Up Next: scroll up a little into History and let go: it springs back to the queue. Scroll up past a third of the panel: it glides on to show History. From there, the same back down.

### 2.1.0
- [ ] Take more than 20 songs out of a playlist at once (select them, right-click → Remove from Playlist), or unfavorite many songs: after a sync they stay out, here and on your other devices (they used to come back).
- [ ] Play Next on several selected songs: any linked song brings its whole group, in order. A linked song's right-click menu has **Add Just This Song to Queue**, which adds only that one.
- [ ] Player's ⋯ menu → **Sleep at End of Linked Group** (only shown while a linked song plays): the music stops after the group's last song.
- [ ] On a linked song that isn't its group's first: right-click → **Play from Here** starts right at that song (double-clicking it still plays the group from the top).
- [ ] Server page: tabs Overview, Sync, Streaming and Downloads at the top; each shows its own cards.
- [ ] Rest the mouse on an icon button (Previous, Play, Next, Shuffle, Repeat, the star, ✕ in Up Next…): a small label says what it does, and goes away when the mouse leaves.
- [ ] Last.fm: scrobbles still go out (Last.fm card says "All scrobbles sent" after a while). If Last.fm says the session ended, you're signed out but the waiting scrobbles stay for when you sign in again.

### 2.0.1
- [ ] In a playlist, drag a linked group by its handle: the whole group follows the mouse, the songs it passes slide out of the way, and another group is jumped over whole. It lands where the gap was.
- [ ] Dragging down (a group or one song), the dragged rows stay on top of the rows they pass.
- [ ] Up Next: press a song's handle right above a linked group and drag: that song lifts (not another), and it lands where you let go.

### 2.0 (first preview)
Download **LinkedPlayer-Rust-Preview.msi** from the release. Close the Kotlin app first (both would play, scrobble and sync).
- [ ] Install **LinkedPlayer-Rust-Preview.msi**: Start menu shows "Linked Player (Rust preview)"; the Kotlin app is still there and unchanged. Close the Kotlin app before using the preview.
- [ ] It opens with your library, playlists, links, favorites and the song you were on (paused).
- [ ] Clicking around feels quicker than the Kotlin app: Songs, Albums, an album, Artists, Playlists, Stats, Settings.
- [ ] Play a song on the PC and one from the server; gapless between linked songs; Up Next opens at the queue with History above it.
- [ ] **Space** plays/pauses, **Ctrl+F** goes to Search, **Escape** closes a menu, Now Playing or the selection.
- [ ] Task Manager → Details: "Linked Player Preview.exe" uses far less memory than the Kotlin app's java.exe (about 130–250 MB against 860+).
- [ ] Settings → Appearance → **Draw with the graphics card**: after a restart, scrolling still feels smooth either way (off uses less memory).
- [ ] Media keys work, also when the Kotlin app had them first and was closed afterwards (within about 10 seconds).
- [ ] Drag a song in a playlist or Up Next: the songs it passes slide out of the way, and it lands where you let go.
- [ ] Songs, Artists and Albums: the letter (or year) stays at the top while you scroll, and the next one pushes it away.
- [ ] Linked groups' bars take their color from the first song's cover (gray for black-and-white covers); Linked page → Color… shows colors from the covers to pick from, and a color wheel with brightness.
- [ ] Changes made in the preview (a favorite, a playlist) show in the Kotlin app and on the phones after a sync, and the other way around.

## Windows app, Kotlin (no longer updated)

### 1.9
- [ ] Songs → **All Artists** button: type to find an artist, pick one; only their songs show (with Favorites and Where still working). Click the artist chip to go back to all.
- [ ] **Duplicates** (sidebar → Duplicates): songs that are in the library twice show together, each with its album, length and where it is. A remaster and the original count as the same; a live version or remix doesn't; songs more than 3 seconds apart in length don't.

### 1.8
- [ ] Server tab → Sync → **Copy to Navidrome** on: after the next sync, Navidrome's web page shows your favorite songs and albums starred and your playlists as ordinary playlists (same names and songs). Change a playlist or a favorite in the app: Navidrome follows after the next sync. Stars you set in Navidrome yourself stay. Playlists deleted in the app disappear from Navidrome too. Turn it on on one device only (any).

### 1.7
- [ ] **Offline mode** (Server page → Offline Mode, or by itself about a minute after the server can't be reached any more): only PC songs and downloads show and play; the sidebar says Offline with **Turn off**. Comes back by itself when the server answers again.
- [ ] **Link from Up Next:** the link button in the Up Next panel, click songs in order (numbers appear), **Link N Songs**: they're linked and moved together in the queue.
- [ ] **Equalizer per output:** Settings → Sound → "Separate equalizer per output" on; change the EQ, switch output device, change it again; switching back brings each device's own EQ.
- [ ] Server tab → Sync → **Earlier Versions**: lists the last days (one copy a day, from the first sync of each day; at most 7). Pick a day: each playlist and Favorite Songs says how many songs it had then and how many are missing now; **Restore** puts the missing songs back (in that day's order; songs added since stay), and a deleted playlist comes back. The other devices get it at their next sync. (On the server, the copies are hidden playlists "Linked Player sync history (date)".)
- [ ] Tap the 2nd song of a linked group still plays the group from its first song (now shared code).

### 1.6
- [ ] Server page → **Server status**: shows Online and how fast it answers, Navidrome and its version, how many songs, when it last scanned. **Scan for new music** starts a scan (your user must be a Navidrome admin), then Sync now brings new songs in.
- [ ] An ALAC `.m4a` from the server shows **ALAC** (yellow) on the badge, an AAC one shows **AAC**; the quality details say what each means.
- [ ] Plays and History sync about 15 minutes after a song instead of half a minute (debug log: "Synced with the server"); a new favorite or playlist change still syncs within half a minute.

### 1.5
- [ ] The debug log also has: startup settings, library loads (counts and times), server library and sync times, how long each song took to start, links/unlinks and playlist changes, scrobbles sent, downloads, PC folder scans.

### 1.4
- [ ] Settings → About → **Copy debug log** (Settings → Debug Log card): copies the last week's errors and warnings, ready to paste; no passwords, tokens or server address in it. Clear empties it.

### 1.3
- [ ] The now-playing box in the player bar is taller and nothing is cut off (title, artist, times, progress bar).
- [ ] The window's title bar has the app's colors (Windows 11; Windows 10 gets a dark or light bar), follows Light/Dark changes, and still drags, snaps, maximizes and resizes normally.

### 1.2
- [ ] Song menus everywhere in the new order: (Remove from playlist,) Add to playlist, Play next, Add to queue, Favorite, Start radio, Download, Go to album, Go to artist.
- [ ] Tap the 2nd song of a linked group: the group plays from its first song.
- [ ] Songs whose server ids change (after a Navidrome rescan) stay in playlists, favorites and links (found again by their file path).
- [ ] Playlists and Favorite Songs: one drag handle per linked group (on its first song); dragging moves the group as one piece.
- [ ] Right-click menus have icons.
- [ ] No linking tip above playlists.
- [ ] Last.fm history updates by itself once a day (Stats says "checks daily").
- [ ] Link bars take the album cover's color (gray for black-and-white covers); Settings → Linked Songs switch.
- [ ] Group color dialog (Linked page → Color…): album-cover colors, presets, color wheel + brightness, hex code with Paste.
- [ ] Linked page: click Everywhere or a playlist's heading to hide or show its groups; stays that way after reopening.

### 1.1
- [ ] The app opens again (1.0 could crash on opening after the Up Next panel had been used).
- [ ] Up Next panel: opens by growing in from the right; the page beside it narrows smoothly.
- [ ] Up Next: scroll up into History with the mouse wheel, stop part-way, and it settles back on the queue.
- [ ] Player bar at the top: title, artist, times and progress bar all fit.
- [ ] Linking: click a song, click more (in play order), then **Link** in the bar at the bottom of the page.
- [ ] In a playlist, drag one song of a linked pair: the other follows.
- [ ] Rescan a big music folder: the sidebar shows "Reading N of M songs" with a progress bar, and it's faster than 1.0.
- [ ] Album covers that were wrong in 1.0 are right now (albums with the same name in different folders).

### Not tried yet (1.0)
- [ ] Bit-perfect: Settings → Sound → Bit-perfect, play a 24-bit / 96 kHz FLAC; the DAC shows 96 kHz and the badge's details say "To the device: Exclusive · 96 kHz".
- [ ] Server sync with the phones: favorites, playlists and links match the phones after a moment; a favorite made on the PC reaches the phone.
- [ ] Hide server copies: songs that are both in a PC folder and on the server show once.
- [ ] Play the better copy: a compressed PC file whose server copy is FLAC plays the FLAC (badge says FLAC, pill says Streaming).
- [ ] Last.fm: Settings → Last.fm → Sign in (browser opens), scrobbles arrive, loving favorites works.
- [ ] Stats: loads; Everything shows the shared Last.fm history without importing it again; chart drag/click, top song/artist pages.
- [ ] Downloads: right-click → Download, album download button; downloaded songs play without the server.
- [ ] Equalizer: graphic EQ and presets change the sound; a pasted AutoEq profile loads.
- [ ] Volume leveling (By song / By album) evens out loudness.
- [ ] Output device picker, and the volume slider in the player bar.
- [ ] Shuffle and Smart shuffle keep linked songs together; Repeat; Up Next reorder and remove.
- [ ] Song radio (right-click → Start Radio).
- [ ] Sleep timer and A–B loop (right-click the song in the player bar).
- [ ] Full-window Now Playing (click the cover in the player bar).
- [ ] Resume where you left off after closing and reopening the app.
- [ ] Playlists: create, rename, image, delete, Add Music; Favorite Songs page.
- [ ] Search box (top left).
- [ ] Settings: theme and accent color.
- [ ] Installing a newer .msi over the old one keeps settings and data.

## iPhone app

### 3.0.15 (not released yet: Queue and Continue Playing)
- [ ] Up Next has two parts: **Queue**, with only the songs you added with Play Next or Add to Queue, and **Continue Playing**, with the rest of your playlist or album. With nothing added, there's only Continue Playing, as before.
- [ ] Play Next puts a song at the top of the Queue, Add to Queue at its end. The Queue plays first, then Continue Playing goes on where it was.
- [ ] Shuffle, on and off, only changes Continue Playing. The Queue stays in your order.
- [ ] Add a song while linked songs are playing: the rest of the linked songs finish first (they're under "Linked Songs"), then the Queue plays.
- [ ] Start another playlist, or tap a song further down in Continue Playing: that song plays, and your Queue comes after it.
- [ ] Drag a song from Continue Playing into the Queue, and one out of it: it lands where you let go, and nothing skips.
- [ ] With Repeat All, songs from the Queue play once and don't come back the next time around.
- [ ] Close the app with songs in the Queue and open it again: both parts are as you left them.
- [ ] Clear empties the Queue.
- [ ] A song from the Queue follows the one before it without a gap.

### 3.0.15 (not released yet: Up Next opens at the queue)
- [ ] Open Up Next (with songs in History): it opens at the queue, with Shuffle, Repeat and "Continue Playing" at the top.
- [ ] The cover's colors show behind Shuffle, Repeat and "Continue Playing" (no black block there).
- [ ] Scroll up a little into History and let go: it springs back to the queue. Fling further up: it stays in History.
- [ ] From far up in History, scroll down and let go near "Continue Playing": it settles on the queue.
- [ ] Up Next with only one or two songs left: it still opens at the queue, and scrolling up to History works.

### 3.0.15 (not released yet)
- [ ] Turn Tailscale off (or the server) and open the app: within about 15 seconds Library says "Server not reachable: showing songs you have".
- [ ] Open a playlist: it says how many songs can play. **Show only these** hides the rest, **Show all** brings them back. Favorite Songs has it too, and it's remembered for the next playlist.
- [ ] Play and Shuffle there: the saved songs play one after another, each to its end.
- [ ] Turn Tailscale back on: within about 20 seconds everything is back to normal.
- [ ] Now Playing, with only a part of a linked group in the queue: the song boxes show just those songs, like the bar under them. With one song of the group alone, there are no boxes. Tapping a box still plays that song.

### 3.0.13 (new icon, purple by default)
- [ ] The new icon (two linked play buttons, purple) is on the Home Screen, also with dark and tinted icons.
- [ ] The app is purple if you never picked a color. If you did pick one, it's still that one, and Settings → Appearance changes it.

### 3.0.12 (logins from 1Password, newer libraries)
- [ ] Server tab, when not connected: tap Username or Password. The keyboard offers your 1Password login, and it fills in both.
- [ ] Settings → Last.fm → Use username and password instead: the same with your Last.fm login.
- [ ] A normal day with it: playing, shuffling, linking, playlists, Stats and server sync all work as before.

### 3.0.11 (simpler code inside; it should look and work as before)
- [ ] A normal day with it: playing, shuffling, linking, playlists, search, Stats, Settings, Last.fm and server sync all work as before. Your settings, queue and sign-ins are still there after the update.
- [ ] Up Next: remove, move and link songs, also right when the next song starts: the songs you picked are the ones that change.
- [ ] Edit a playlist with songs that can't be found: dragging a song moves that song, and the missing ones stay where they are. The same in Favorite Songs.
- [ ] Search with two words in any order, like "glow kepler", finds the song.
- [ ] The same song twice in Up Next: removing one, then turning shuffle off, keeps the other.
- [ ] Songs → Select (or a playlist → Edit): tapping anywhere on a song picks it instead of playing it, and tapping the bar at the bottom doesn't pick the song under it. Link then puts them in the order you picked them, and both bars have the same color.
- [ ] Server tab, when not connected: the text says to use the Tailscale address with the Tailscale app on (no more Funnel).
- [ ] Stats: a swipe that starts on the Plays chart scrolls the page. Tap a bar to see its number and its top songs, tap it again to let it go (dragging across the bars is gone: it's what blocked the scrolling).

### 3.0.9 (two small fixes)
- [ ] Songs sorted by artist: a song without a year stays with the rest of its album.
- [ ] "Play the better copy": a compressed song on the iPhone whose server copy is Apple Lossless (.m4a) plays the server's copy the first time too.

### 3.0.7 (streaming that doesn't stop)
- [ ] **The big one:** play songs you haven't played before, one after another, on mobile data and on Wi-Fi, with the screen locked. Every song plays to its end and the next one follows. If it ever stops, send me the debug log (About → Copy debug log) before you close the app.
- [ ] Walk out of your Wi-Fi while a new song plays: it goes on over mobile data, at most after a short wait.
- [ ] Turn on airplane mode for a minute with the screen locked, then turn it off again: the music goes on by itself.
- [ ] A song you stream turns from "Streaming" into "Saved" while it plays, and plays again without a connection.
- [ ] Jump far ahead in a song that has just started: it goes there as soon as that part is in.
- [ ] A new song starts as fast as before (or faster).
- [ ] Turning "Hide server copies of iPhone songs" off, then a server sync: your iPhone songs stay in their playlists, here and on your other devices.
- [ ] Changing the sleep timer in its last 10 seconds brings the volume back.

### 3.0.4 (Liquid Glass)
- [ ] An album page is all in its cover's colors, and stays that way as you scroll. Text, track numbers, the star and the playing song are easy to read with your own covers: a white one, a black one and a very bright one, in Light and in Dark.
- [ ] The buttons match Apple Music: a small round Shuffle, then Play. Press and hold Shuffle for Smart Shuffle.
- [ ] Playlists and Favorite Songs look the same. Edit still works: select, drag a song or a linked group, remove, Done. Search in a playlist still works.
- [ ] Linked songs' colored bars show clearly on these pages.
- [ ] Now Playing: previous, play and next sit in glass circles, and the star, ⋯, AirPlay and Up Next are glass too. The linked songs bar is as it was. Everything fits on your screen, and AirPlay still opens.
- [ ] The dimmer text on Now Playing is readable over a white cover.
- [ ] Up Next: Shuffle, Repeat and the link button are glass, and light up when on.
- [ ] An artist page takes the colors of their picture at the top, with a solid Play and a glass Shuffle. Songs and the smart lists have the same two buttons.
- [ ] Albums have rounder corners.
- [ ] Going back to a page doesn't flash, and scrolling stays smooth.

### 3.0.2
- [ ] Server sync no longer loses songs: change something (a favorite, a playlist) while a sync is running, right after adding songs on another device. Those songs stay, here and everywhere, after the next syncs.

### 3.0.1
- [ ] Now Playing: the play count pill has a headphones icon, and a song you haven't played yet says "1st play" (was "First play").

### 3.0.0
- [ ] **The app opens and stays open** (2.21, in build 107, closed straight away: a loop at start-up added with volume leveling).
- [ ] Settings shows Version 3.0.0, and SideStore installs it over 2.21 as an update (your library and settings are still there).
- [ ] Settings → Sound → Volume leveling: changing it while a song plays changes that song's volume at once.

### 2.21
- [ ] New: Settings → Sound → Volume leveling (Off / By song / By album). With it on, loud songs are turned down to match the quieter ones, using the ReplayGain numbers your server read from your files. Songs without them (and your iPhone's own files that aren't on the server) play as they are.
- [ ] Changing the setting changes the playing song's volume at once; the sleep timer still fades out smoothly.

### 2.20
- [ ] Smart Shuffle on a long playlist, reshuffled every 100–200 songs: you get through the whole playlist in about twice the fewest shuffles possible (1000 songs, 150 at a time: about 12 shuffles instead of 7), and songs from your last shuffle hardly ever come back in the next. Artists stay spread out; an artist with many songs still turns up in each shuffle.

### 2.19
- [ ] Now Playing's second bar, for the linked group: drag it (or tap it) to move through the group; letting go in another song's piece plays that song from that point.
- [ ] Smart Shuffle favors songs and artists you haven't heard in a while (it's still random: press it a few times and the songs you played recently should turn up later, not never).
- [ ] Playlists and Favorite Songs: songs move only after tapping **Edit** (top right, was Select), by their handles, like Apple Music. Outside Edit, a long press opens the song's menu and a tap plays, without songs starting to move.
- [ ] Reorder Up Next by dragging: the rows move smoothly, without flickering. Letting go never skips to the song you dropped.
- [ ] Open Up Next a few times (with History filled): it opens at the queue ("Continue Playing" at the top), with History above it when you scroll up.
- [ ] Search for something (keyboard up), then tap the mini player: Now Playing fills the whole screen (the cover big, the buttons spread down to the bottom), not squeezed into the top. If it still happens, Copy Debug Log afterwards: it now notes "Now Playing laid out … pt tall".
- [ ] Two linked groups next to each other (in a playlist, Songs, an album, search, or Up Next) show a small gap between their bars: each group's bar stops a little short at its first and last song, with rounded ends, instead of running into the next group's.

### 2.18 (audit fixes, see docs/AUDIT.md)
- [ ] Tapping a song in History (above Up Next) plays it now and keeps the rest of the queue (it used to replace the queue with that one song).

### 2.17
- [ ] Linked groups have names: on the Linked page each group is called after its songs ("Intro → Song", or "First → … → Last" for three or more) unless you give it one.
- [ ] Rename a group: tap the group's name (or ⋯ → Rename…). Leave the name empty, or pick **Use Automatic Name**, to go back to the automatic one. The name reaches your other devices with the next sync.
- [ ] The search box on the Linked page finds groups by their name, a song's title or an artist; sections with a match open by themselves while you search.

### 2.16
- [ ] A playlist with songs that can't be found: tap **"N songs can't be found ›"** at the bottom. The list shows what each was (its name from your server or your Last.fm history) with **Remove**, **Replace** (when your library has a song by that name, e.g. a retagged file) and **Remove All**.
- [ ] Search inside a playlist: pull down for the search box; only matching songs show (title, artist or album) and dragging is off while it has text.
- [ ] Settings → Last.fm (signed in) → **When to scrobble**: after 25/50/75/90 % of a song, or after 1/2/4 minutes (or no limit), whichever comes first, and skip songs of 30 s / 1 min / 2 min or less. Play counts in Stats keep the usual rule.
- [ ] Stats: signed in to Last.fm with no history on this iPhone yet, it's brought in by itself the first time you open Stats (from your server if another device already imported it). Until it's in, Everything says so instead of repeating Linked Player's numbers.
- [ ] Now Playing: play/pause is the same size as previous/next.
- [ ] Now Playing shows "Playing from <playlist>" above the cover, and a "Played N times" pill next to the quality badge.
- [ ] Now Playing with a linked song: its group shows under the volume, one box per song with the playing one lit in the group's color. Tap another to play it.

### 2.15
- [ ] Take more than 20 songs out of a playlist at once (select them → Remove from playlist), or unfavorite many songs: after a sync they stay out, here and on your other devices (they used to come back).
- [ ] Select several songs, some of them linked, then Play Next / Add to Queue: each linked song brings its whole group, in order. The same when swiping a linked song.
- [ ] Now Playing → Sleep Timer → **End of Linked Group** (only shown while a linked song plays): the music stops after the group's last song.
- [ ] Server tab: your account, Offline mode, then Sync, Streaming, Song Cache, iPhone Songs and Server Status, each opening its own page with the same options as before.
- [ ] Last.fm: scrobbles still go out. If Last.fm says the session ended, you're signed out but the waiting scrobbles stay for when you sign in again.

### 2.14
- [ ] **Duplicates** (Library → Duplicates): songs that are in the library twice show together, each with its album, length and where it is. A remaster and the original count as the same; a live version or remix doesn't; songs more than 3 seconds apart in length don't.

### 2.13
- [ ] Installs and opens (2.12's iPhone build failed, so 2.12 and 2.13 come together): offline mode, link from Up Next, the one-artist filter and Earlier Versions are in this one.

### 2.12
- [ ] **Offline mode** (Server tab → Offline Mode, or by itself with no connection): only the iPhone's songs and songs saved in the song cache show and play; Library shows an Offline banner; other rows are hidden or dimmed.
- [ ] **Link from Up Next:** the link button in Up Next, tap songs in order (numbers appear), **Link**: they're linked and moved together in the queue.
- [ ] **One-artist filter** on Songs: sort & filter menu → One Artist…, pick an artist; a chip shows it, tap ✕ or All Artists to go back.
- [ ] Server tab → Sync → **Earlier Versions**: lists the last days (one copy a day, from the first sync of each day; at most 7). Pick a day: each playlist and Favorite Songs says how many songs it had then and how many are missing now; **Restore** puts the missing songs back (in that day's order; songs added since stay), and a deleted playlist comes back. The other devices get it at their next sync. (On the server, the copies are hidden playlists "Linked Player sync history (date)".)

### 2.11
- [ ] Server tab → **Server status**: shows Online and how fast it answers, Navidrome and its version, how many songs, when it last scanned. **Scan for new music** starts a scan (your user must be a Navidrome admin), then Sync now brings new songs in.
- [ ] An ALAC `.m4a` from the server shows **ALAC** (yellow) on the badge, an AAC one shows **AAC**; the quality details say what each means.
- [ ] Server tab → Song Cache → **No limit**: songs stay until the iPhone has less than 2 GB free.

### 2.10
- [ ] At 320 kbps, the restart / previous button works on a song that's still streaming (it starts it again).
- [ ] Songs start faster on mobile data: background saves go one at a time, and syncing after every song now waits up to 15 minutes (log: "Synced … (N KB)").

### 2.9
- [ ] At 320 kbps, a long song (like "Big Black Square") gets saved within a minute or two (debug log: "Saved … in N s"), then jumping anywhere works. If saving fails, a message says so and the log says why.

### 2.8
- [ ] The debug log also has: startup settings, library loads (counts and times), server library and sync times, how long each song took to start, how long music waited for data, links/unlinks and playlist changes, scrobbles sent, Wi-Fi/mobile data changes, app opened/backgrounded.

### 2.7
- [ ] At 320 kbps (or any MP3 setting), start a song that isn't saved yet: a few seconds in it quietly moves to the saved copy, it doesn't restart, and the progress bar jumps anywhere.

### 2.6
- [ ] Start a song that isn't saved yet: if it restarts or the progress bar won't let you jump, copy the debug log right away and paste it to Claude.
- [ ] In a converted (MP3) stream, dragging the progress bar says "Jumps there once the song has loaded" and then jumps there a few seconds later.

### 2.5
- [ ] Settings → About → **Copy debug log** (Settings → Debug Log): copies the last week's errors and warnings, ready to paste; no passwords, tokens or server address in it. Clear empties it.

### 2.4
- [ ] Streamed songs no longer start over around the 3-minute mark. If the stream drops, the song carries on from where it was, with the message "The stream dropped at 3:02, picked up again" (tell Claude if you see it, and your streaming quality).

### 2.3
- [ ] Song menus everywhere in the new order: (Remove from playlist,) Add to playlist, Play next, Add to queue, Favorite, Start radio, Download, Go to album, Go to artist.
- [ ] Songs whose server ids change (after a Navidrome rescan) stay in playlists, favorites and links (found again by their file path).
- [ ] Playlists and Favorite Songs (Select): only the first song of a linked group has a drag handle; the group moves as one.
- [ ] No linking tip while selecting in a playlist.
- [ ] Last.fm history updates by itself once a day (Stats says "checks daily").
- [ ] Black-and-white covers give a gray link bar.
- [ ] Group color sheet (Library → Linked → tap a group's dot): album-cover colors, presets, color wheel, hex code with Paste.
- [ ] Library → Linked shows Everywhere and each playlist's groups; tap a heading to hide or show them.

### 2.2
- [ ] Seeking in a streamed song lands where you tapped and doesn't jump back or replay.
- [ ] Up Next: let go between History and the queue and it settles back on the queue.
- [ ] Battery: a long listening session uses noticeably less than before (compare with ~30% before).
- [ ] The volume slider in Now Playing moves the iPhone's volume (when not on a call).

### Not tried yet (earlier)
- [ ] Linked bars run continuously down a linked group (fixed in 1.3, not re-checked).
- [ ] Play the better copy: an iTunes AAC song whose server copy is FLAC plays the FLAC; the badge shows the real format.
- [ ] The shared Last.fm history arrives from the server (no second import) and Stats → Everything uses it.
- [ ] Sync between the phones: a favorite, a playlist change and a link made on one phone appear on the other.
- [ ] Linking in a playlist and in Favorite Songs (Select → tap songs → Link in the bottom bar).
- [ ] Favorite Songs as a playlist: reorder, Add Music, star on a song adds it.
- [ ] Letter headers on Albums and Artists, A–Z bar jumps.
- [ ] Settings → Last.fm sign-in still works after the move from its own tab.
- [ ] Sleep timer and A–B loop; Save Up Next as a playlist.
- [ ] Song radio.
- [ ] Resume where you left off after the app was closed.

## Android app

### 3.0.15 (not released yet: Queue and Continue Playing)
- [ ] Up Next has two parts: **Queue**, with only the songs you added with Play Next or Add to Queue, and **Continue Playing**, with the rest of your playlist or album. With nothing added, there's only Continue Playing, as before.
- [ ] Play Next puts a song at the top of the Queue, Add to Queue at its end. The Queue plays first, then Continue Playing goes on where it was.
- [ ] Shuffle, on and off, only changes Continue Playing. The Queue stays in your order.
- [ ] Add a song while linked songs are playing: the rest of the linked songs finish first (they're under "Linked Songs"), then the Queue plays.
- [ ] Start another playlist, or tap a song further down in Continue Playing: that song plays, and your Queue comes after it.
- [ ] Drag a song from Continue Playing into the Queue, and one out of it: it lands where you let go, and nothing skips.
- [ ] With Repeat All, songs from the Queue play once and don't come back the next time around.
- [ ] Close the app with songs in the Queue and open it again: both parts are as you left them.
- [ ] Clear empties the Queue, and Undo puts it back.
- [ ] In the car (Android Auto), Next plays your Queue first, and starting another playlist keeps it.

### 3.0.15 (not released yet)
- [ ] Turn Tailscale off (or the server) and open the app: within about 15 seconds Library says "Server not reachable: showing songs you have".
- [ ] Open a playlist: it says how many songs can play. **Show only these** hides the rest, **Show all** brings them back. Favorite Songs has it too, and it's remembered for the next playlist.
- [ ] Play and Shuffle there: the saved songs play one after another, each to its end.
- [ ] Turn Tailscale back on: within about 20 seconds everything is back to normal.
- [ ] The same with songs streamed as MP3 (the mobile quality): they count as saved too, also when they were streamed on Wi-Fi and you're on mobile data now.
- [ ] Now Playing, with only a part of a linked group in the queue: the song boxes show just those songs, like the bar under them. With one song of the group alone, there are no boxes. Tapping a box still plays that song.

### 3.0.14 (Android Auto)
- [ ] In the car: Playlists, Albums, Artists and Songs all show something, and picking a song plays its whole list from there.
- [ ] "Play (an artist) on Linked Player" by voice.

### 3.0.13 (new icon, purple by default)
- [ ] The new icon (two linked play buttons, purple) is on the home screen, in the app drawer and in the recent apps. If the old one stays, restart the phone.
- [ ] With themed icons on (Wallpaper & style), it takes the wallpaper's colors and both play buttons can still be told apart.
- [ ] The app is purple if you never picked a color. If you did pick one, it's still that one, and Settings → Appearance changes it.
- [ ] The home-screen widget's Shuffle button has the same color as the app.

### 3.0.12 (logins from 1Password, newer libraries)
- [ ] Server tab, when not connected: tap Username or Password. 1Password offers your login, and it fills in both.
- [ ] Settings → Last.fm → Sign in with username and password instead: the same with your Last.fm login.
- [ ] After signing in with a login that 1Password doesn't have yet, it offers to save it. Leaving the page without signing in, it doesn't.
- [ ] If connecting fails, what you typed is still there, so you can fix the address and try again.
- [ ] A normal day with it: playing, shuffling, linking, playlists, Stats, the widget, Android Auto and server sync all work as before.

### 3.0.11 (nothing new here)
- [ ] Starts and plays as before: this release is about the iPhone app, and only the number changed here.

### 3.0.9 (simpler code inside; it should look and work as before)
- [ ] A normal day with it: playing, shuffling, linking, playlists, search, Stats, the tabs, the widget, the notification and server sync all work as before.
- [ ] Turning the phone, or coming back to the app, keeps Now Playing open. Back closes it before the page beneath.
- [ ] Linking or unlinking songs in Up Next shows the new order right away.
- [ ] Undo after taking a song out of a playlist (or Favorites) puts back that song only: what you changed since stays.
- [ ] Songs you've picked in Add Music stay picked when a sync changes that playlist meanwhile.
- [ ] Recently Added has the newest songs from your server first (their dates could be up to 11 days off).
- [ ] Songs sorted by artist: a song without a year stays with the rest of its album.
- [ ] "Play the better copy" also counts Apple Lossless (.m4a) songs on your server, and the download window calls them lossless.
- [ ] Android Auto: Smart Shuffle brings songs you haven't heard in a while first, as in the app. Favorites and playlists there show every song, also with "Hide server copies" on.
- [ ] Turning off "Hide server copies" shows both copies right away, everywhere.
- [ ] Suggest Info on an album that only misses its cover looks for one (it said there was nothing to look up).
- [ ] Repeat, set right before the app closes, is still on when you open it.
- [ ] Changing volume leveling while the sleep timer fades out works, and the fade goes on.
- [ ] Playing to a speaker or player on your Wi-Fi: Repeat All with one song in the queue plays it again, and quick volume changes end at the last one you chose.

### 3.0.7 (bug fixes)
- [ ] Android Auto: playing a playlist shuffled, then turning shuffle off on the phone, puts the playlist's own order back. Links made in that playlist count too.
- [ ] Settings → "Hide copies" off, then a server sync: your phone songs stay in their playlists and Favorites, here and on your other devices.
- [ ] "Hide copies" off: songs you played from the phone's own files are still the phone's in History after a sync (they play without a connection).
- [ ] Switching the equalizer from 10 to 15 bands and back keeps your own curve as it was.
- [ ] Importing an equalizer file that writes gains with a plus sign ("+3.0 dB") works.
- [ ] While playing to a speaker or player on your Wi-Fi: the sleep timer's "End of linked group" stops after the group.
- [ ] Reopening the app after songs were deleted: it's on the song you left, or on the next one still there.

### 3.0.4 (album pages in the cover's colors)
- [ ] An album page is all in its cover's colors, and stays that way as you scroll. Text, track numbers, the star and the playing song are easy to read with your own covers: a white one, a black one and a very bright one, in Light and in Dark.
- [ ] The buttons match Apple Music: a small round Shuffle (it still asks which kind), then Play. Albums from your server also have the round Download button.
- [ ] Playlists and Favorite Songs look the same. Dragging a song or a linked group, swiping a song and selecting still work and look right.
- [ ] The tabs and mini player blend into the page's color at the bottom, and go back to normal on other pages.
- [ ] Linked songs' colored bars show clearly on these pages.

### 3.0.2
- [ ] Server sync no longer loses songs: change something (a favorite, a playlist) while a sync is running, right after adding songs on another device. Those songs stay, here and everywhere, after the next syncs.

### 3.0.1 (Liquid Glass)
- [ ] The tabs float in a glass capsule with Search as its own round button beside them, and the mini player is a glass capsule above. Lists scroll behind them, blurred, and the last row of every page can be scrolled clear of them.
- [ ] The highlight slides to the tab you tap. Tapping the tab you're on still goes back to its main page; Search opens with the keyboard up. The search box at the top of Library is gone.
- [ ] Text on the glass is easy to read with bright covers behind it, in Light and in Dark.
- [ ] Pages have a round back button and one glass capsule for their buttons (add, favorite, ⋯). Scroll down and the page fades behind them and its title appears. The phone's own back gesture still works.
- [ ] Library's entries are in one rounded card, and covers have rounder corners.
- [ ] Now Playing has the cover's colors behind it, round glass buttons for favorite, ⋯ and Up Next, and the linked songs in a glass card. Swiping it down still works.
- [ ] Scrolling stays smooth. If it stutters, About → Copy debug log: it now says how many frames were slow.
- [ ] A page with a long name (a playlist): once you scroll, its title fits between the buttons. With a large font size, the tabs and mini player still show all their text.
- [ ] Settings: titles are in full color, only the details are gray. The Month / Year / All Time switch and the pop-up messages are gray, not purple.
- [ ] Battery Saver on (or blur turned off in the phone's settings): the glass becomes nearly solid, and still looks right.
- [ ] A long playlist: dragging a song to the top or bottom edge still scrolls the list. The A–Z bar on Songs, Artists and Albums isn't covered by the tabs.
- [ ] Pages at the end of their list: Suggest Info's Save button is above the mini player, not behind it.
- [ ] Now Playing: the play count pill has a headphones icon, and a song you haven't played yet says "1st play" (was "First play").

### 3.0.0
- [ ] Settings → About shows Version 3.0.0, and it installs over 2.23 as an update (your library and settings are still there).

### 2.23
- [ ] Settings → Sound → Volume leveling now works for server songs at 320/192/128 kbps too (the converted MP3 loses the file's tags; the app now uses the numbers your server read from them). Phone songs without tags use their server copy's numbers, then the loudness scan.
- [ ] Changing Volume leveling changes the playing song's volume at once (it used to wait for the next song).

### 2.22
- [ ] Smart Shuffle on a long playlist, reshuffled every 100–200 songs: you get through the whole playlist in about twice the fewest shuffles possible (1000 songs, 150 at a time: about 12 shuffles instead of 7), and songs from your last shuffle hardly ever come back in the next. Artists stay spread out; an artist with many songs still turns up in each shuffle.

### 2.21
- [ ] While a linked group plays, Now Playing shows a second bar under the group's songs: one piece per song (as long as the song), filling up as the group plays, with the group's **name** and its time played and left. Drag it (or tap it) to move through the group; letting go in another song's piece plays that song from that point.
- [ ] The group bar only shows while the group's songs are queued one after another (all of them, or just some, in the group's order): shuffle so they're apart, or queue only one, and it's gone. Skip ahead and go back within the group: the bar stays.
- [ ] Smart Shuffle favors songs and artists you haven't heard in a while (it's still random: press it a few times and the songs you played recently should turn up later, not never).
- [ ] Up Next shows the link bars beside linked songs (like the song pages), joined between songs of the same group.
- [ ] Rearranging a playlist, Favorite Songs or Up Next: the drag handle has a bigger target, so a touch that just misses it drags instead of playing the song. The other songs of a linked group have an invisible handle in the same place (dragging there moves the group). Letting go of a drag never plays a song.

### 2.20 (audit fixes, see docs/AUDIT.md)
- [ ] Playlists still sync normally (a new file, `sync_phone_keys.txt`, is kept by the app).
- [ ] Casting to the HiBy still works.

### 2.19
- [ ] Back returns to where you were: in Library (and Stats), scroll down a list, open an artist, album or playlist, add songs to a playlist, go back: the list is where you left it. Tapping the tab again still goes back to the top page.

### 2.18
- [ ] Linked groups have names: on the Linked page each group is called after its songs ("Intro → Song", or "First → … → Last" for three or more) unless you give it one.
- [ ] Rename a group: tap the group's name (also in a playlist's Linked list). Leave the name empty, or pick **Use Automatic Name**, to go back to the automatic one. The name reaches your other devices with the next sync.
- [ ] The search box on the Linked page finds groups by their name, a song's title or an artist; sections with a match open by themselves while you search.
- [ ] After updating, all your links are still there (the library database gained a column for the names).

### 2.17
- [ ] A playlist with songs that can't be found: tap **"N songs can't be found ›"** at the bottom. The list shows what each was (its name from your server or your Last.fm history) with **Remove**, **Replace** (when your library has a song by that name, e.g. a retagged file) and **Remove All**.
- [ ] Search inside a playlist: the search box under Play/Shuffle (playlists of 8 songs or more); only matching songs show (title, artist or album) and dragging is off while it has text.
- [ ] Settings → Last.fm (signed in) → **When to scrobble**: after 25/50/75/90 % of a song, or after 1/2/4 minutes (or no limit), whichever comes first, and skip songs of 30 s / 1 min / 2 min or less. Play counts in Stats keep the usual rule.
- [ ] Stats: signed in to Last.fm with no history on this phone yet, it's brought in by itself the first time you open Stats (from your server if another device already imported it). Until it's in, Everything says so instead of repeating Linked Player's numbers.
- [ ] Now Playing: play/pause is the same size as previous/next.
- [ ] Now Playing shows "Playing from <playlist>" above the cover, and a "Played N times" pill next to the quality badge.
- [ ] Now Playing with a linked song: its group shows under the volume, one box per song with the playing one lit in the group's color. Tap another to play it.

### 2.16
- [ ] Take more than 20 songs out of a playlist at once (select them → Remove from playlist), or unfavorite many songs: after a sync they stay out, here and on your other devices (they used to come back).
- [ ] Play next / Add to queue on several selected songs: any linked song brings its whole group, in order. A linked song's menu has **Add just this song to queue**, which adds only that one.
- [ ] Now Playing ⋮ → Sleep timer → **End of linked group** (only shown while a linked song plays): the music stops after the group's last song.
- [ ] On a linked song that isn't its group's first: menu → **Play from here** starts right at that song (tapping it still plays the group from the top).
- [ ] Server tab: your account, Offline mode, then Sync, Streaming, Downloads, Song cache, Phone songs and Server status, each with a short summary and its own page (back with the Server button or the back gesture).
- [ ] Last.fm: scrobbles still go out. If Last.fm says the session ended, you're signed out but the waiting scrobbles stay for when you sign in again.

### 2.15
- [ ] **Duplicates** (Library → Duplicates): songs that are in the library twice show together, each with its album, length and where it is. A remaster and the original count as the same; a live version or remix doesn't; songs more than 3 seconds apart in length don't.

### 2.14
- [ ] Server tab → Sync → **Copy to Navidrome** on: after the next sync, Navidrome's web page shows your favorite songs and albums starred and your playlists as ordinary playlists (same names and songs). Change a playlist or a favorite in the app: Navidrome follows after the next sync. Stars you set in Navidrome yourself stay. Playlists deleted in the app disappear from Navidrome too. Turn it on on one device only (any).

### 2.13
- [ ] Server tab → Sync → **Earlier versions**: lists the last days (one copy a day, from the first sync of each day; at most 7). Pick a day: each playlist and Favorite Songs says how many songs it had then and how many are missing now; **Restore** puts the missing songs back (in that day's order; songs added since stay), and a deleted playlist comes back. The other devices get it at their next sync. (On the server, the copies are hidden playlists "Linked Player sync history (date)".)

### 2.12
- [ ] Server tab → **Server status**: shows Online and how fast it answers, Navidrome and its version, how many songs, when it last scanned. **Scan for new music** starts a scan (your user must be a Navidrome admin), then Sync now brings new songs in.
- [ ] An ALAC `.m4a` from the server shows **ALAC** (yellow) on the badge, an AAC one shows **AAC**; the quality details say what each means.
- [ ] Server tab → Song cache → **No limit** (after reopening the app): Songs in the cache says "(no limit)"; songs stay until the phone has less than 2 GB free.
- [ ] Settings → Watch → Stream cache on the watch → **No limit** reaches the watch at its next sync.
- [ ] Plays and History sync about 15 minutes after a song instead of half a minute; a new favorite or playlist change still syncs within half a minute.

### 2.11
- [ ] The debug log also has: startup settings, library loads (counts and times), server library and sync times, how long each song took to start, how long music waited for data, links/unlinks and playlist changes, scrobbles sent, downloads, Wi-Fi/mobile data changes, app opened/backgrounded.

### 2.10
- [ ] Settings → About → **Copy debug log** (the watch's log is added when the watch is connected): copies the last week's errors and warnings, ready to paste; no passwords, tokens or server address in it. Clear empties it.

### 2.9
- [ ] Library → Linked → **Unlink All** (asks first): every linked group goes, everywhere and in every playlist; Undo brings them back; after a sync they're gone on the iPhone and PC too.

### 2.8
- [ ] Song menus everywhere in the new order: (Remove from playlist,) Add to playlist, Play next, Add to queue, Favorite, Start radio, Download, Go to album, Go to artist.
- [ ] Tap the 2nd song of a linked group: the group plays from its first song.
- [ ] Songs whose server ids change (after a Navidrome rescan) stay in playlists, favorites and links (found again by their file path).
- [ ] Offline mode (Server tab, or automatic with no connection): only songs you have show and play; others are dimmed; Library shows an "Offline" note.
- [ ] Equalizer → "Remember for each headphones": connect different headphones (or a DAC) and each keeps its own EQ.
- [ ] Up Next: long-press a song, tap others in order, then Link: they're linked and moved together in the queue.
- [ ] Media3 1.11 (the player library): playback, notification, lock screen, Android Auto, headphone buttons and the widget all still work.

### 2.7
- [ ] A linked group whose album art is black and white gets a gray bar (after reopening the app).
- [ ] Group color picker (tap a group's color dot in Library → Linked): colors from the album cover, presets, the color wheel and brightness slider, typing or pasting a hex code (paste button), Done / Cancel, Automatic.
- [ ] Library → Linked: tap Everywhere or a playlist's heading to hide or show its groups; stays that way after reopening.

### 2.6
- [ ] The linking tip under a playlist's Play/Shuffle buttons is gone.
- [ ] Last.fm history updates by itself: open the app a day after the last update and Stats → Last.fm shows "updated just now" ("checks daily").

### 2.5
- [ ] In a playlist, linked songs show one drag handle, on the first song; dragging it moves the whole group as one piece, smoothly.
- [ ] A playlist song's ⋯ menu, top to bottom: Remove from playlist, Add to another playlist, Play next, Add to queue, Favorite, Start radio, Download, Go to album, Go to artist (Edit info last, for phone songs).
- [ ] Icons beside the items in every ⋯ menu.

### 2.4
- [ ] Swipe a song right to queue it: a short swipe (purple, Play Next) or a long one (orange, Add to Queue); linked songs come along; works on Songs, albums, playlists, Favorite Songs and search.

### 2.3
- [ ] No more crash ("did not then call startForeground") when headphones, the car or the widget press play/pause while the app is closed: it either resumes the last queue or quietly does nothing.

### 2.2
- [ ] Up Next: let go between History and the queue and it settles back on the queue.

### 2.1 (none of 2.1 has been tried on Android)
- [ ] Bottom tabs: Library, Stats, Server, Settings and Search; Search opens the search page.
- [ ] Settings → Last.fm: sign-in, scrobbles, love favorites, import play counts.
- [ ] Stats tab: recap card, chart drag and tap, top song/artist/album pages, heat map and streaks, New to You, One Year Ago Today, Last.fm import (greyed out when signed out).
- [ ] Favorite Songs page in Playlists: drag to reorder, link songs, Add Music.
- [ ] Letter headers on Songs, Artists and Albums; the A–Z bar jumps to them.
- [ ] Artist page: centered name over a round picture, albums as large covers.
- [ ] Album page: a track's artist only shows when it isn't the album's.
- [ ] Genres are gone from Library and Search.
- [ ] Now Playing: Up Next opens with the playing song at the top; wide Shuffle (hold for Smart shuffle) and Repeat buttons; "Continue Playing · From …"; History above.
- [ ] The ⋮ menu has no Up Next item; the volume bar is thinner and dimmer.

### Linked Player 2.0 switch-over
- [ ] After installing the new app and connecting the server, favorites, playlists and links come back through sync.
- [ ] An Inorder Player backup restores into Linked Player (settings, EQ).
- [ ] Android Auto shows Linked Player (Unknown sources may need turning on again).
- [ ] Old downloads in Music/Inorder Player stay hidden from phone songs.

### Not tried yet (1.6x–1.70)
- [ ] Server sync status in the Server tab says "Last synced …", not an error; the hidden sync playlist exists in Navidrome.
- [ ] Sync guard: a playlist can't lose a big chunk of songs in one sync; "N songs can't be found" shows when songs are missing.
- [ ] Play the better copy: a phone MP3/AAC whose server copy is FLAC plays the FLAC on Wi-Fi at Original quality.
- [ ] Shared Last.fm history: it's uploaded to the server after an import and other devices take it from there.
- [ ] Listening Stats with a big Last.fm history stays responsive (the 1.66 freeze fix).
- [ ] Backup / restore and automatic weekly backup; restore onto a different phone.
- [ ] Home-screen widget (play/pause/next, Shuffle favorites, resumes when the app is closed).
- [ ] Song radio; Save Up Next as a playlist; resume where you left off.
- [ ] DLNA casting to the HiBy R1.
- [ ] Android Auto browsing and voice ("play X on Linked Player").
- [ ] MusicBrainz suggestions in Missing Info → Suggest Info.

## Watch app (no longer updated)

### 2.5
- [ ] Tap the 2nd song of a linked group in a list: the group plays from its first song.

### 2.4
- [ ] Stream cache "No limit" (set on the phone) works: the watch keeps streamed songs until it has less than 2 GB free.

### 2.3
- [ ] The watch's log (inside the phone's Copy debug log) also says when the app opened and how long each song took to start.

### 2.2
- [ ] The watch keeps its own debug log (playback and sync problems); the phone's Copy debug log includes it.

### 2.1
- [ ] Favorite Songs is at the top of Playlists.
- [ ] Songs and Artists have letter headers.
- [ ] Up Next: playing song at the top, Shuffle (shuffles what's next, links kept) and Repeat buttons, then Continue Playing.
- [ ] Media3 1.11: playing on the watch still works.

### Not tried yet
- [ ] The watch and phone find each other after both moved to Linked Player 2.0.
- [ ] Faster sync (watch 1.13): several songs at a time, compressed server files copied as they are.
- [ ] Playing on its own with Bluetooth headphones; streaming from the server over Wi-Fi.
- [ ] Favorites and plays from the watch reach the phone (and Last.fm).
- [ ] Controlling the phone from the watch, and the phone's "Playing on your watch" bar.
- [ ] Tile, complication and overnight sync.

## Server tools (on the server)
- [ ] **Music Tools** (`tools/windows/Music Tools.bat`, copy the whole `tools` folder): opens its own window. Settings shows your folders (taken from the old .bat files the first time) and which programs are there; **Add to desktop** makes a shortcut that opens it without a black window.
- [ ] Music Tools → Check & fix: "Check my music" shows progress, then the report; Rename / Fix and Undo work as before; Settings → Changes log → Show opens the log.
- [ ] Music Tools → Upload: Compare adds the volume tags (switch on), then lists new / changed / removed files by album; Upload sends them with a progress bar, asking first when files would be removed from the server. Stop works, and running it again finishes the rest.
- [ ] Music Tools → Upload (3.0.7): it compares again before it deletes anything. If more files would go than the list showed, or WinSCP printed lines the page can't read, it stops and shows them first.
- [ ] Music Tools → Server check: shows the server's check (needs an SSH key; without one, "Open in a terminal" asks for the password in a console).
- [ ] Music Tools → SD card (Dec 2026, copy the whole `tools` folder again): choose the HiBy's card, then Compare. The numbers look right: songs in other folders are under "to move", not "to copy".
- [ ] Music Tools → SD card: "Move N, copy N" puts the songs in the same folders as on your PC, and Compare then says "The card has the same music as your server".
- [ ] Music Tools → SD card: "Remove N files" asks first, and only deletes the songs that were listed.
- [ ] Music Tools → SD card: eject the card, let the HiBy R1 scan its music again, and it shows and plays everything, covers included.
- [ ] Music Tools → SD card: tick "Also read every song to the end", Compare, and see how long it takes for your card.
- [ ] Music Tools → SD card → Choose what goes on the card (copy the whole `tools` folder again): press None, tick one album, and only that album is copied. Compare again: your ticks are still there.
- [ ] Music Tools → SD card → Only on this PC: tick a song that isn't on your server. It goes on the card, and Remove doesn't list it afterwards.
- [ ] Music Tools → SD card → Needs another name: each file says why, and the name it gets. Tick one, copy it, and the HiBy R1 plays it. Its name on the server is still the same.
- [ ] Music Tools → Unlock key (copy the whole `tools` folder again): restart your PC and press Compare in SD card or Upload. It says your server key is locked, with an **Unlock key** button.
- [ ] Music Tools → Unlock key: the button opens Pageant's passphrase window in front, with the right key. After typing the passphrase, Compare works.
- [ ] Closing the Music Tools window stops it within a few seconds (during an upload: once it's done). Opening it again while it runs brings up the same one.
- [ ] `Upload music.bat` adds ReplayGain tags first (`REPLAYGAIN=yes` at the top; needs `rsgain.exe` from https://github.com/complexlogic/rsgain/releases next to the file). Songs that already have them are skipped. Songs that got tags count as changed and are uploaded again once. Without rsgain it asks whether to upload without tags.
- [ ] After the upload and Navidrome's next scan (Server tab → Server status → Scan for new music), leveling works on every app.
- [ ] The year check reads full dates in the tag (10-18-2023, 2023-10-18, 18/10/2023…) instead of flagging them.
- [ ] On the PC: the music check page has **Rename / Fix buttons** (copy the new `music_fix.py` next to the script too): rename a file, Rename all, Rename folder, "Use the file name" / "Rename to the tag" for titles, "Fill in from the names" for missing tags, "Set the tags to …" for album artist/album/year. The album is checked again right after; **Undo** takes it back; `Documents\Music check changes.txt` lists every change.
- [ ] A two-disc album where one track's name has no disc number now suggests adding it (from the disc tag), instead of removing it from the others.
- [ ] On the PC: **Check music on this PC.bat** (set `LOCAL` to your Lossless folder first) checks the PC's music and opens a report in the browser; it no longer says "Not in the Lossless folder" for every album. Click a problem type to show only those, search, and Copy a suggested name.
- [ ] The name check also lists albums with no cover, small covers and tags that don't match the names (copy the new `music_tags.py` next to `check_music_names.py`).

## Confirmed on a device
- `Upload music.bat` mirrors the PC's Lossless folder to the server (Dec 2026).
- The nightly Navidrome backup makes its copies in `/var/backups/navidrome` (Dec 2026).
- The file name check runs on the server; nested album folders being flagged is fine (Dec 2026).
- Navidrome's Report Real Path is on (Dec 2026).

- **Android 3.0.14:** Linked Player works in Android Auto again; connecting the car no longer freezes the app,
  also when the app was closed before, or is open on the phone while connected (Dec 2026).
- **iPhone 3.0.13:** tapping the 2nd song of a linked group plays the group from its first song; Play from Here
  starts at the song you picked; adding a song to the queue works; Play Next on a
  linked song brings its whole group; linked songs stay together when
  shuffled, also when shuffle is turned on while playing; Now Playing's
  bar and times for a linked group are right, also with only a part of the group queued (Dec 2026).
- **Windows 1.0:** installs; choosing the output device works; songs play; connecting the server by
  its local address works; gapless playback works.
- **iPhone 2.1:** Now Playing fills the screen and its gestures work; Up Next works; Stats works;
  letter headers and the new artist page work; streamed songs no longer stutter between songs.
- **iPhone 1.x:** installs with SideStore; connects through the Funnel address and the library
  loads; plays in the background and on the lock screen; FLAC plays; iTunes songs show and play;
  Last.fm scrobbles; songs are saved ahead ("Saved"); server sync works.
