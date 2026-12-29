# Audits

## Second audit, late December 2026 (3.0.7)

A read of all three apps, the shared code, Music Tools and the builds, for bugs, repeated code and slow
builds. What was fixed is in 3.0.7; the bigger clean-ups follow one app at a time (Windows in 3.0.8, Android in 3.0.9: what they
found is in TO_TEST.md). Not read closely yet:
the iPhone's screens.

**The iPhone's streaming** (the owner's report: "it suddenly stops, or even drops playing the next song", not
with saved songs). Found by playing through Apple's own player on a Mac from a made-up server that answers
like Navidrome 0.64 (whose own code and program were checked too):
- *The first time* the server converts a song, it doesn't know the size yet. The app asked it to guess
  (`estimateContentLength`), and the guess is 2.4% too big. Apple's player played to the last tenth of a
  second, then waited forever for the rest. The next song never came. Once converted, the size is right: that's
  why it went away for saved and already played songs.
- A connection lost during such a song: the player waited forever, and never told the app.
- A connection that went quiet (from Wi-Fi to mobile data): 25 to 55 seconds of silence. With the screen
  off, iOS freezes the app in that time, so the music stayed off.
- A hiccup while the next song was fetched: the player threw that song away. The app missed it, and the music
  stopped.

**Fix:** Apple's player doesn't get to see the network any more (`SongDownload`, `SongLoader`, `StreamCache`;
HISTORY, 3.0.7). CI plays songs through all of these faults with every build (`ios/LinkedPlayerTests`).

**Sync and libraries**
- **Playlists could lose songs in a sync** (found by trying the Windows app against a real Navidrome; Android and
  the iPhone had the same mistake). A song of your own that isn't matched to its server copy yet counts as "only on
  this device" and isn't sent. When the server's song list came in during the sync, the song had a server name by
  the time the result was put in: it looked like one another device had taken out, and left its playlists,
  Favorites and links. Most likely right after connecting a server, or for songs just added to it. A sync now uses
  one set of names from start to end (`Names`, `SyncKeys`, `SyncIds.once`; test in `sync/convert.rs`).
- Your own songs and favorite albums could leave their playlists on every device when their server copy
  wasn't matched ("Hide copies" off, or the song gone from the server): all three apps now keep the server
  name they had, and your copy keeps its place in the list (`SyncNames` in :core, `songs_here` in Rust).
- With "Hide copies" off you can link your own copies and the server's copies of the same songs. In the sync data
  that's one group twice; the second one now stays on this device instead of being dropped (`groupsOnlyHere`).
- Changing servers during a sync or a library load mixed the two: whatever belongs to the old server is dropped,
  its song list before the new one is loaded.
- "Restore from sync history" was lost when that sync failed. It now waits for the next one.
- Android: an older library load could finish after a newer one and win. A half-written song list or cover was kept.

**Playing**
- Reopening with songs gone from the library: the wrong song, or the right one at another song's spot (all three; `SavedPlace`).
- Windows: a server that's gone ran the player through the whole queue (now it stops after 5 songs); a sleep timer that ran out while
  paused stopped the next song; a change of leveling missed the next song, and quiet server songs could be
  turned up into distortion; turning shuffle off after a restart did nothing.
- iPhone: a jump into a linked group's song could make another song start partway in. Changing the sleep
  timer while it faded out left the music quiet.
- Android: "End of linked group" didn't stop while casting. Shuffle from Android Auto forgot the playlist.
- Equalizer files with "+3.0 dB" lost those bands (Android, Windows). Android's own curve got blurred by
  switching between 10 and 15 bands, and could be saved to the wrong headphones at the start.

**Last.fm:** two sends at once could send scrobbles twice and drop others (Windows, iPhone); offline ones waited for the next play (Windows).

**Music Tools:** an upload only deletes files its list showed you, after comparing again; lines of the list it
can't read are shown before anything is deleted; a list it can't read at all deletes nothing; a check that didn't finish says so, instead of blaming the music; a folder rename that
fails halfway is put back.

**Releases:** each is compared with the last *release*, not the last push, so an app whose build failed isn't left out of the next one.

# First audit, December 2026 (Android 2.20 · iPhone 2.18 · Windows (Rust) 2.4.3)

A pass over all three apps and the shared code, looking for bugs, security problems, unintended
behaviour and inconsistencies between the apps. **What it covered:** it went by risk, not line by
line: crashes, losing or wiping data (above all through server sync), what a device on the same
Wi-Fi or a damaged file could do, and places where one app behaves differently from the others.
The apps are about 100,000 lines between them; parts that weren't read closely are listed at the
end.

Everything fixed below builds, and all the unit tests pass (`:core:jvmTest`, Android unit tests,
`cargo test`: 58). None of it has been tried on a device yet (see TO_TEST.md).

## Fixed

### 1. A song that's missing for a while could be taken out of every playlist, on every device (Windows, Android)
**What happened:** sync names each song by its server id. For a song stored on the PC or the
phone, that name comes from its server copy, which the app only knows while the song is in the
library. If a PC song was missing at sync time (an unplugged drive, a renamed music folder, a slow
network drive), it had no server name. To the sync it then looked like you had taken it out of
every playlist and Favorite Songs, and that change went to the server and to the other devices.
On Android the same could happen to phone songs, for example after the storage permission was
taken away or with an SD card removed. `guardRemovals` blocks big removals, but up to 20 songs
per playlist could still go.
**Fix:** each app now remembers every server name it has seen for its own songs: Windows
`sync_keys.json` (`sync::key`, `remember_keys`), Android `filesDir/sync_phone_keys.txt`
(`SyncIds.songKey`, `phoneKeys`). A song that isn't there right now keeps its last name, so the
sync leaves it where it was. (This said the iPhone wasn't affected. It was, for songs from iTunes
or Finder: fixed in the second audit, below.)

### 2. A damaged library file loaded as an empty library, and sync could spread that (Windows, iPhone)
**What happened:** if `library.json` couldn't be read (a cut-off write after a power loss, a sync
tool touching the folder), the app quietly started with no favorites, playlists or links. The next
sync then compared that with the last synced state and read it as "everything was removed by
hand". The damaged file was also overwritten at the next save, so nothing could be recovered.
**Fix:** a file that can't be read is now copied to `library.json.unreadable-<time>` first, the
problem goes into the debug log, and the last synced state is dropped, so the next sync takes the
server's copy back instead of sending the empty one. Windows `store::load_checked`, iPhone
`Files.loadChecked`. Every other saved file is kept the same way. Android keeps its library in a
database, so this didn't apply there.

### 3. Tapping a song in History replaced the whole queue (Windows, iPhone)
**What happened:** on Android, tapping a History song plays it and keeps the rest of the queue.
On Windows and the iPhone it threw the queue away and played only that one song.
**Fix:** it goes in right after the playing song and starts, and Up Next is kept, the same on all
three (Windows `player::play_from_history`, iPhone `Player.playFromHistory`).

### 4. The casting server accepted endless header lines (Android)
**What happened:** `LanServer` (the small web server the HiBy or another DLNA player fetches songs
from) capped each header line's length but not how many there were. A device on the same Wi-Fi
could keep sending header lines until the app ran out of memory and closed. It couldn't read
anything: every request needs the random key.
**Fix:** a request with more than 64 header lines is dropped.

### 5. Menu icons for the new selection menu (Windows, already in 2.4.2)
"Add 3 Songs to Playlist…", "Remove 3 Songs from Playlist" and "Link" had no icons in the
right-click menu. They now get the same icons as the single-song items.

## Checked and fine

- **Crashes:** the Windows app has no `unwrap()` on anything that can fail at run time (the ones
  left are fixed patterns, tests, and mutexes; a crash is logged by the panic hook). Android's `!!`
  uses are on values that can't be null there (Compose state read once per frame). iPhone: the one
  `first!` in Stats is guarded (an empty period returns early); no `try!`.
- **Saving files:** Windows writes to a temporary file and then swaps it in, in order, so an older
  write never replaces a newer one. The iPhone writes `.atomic`. Android's sync files use a
  temporary file and a rename.
- **Logins:** none of the apps stores your server password: only the Subsonic token and salt
  (md5 of password + salt). A new random salt each time you connect. TLS uses the system's
  certificates (Windows `RootCerts::PlatformVerifier`).
- **Debug logs:** server addresses, Subsonic `u/t/s/p`, IPs and e-mail addresses are blanked in
  every app (`DebugText.redact`, tested).
- **Android's open doors:** the art provider for Android Auto only takes a song number, so it
  can't be used to read other files. The casting server needs a random key on every request.
- **Last.fm sending** can't get stuck: every way out of the send loop clears the "sending" flag.
- **Up Next editing** (remove, move, jump) checks positions before touching the queue on Windows
  and the iPhone.

## Known and left as they are (worth knowing)

- **Plain http is allowed** on all three apps (Android `usesCleartextTraffic`, iPhone
  `NSAllowsArbitraryLoads`, Windows accepts `http://`). It has to be: a Navidrome address on
  Tailscale or at home is often plain http, and the casting server is http. Over Tailscale the
  connection is encrypted anyway. Over the open internet, use the https (Funnel) address.
- **The server token is kept in normal app settings** (Android SharedPreferences, iPhone
  UserDefaults, Windows `server.json` in `%APPDATA%`). Only the app (or your Windows account) can
  read them. For a music server that's usual, but the token lets anyone who has it use the server
  as you, so moving it to the iPhone Keychain or Windows Credential Manager would be safer. Not
  done here: it changes how the login is stored, and the iPhone part can only be tested on a Mac.
  Added to TODO.md.
- **The Windows app's data folder** holds your server token and Last.fm session in plain JSON
  (`server.json`, the prefs). The same as the Kotlin app was. Don't share the folder.

## Not covered closely

The watch and the Kotlin Windows app (no longer updated); Android Auto's browse tree; the tag
editor and MusicBrainz suggestions; the EQ maths; the iPhone's views beyond Now Playing and the
Linked page; the server tools in `tools/`. These had no reported problems and weren't read line by
line.
