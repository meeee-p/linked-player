# Linked Player on Windows

The Windows app plays your Navidrome server and the music folders on your PC, and keeps
favorites, playlists, links, plays and History the same as on your phones (through the server).

## Installing

1. Open the newest release on GitHub (Releases → the top one) and download
   **LinkedPlayer-Rust-Preview.msi**. (It's still called the preview; the older Kotlin app,
   LinkedPlayer-Windows.msi, is no longer updated since Dec 2026.)
2. Run it. Windows may warn that the app isn't from a known publisher (it isn't signed with a
   paid certificate): click **More info → Run anyway**.
3. It installs for your Windows account only (no admin rights needed) and adds **Linked Player
   (Rust preview)** to the Start menu.

**Updating:** download the newer .msi and run it; it replaces the old version and keeps your
settings and data. **Uninstalling:** Settings → Apps → Linked Player (Rust preview). Your data stays in
`%APPDATA%\Linked Player` (delete that folder to remove it too).

## First start

1. **Server:** open **Server** (bottom left) and enter your Navidrome address, username and
   password. At home the local address works, like `http://192.168.1.20:4533`. Away from home,
   install Tailscale on the PC and use the server's Tailscale address (`https://….ts.net`).
2. **Music on the PC:** Settings → Library lists the folders the app reads (your Music folder to
   start with). Add or remove folders there. Songs that are also on the server show once (the
   PC's copy).
3. **Last.fm:** Settings → Last.fm → Sign in with Last.fm (your browser opens; allow access there).

## Sound

Settings → Sound:

- **Output:** Windows' default device, or pick one (your DAC).
- **Shared mode** (normal): Windows mixes Linked Player with other sounds. The volume slider,
  equalizer and volume leveling work.
- **Bit-perfect (exclusive mode):** Linked Player takes the device for itself and sends each
  file's samples untouched at their own sample rate (a 96 kHz FLAC arrives at the DAC as 96 kHz).
  Other apps can't play sound meanwhile, and the volume slider, equalizer and leveling are off:
  use the DAC's volume. For Original quality from the server (FLAC as it is), set Server →
  Streaming Quality → Original.
- To check what reaches the device, click the format badge in Now Playing (click the cover in
  the player bar): "To the device" shows the mode and sample rate.

## Using it

- **Play:** double-click a song. Single-click selects; **Ctrl+click** adds songs to the selection
  (in the order they should play) and **Shift+click** selects a range.
- **Link songs:** select them in order, then **Link** in the bar that appears (in a playlist,
  "Link in Playlist" links them only there).
- **Right-click** a song for Play Next, Add to Queue, Add to Playlist, Favorite, Start Radio,
  Go to Album/Artist, Download.
- **Up Next:** the list button at the top right. Drag the handles to reorder; scroll up for History.
- **Media keys** on the keyboard work while the app is open (unless another player has taken them).

## The older Kotlin app

The first Windows app (Kotlin, **LinkedPlayer-Windows.msi**, last version 1.9) is no longer
updated. The Rust app uses the same library, settings and logins, so you can uninstall the old one
(Settings → Apps → Linked Player) whenever you like; your data stays. Don't run both at once: both
would play, scrobble and sync. What the Rust app does differently is in `RUST_PORT_NOTES.md`.

## When something goes wrong

| What you see | Try this |
|---|---|
| "Playback isn't available" | libmpv-2.dll is missing: reinstall the app from the latest release. |
| No sound in bit-perfect mode | Another app may hold the device, or Windows blocks exclusive use: Windows Sound settings → the device → Properties → Advanced → tick "Allow applications to take exclusive control". |
| Can't connect to the server | Check the address in a browser on the PC (`http://…:4533`); away from home, check that Tailscale is on and use the `https://….ts.net` address. |
| The app closed by itself | Start it again: it shows what happened (Copy details) so it can be fixed. |
