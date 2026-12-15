# Audit, December 2026 (Android 2.20 · iPhone 2.18 · Windows (Rust) 2.4.3)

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
sync leaves it where it was. The iPhone has no songs of its own outside the server, so it wasn't
affected.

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
