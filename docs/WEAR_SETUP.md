# Linked Player on your watch

**No longer updated since Dec 2026.** The last watch app, 2.5, is in release
[build-85](https://github.com/meeee-p/linked-player/releases/tag/build-85) and still works with the phone.

The watch app does two things:

- **Plays music by itself** through Bluetooth headphones, with no phone needed. It copies your
  Favorite Songs, favorite albums and the playlists you choose from the phone (on the phone:
  Settings → Watch, or a playlist's ⋮ → Copy to watch). Songs from your server are copied as
  MP3 320; songs that are only on the phone are copied as they are. Shuffle keeps linked songs
  together, just like on the phone. The watch syncs whenever you open Linked Player on it (or tap
  **Sync now**); copying is much faster when the watch is on Wi-Fi and charging.
- **Streams your whole server library** when your server has a Tailscale Funnel address (see
  `SERVER_SETUP.md`): on the phone, Settings → Watch → "Server address for the watch". Songs that
  aren't copied play straight from the server as MP3 320 over Wi-Fi or LTE (a cloud icon marks
  them), and syncing downloads copied songs straight from the server, which is much faster. A
  "Stream from server" switch on the watch's first screen turns streaming off.
- **Favorites and Last.fm:** the star in the watch's Now Playing favorites a song. Songs you
  play on the watch count as plays, show up in History, and are scrobbled to Last.fm with the
  time you played them. They're sent through the phone, so if it's out of reach they wait on the
  watch and go across the next time it's connected.
- **Keeps what it streams:** songs streamed on the watch are saved on it as they play (500 MB by
  default, about 120 songs; change it or clear it on the phone in Settings → Watch), so playing
  them again uses no data and works offline. A filled cloud marks those; an outlined cloud means
  the song streams each time.
- **Up Next:** the queue button in the watch's Now Playing shows what's coming; tap a song to
  jump to it.
- **Control it from the phone:** while the watch plays, the phone shows "Playing on your watch"
  above its mini player, with play/pause and next. Tap it for previous, favorite, progress and the
  watch's Up Next (tap a song there to jump to it).
- **Controls the phone** ("Control phone"): what's playing with the album art, progress around
  the edge, play/pause, skip and favorite; the crown changes the phone's volume; browse the
  phone's library to start music there.

Works with any Wear OS 3 or newer watch paired to the phone, including the Pixel Watch series.

## Install it (one time)

The app isn't on the Play Store, so the watch app goes on through the watch's wireless debugging,
using a Windows PC on the same Wi-Fi as the watch.

1. **Update the phone app first** to the same build: install `LinkedPlayer.apk` on the phone.
2. **Get adb (Android's install tool) on the PC.** Download **SDK Platform-Tools for Windows** from
   <https://developer.android.com/tools/releases/platform-tools>, then right-click the zip →
   **Extract All…** and extract it to `C:\` so you end up with a `C:\platform-tools` folder.
   (Or, if you use winget: `winget install Google.PlatformTools`, open a new PowerShell window
   afterwards, skip the `cd` in step 4, and type `adb` instead of `.\adb` below.)
3. **Download the watch app.** From the same GitHub release as the phone app, download
   `LinkedPlayer-Watch.apk`. It goes to your **Downloads** folder.
4. **Open PowerShell in the tools folder:** press Start, type **PowerShell**, open it, and run:
   ```powershell
   cd C:\platform-tools
   ```
   Keep this window open for the steps below.
5. **Turn on developer options on the watch:** Settings → System → About → Versions, then tap
   **Build number** seven times.
6. **Turn on Wi-Fi on the watch** (Settings → Connectivity → Wi-Fi), on the same network as the
   PC. Keep the watch on its charger if it keeps turning Wi-Fi off.
7. **Turn on wireless debugging:** Settings → Developer options → **Wireless debugging** → on.
8. **Pair:** tap **Pair new device**. The watch shows an address like `192.168.1.42:37123` and a
   six-digit code. In PowerShell (with your watch's address):
   ```powershell
   .\adb pair 192.168.1.42:37123
   ```
   and type the code. If Windows asks whether to allow adb through the firewall, choose **Allow**
   (private networks are enough).
9. **Connect:** back on the Wireless debugging screen the watch shows another address (the port is
   different). In PowerShell:
   ```powershell
   .\adb connect 192.168.1.42:40123
   ```
   `.\adb devices` should now list the watch as `device`.
10. **Install:**
    ```powershell
    .\adb install -r "$env:USERPROFILE\Downloads\LinkedPlayer-Watch.apk"
    ```
    It says **Success** when it's done. (Saved it somewhere else? Type `.\adb install -r `
    with a space at the end, then drag the APK file into the PowerShell window and press Enter.)
11. Turn wireless debugging off again on the watch to save battery.

"Linked" now shows in the watch's app list.

## Updating

Download the new `LinkedPlayer-Watch.apk`, then repeat steps 4, 7, 9 and 10 (pairing is
remembered). Keep the phone and watch apps from the same release.

## If adb has trouble

- **"'adb' is not recognized" / "The term 'adb' is not recognized":** you're not in the tools
  folder. Run `cd C:\platform-tools` and use `.\adb` (with the `.\` in front).
- **Pairing or connecting times out:** check the PC and watch are on the same Wi-Fi (not a guest
  network), that the address and port are the ones the watch shows right now (they change each
  time wireless debugging is turned on), and that the firewall prompt was allowed.
- **"failed to connect" after it worked before:** turn wireless debugging off and on again on the
  watch and use the new address in step 9.
- **"INSTALL_FAILED_UPDATE_INCOMPATIBLE":** an older copy was installed with a different signing
  key. Remove it first with `.\adb uninstall com.linkedplayer.app`, then install again.

## If it says "Can't reach your phone"

- Open Linked Player on the phone once after installing or updating it.
- Check the watch is connected to the phone (Bluetooth on, watch shows as connected in the
  Pixel Watch app).
- The phone and watch apps must come from this project's releases: they're signed with the same
  key, which Wear OS requires before it lets them talk.
