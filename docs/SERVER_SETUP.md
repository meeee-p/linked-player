# Stream your music from anywhere: Navidrome + Tailscale on Arch Linux

This sets up a free music server on your Arch machine that Linked Player can stream from, at home or away. It takes about 15 minutes. The machine needs to stay on (and not suspended) while you're streaming.

Replace `YOU` below with your username.

## 1. Install Navidrome

Navidrome is in the official repos (`extra`), and pulls in `ffmpeg`, which it uses to convert songs for lower-quality streaming.

```sh
sudo pacman -S navidrome
```

The package installs:

- `/etc/navidrome/navidrome.toml`: the config file
- `navidrome.service`: runs as its own `navidrome` user, with data in `/var/lib/navidrome`

## 2. Point it at your music

Edit the config:

```sh
sudoedit /etc/navidrome/navidrome.toml
```

Set your music folder (keep anything else that's there):

```toml
MusicFolder = "/home/YOU/Music"
Port = 4533
```

### If your music is in your home folder (most people)

Arch's `navidrome.service` has `ProtectHome=yes`, which hides `/home` from the service, and Arch home folders are private (`700`) by default. Two small changes let Navidrome read your music without opening up the rest of your home folder.

1. Let the service see `/home`, read-only:

   ```sh
   sudo systemctl edit navidrome
   ```

   In the editor that opens, add these lines in the marked area, then save:

   ```ini
   [Service]
   ProtectHome=read-only
   ```

2. Give the `navidrome` user read access to just your music. The last line covers files you add later.

   ```sh
   sudo setfacl -m u:navidrome:x /home/YOU
   sudo setfacl -R -m u:navidrome:rX /home/YOU/Music
   sudo find /home/YOU/Music -type d -exec setfacl -d -m u:navidrome:rX {} +
   ```

**Alternative:** keep the music somewhere outside `/home`, like `/srv/music`. Set `MusicFolder = "/srv/music"`, make the files readable (`sudo chmod -R a+rX /srv/music`), and skip both steps above.

## 3. Start Navidrome

```sh
sudo systemctl enable --now navidrome
systemctl status navidrome        # should say "active (running)"
```

Open http://localhost:4533 in a browser on that machine and create your account (the first account is the admin). Give it a few minutes to scan your library.

If no songs show up, check the log for "permission denied":

```sh
journalctl -u navidrome -e
```

## 4. Install Tailscale

Tailscale makes a private, encrypted network between your own devices, so your phone can reach this machine from anywhere without forwarding ports on your router. The personal plan is free.

```sh
sudo pacman -S tailscale
sudo systemctl enable --now tailscaled
sudo tailscale up                 # opens a link to sign in
tailscale ip -4                   # your machine's Tailscale address, like 100.101.102.103
```

On your phone, install **Tailscale** from the Play Store and sign in with the **same account**.

**Firewall:** if you run `ufw` or `firewalld`, allow Navidrome on the Tailscale interface only.

```sh
sudo ufw allow in on tailscale0 to any port 4533 proto tcp
# or, with firewalld:
sudo firewall-cmd --permanent --zone=trusted --add-interface=tailscale0 && sudo firewall-cmd --reload
```

## 5. Connect Linked Player

1. Make sure Tailscale is switched on in the phone's Tailscale app.
2. In Linked Player, open the **Server** tab.
3. Server address: `http://` + the Tailscale address + `:4533`, for example `http://100.101.102.103:4533`.
4. Enter your Navidrome username and password, and tap **Connect**.

Your server's songs appear in your Library alongside the songs on your phone. The app syncs automatically when it opens; tap **Sync now** after adding a lot of new music.

### Optional: HTTPS address

Traffic over Tailscale is already encrypted. If you'd still like a proper `https://` address:

```sh
sudo tailscale serve --bg 4533
tailscale serve status            # shows something like https://yourmachine.your-tailnet.ts.net
```

Then use that `https://…ts.net` address in the app instead. (You may need to enable HTTPS certificates once in the Tailscale admin console, under DNS.)

**Keep it private.** Tailscale can also open an address to the whole internet (Funnel). Leave that off: anyone could
reach Navidrome's login page. [SERVER_SECURITY.md](SERVER_SECURITY.md) says how to check that it's off, how to turn it off, and
how to secure the rest of the server.

## Keep it running

- **Starts on boot:** `enable --now` above already takes care of that, for both services.
- **Stop it from sleeping:** on a desktop, turn off automatic suspend in your desktop's power settings. On a dedicated box with no desktop:

  ```sh
  sudo systemctl mask sleep.target suspend.target hibernate.target hybrid-sleep.target
  ```

- **Updates:** `sudo pacman -Syu` updates both. Your `systemctl edit` override is kept across updates.

## App settings worth knowing

- **Streaming quality:** separate choices for Wi-Fi and mobile data. Original keeps lossless files lossless; 320/192/128 kbps has the server convert to MP3 (using ffmpeg), which uses less data.
- **Load ahead:** the next songs in your queue download in the background while you listen, so they start instantly and keep playing through weak signal. "Next 3 songs" is the default.
- **Song cache:** songs you've played stay on your phone (1 GB by default), so replaying them uses no data.

## Music Tools (the easy way, on Windows)

`tools/windows/Music Tools.bat` opens one window for everything below: no settings to change in
Notepad, no black windows. Copy the `tools` folder to your PC (keep `windows` inside it) and
double-click `Music Tools.bat`. The first time:

1. **Settings**: choose your Lossless folder, type the WinSCP site name, the server's music folder
   and your server login (user@server). They're saved as you type (in
   `%APPDATA%\Linked Player\Music Tools\settings.json`); values already set in the old .bat files
   are read in the first time. The page also shows which programs are missing (WinSCP, rsgain,
   mutagen, ssh) and where to get them, and **Add to desktop** makes a "Music Tools" shortcut.
2. **Check & fix**: "Check my music", then the same report and Rename / Fix buttons as below.
3. **Upload**: the Volume leveling tags switch, **Compare** (adds the tags, then lists new, changed
   and to-be-removed files by album; nothing is sent yet), then **Upload N files** with a progress
   bar. Details shows WinSCP's own output.
4. **SD card**: puts the music you choose, from the server and from this PC, on a music player's card
   (the HiBy R1's), in the same folders. See "A music player's SD card" below.
5. **Server check**: runs the server's check over SSH and shows what it says. It needs an SSH key
   (the window can't type a password); without one, **Open in a terminal** runs it in a console
   that asks for the password.

It needs Python (as below). It's a small web page served on 127.0.0.1 only, shown in an Edge
window, and it stops by itself when you close the window (after an upload that's still running
finishes). The .bat files below still work the same way.

### A music player's SD card

Music Tools → **SD card** compares the card with the server's music folder (the one in Settings), and
puts on it what you tick:

1. Put the card in your PC, or connect the player with its cable. Choose the folder that holds all of
   the card's music, or the card itself. The artist folders will go right inside the folder you choose.
2. **Compare** lists what's different. Nothing changes yet. Tick **Also read every song to the end**
   now and then to find damaged songs. It's slow, because it reads the whole card.
3. **Choose what goes on the card**: tick artists, albums or single songs, in three lists.
   - **From the server**: everything is ticked at first. New music gets ticked by itself, until you press
     **None** and tick only what you want.
   - **Only on this PC**: music in your Lossless folder that isn't on the server. It goes on the card, not to the server.
   - **Needs another name**: see below.

   Your ticks are kept for next time. Unticking something never removes it from the card.
4. **Move N, copy N** first moves songs that are already on the card to the folders they have on the
   server (nothing is copied again for that), then copies what's ticked. It comes from
   your PC when it has the same file as the server, and from the server when it doesn't.
5. **Remove N files** deletes songs that are neither on the server nor on this PC. It's a separate button, and it asks first.
   This can't be undone.

Then eject the card in Windows and let the player scan its music again. Playlists and favorites made on
the player itself may lose songs that moved, because the player remembers where each file was.

- **Needs another name:** memory cards don't allow `< > : " | ? * \`, invisible characters, names that end with a dot or
  a space, or two names that differ only in capitals. The page says which of these it is for each file, and the name it
  would get on the card ("01 - Who: Me?" becomes "01 - Who - Me"). Tick it and it goes on the card under that name.
  Nothing is renamed on the server or this PC.
- Covers (`.jpg`, `.png`), lyrics (`.lrc`) and `.cue` files go along with the songs. Anything else on the
  card is left alone.
- If the server's list doesn't arrive complete, or the card changed since you compared, nothing happens.
- Everything it moved, copied or removed is in **Show the card's log**
  (`%APPDATA%\Linked Player\Music Tools\sd-card.txt`).
- It uses the same WinSCP site as Upload. The login needs to be able to run commands on the server (it can
  if PuTTY works with it).

## Uploading music from Windows

To keep the server's `Lossless` folder the same as the one on your PC, use
`tools/windows/Upload music.bat` from this repository. It sends only new or changed files, and
removes from the server what you deleted or renamed on the PC, so a renamed album doesn't end up
there twice. It shows what would change first and asks before doing anything.

1. Install **WinSCP** (free, https://winscp.net). It talks SFTP like FileZilla.
2. In WinSCP: **Tools → Import Sites → FileZilla** (or add the server by hand), and save the site
   as **Music server**, with its password or key.
3. Open `Upload music.bat` in Notepad and set the two folders at the top: `LOCAL` (the
   `Lossless` folder on your PC) and `REMOTE` (the `Lossless` folder on the server, e.g.
   `/home/you/Music/Lossless`).
4. Double-click it. It lists what would be uploaded or removed, then asks **y/n**.

**Volume leveling (ReplayGain).** With `REPLAYGAIN=yes` at the top of the file (the default),
songs without ReplayGain tags get them before anything is compared, using **rsgain** (free:
download the Windows zip from https://github.com/complexlogic/rsgain/releases and put
`rsgain.exe` next to `Upload music.bat`). It runs `rsgain easy -S -m 4` on `LOCAL`: track and
album numbers at -18 LUFS, albums by folder, songs that already have tags skipped. The tags only
say how loud a song is; the sound isn't changed. Navidrome reads them at its next scan and sends
them with each song, and every app uses them when Volume leveling is on (Settings → Sound), also
for songs streamed at 320/192/128 kbps. The tags are added on the PC, not the server, so the two
copies stay the same; songs that get tags count as changed and are uploaded again once. Set
`REPLAYGAIN=no` to skip this.

Treat the PC as the master copy: anything in the server's `Lossless` folder that isn't on the PC
is removed (after the preview). If the server's file name watcher is set up (below), it checks
the uploaded albums a minute later.

### Checking and fixing music on your PC before uploading

`tools/windows/Check music on this PC.bat` runs the same check as the server (names, cover art,
tags) on the PC's `Lossless` folder and opens the result in your browser. The page shows:

- how many albums are right, and what kinds of problems there are (click one to show only those);
- a search box, and every album to fix with its files and the suggested names;
- **buttons that fix them**: Rename (or Rename all) for file names, Rename folder for album
  folders, and for tags "Use the file name", "Rename to the tag", "Fill in from the names" and
  "Set the tags to …". Each album is checked again right after a fix.

Renames stay inside the album's folder and never replace another file. **Undo** (at the bottom
of the page after each fix) takes changes back one at a time, and every change is listed in
`Documents\Music check changes.txt`. Cover art and folders in the wrong place are still for you
to fix. Keep the black window open while you use the page; close it when you're done.

1. Install **Python 3** (free, https://www.python.org/downloads/; tick "Add python.exe to PATH"),
   or run `winget install Python.Python.3.12` in a terminal. The first run also installs the free
   `mutagen` package, which writes the tags.
2. Put `check_music_names.py`, `music_fix.py` and `music_tags.py` from `tools/` in the same folder
   as the `.bat` (or keep the repository's layout, `tools\windows\` below them).
3. Open the `.bat` in Notepad and set `LOCAL` to your `Lossless` folder (the same as in
   `Upload music.bat`).
4. Double-click it.

The check accepts the `Lossless` folder itself, the folder that holds it, or any folder with the
Artist folders right inside. Renamed songs are new files to Navidrome after the upload; the apps
follow them by their path when they sync (Navidrome's **Report Real Path** must stay on), so links,
favorites and playlists carry over.

**Why not FileZilla?** Its synchronized browsing with "Overwrite if source file is newer" also skips
unchanged files, but it never deletes, so every renamed file or folder is left behind on the
server as a duplicate.

**Renaming files you've already listened to.** Recent Navidrome versions (0.55 and newer) keep a
song's id when its file is renamed or moved, as long as its tags don't change, so playlists and
links keep it. Older versions give it a new id; the apps then show it under "N songs can't be
found" in playlists. Check with `navidrome --version` (the owner's server runs 0.64, so renames are safe).

## Converting the library ahead of time

When an app streams a lower quality (320 kbps MP3, say), Navidrome converts the FLAC while you
listen. It can keep every converted song in its **transcoding cache**, so the next time it's
sent straight away. `tools/prepare_converted.py` fills that cache for the whole library at once.
(Navidrome can't use MP3 or Opus files you make yourself as versions of your FLACs: in the music
folder they'd show up as duplicate songs. The cache is the way it keeps converted copies.)

1. Make the cache big enough. The script tells you the size before it starts (roughly 140 MB per
   hour of music for MP3 320, 85 MB for Opus 192). In `/etc/navidrome/navidrome.toml`:
   ```toml
   TranscodingCacheSize = "80GB"
   ```
   then `sudo systemctl restart navidrome`. The cache lives in Navidrome's data folder
   (`/var/lib/navidrome/cache`); check there's room with `df -h /var/lib/navidrome`.
2. Run it on the server (it talks to Navidrome directly, not over the internet), inside `tmux`
   or `screen` so it keeps going if you disconnect:
   ```sh
   curl -LO https://raw.githubusercontent.com/meeee-p/linked-player/main/tools/prepare_converted.py
   python3 prepare_converted.py --user YOUR_NAVIDROME_USER                    # MP3 320 + Opus 192
   python3 prepare_converted.py --user YOUR_NAVIDROME_USER --formats mp3:320  # MP3 only
   ```
   It asks for your password, shows the space needed and asks before starting. Converting takes
   a while (it uses two CPU cores; `--workers 4` for more); running it again is quick, so run it
   after adding new music too.

Opus needs Navidrome's "opus" conversion, which is there by default, and `ffmpeg` with libopus
(Arch's `ffmpeg` has it).

## The hard drive going to sleep

A sleeping drive takes 5 to 10 seconds to spin up, so the first song after a quiet spell waits.
`hdparm` sets how long the drive stays idle before it sleeps.

```sh
sudo pacman -S hdparm smartmontools
lsblk -o NAME,SIZE,ROTA,MODEL          # ROTA 1 = a spinning drive; note its name (sda, sdb…)
sudo hdparm -C /dev/sda                # "active/idle" = spinning, "standby" = asleep
sudo hdparm -B /dev/sda                # power management level (APM), if the drive has one
```

Try a setting (lasts until the next reboot):

```sh
sudo hdparm -B 254 -S 242 /dev/sda     # sleep after 1 hour idle
```

- **`-S`** is the idle time before sleeping: `0` = never; `1`–`240` = that many × 5 seconds
  (`120` = 10 min, `240` = 20 min); `241`–`251` = (n − 240) × 30 minutes (`242` = 1 hour,
  `244` = 2 hours).
- **`-B`** is the drive's own power saving: `1`–`127` let it spin down by itself, `128`–`254`
  don't (`254` = least saving), `255` turns it off. Some drives don't have it ("not supported" is
  fine).

To keep it after reboots, a udev rule applies it whenever the drive appears (all spinning drives;
change the numbers as you like):

```sh
echo 'ACTION=="add|change", KERNEL=="sd[a-z]", ATTR{queue/rotational}=="1", RUN+="/usr/bin/hdparm -B 254 -S 242 /dev/%k"' | sudo tee /etc/udev/rules.d/69-hdparm.rules
sudo udevadm control --reload && sudo udevadm trigger
```

Drives in a USB enclosure often ignore `hdparm`. Western Digital Green/Blue drives also park their
heads after 8 seconds on their own (a separate timer, changed with `idle3ctl` from `idle3-tools`).
Check what happens with `sudo smartctl -A /dev/sda` (`Start_Stop_Count`, `Load_Cycle_Count`) today
and in a few days: big jumps mean it's still sleeping or parking a lot.

## Checking file names

Linked Player finds a song again by its file path when Navidrome gives it a new id (after a rescan
or a moved music folder), so playlists and links don't lose it. That works best when every file
follows one format:

```
Lossless/Artist Name/Album Year - Album/Track Number - Track Name.flac
Lossless/Radiohead/1997 - OK Computer/01 - Airbag.flac
```

Albums with more than one disc put the disc number first, on every track (and one-disc albums
don't use it):

```
Lossless/Pink Floyd/1979 - The Wall/1-01 - In the Flesh.flac
Lossless/Pink Floyd/1979 - The Wall/2-01 - Hey You.flac
```

`tools/check_music_names.py` (in this repository) lists every folder that doesn't, as a
spreadsheet. Copy it to the server and run it on the folder that holds `Lossless`:

```
python3 check_music_names.py /path/to/music -o ~/music-name-check.csv
```

It only reads (nothing is renamed). Open the `.csv` in Excel, Google Sheets or LibreOffice: one
row per folder and problem, with how many files, a few examples and a suggested name where it can
guess one ("2. Paranoid Android" → "02 - Paranoid Android", "Homogenic (1997)" → "1997 - Homogenic").
It also catches a disc number on a one-disc album, tracks missing their disc number on a
multi-disc album, and two files with the same number.

**Cover art and tags** are checked too (keep `music_tags.py` next to the script; it reads FLAC,
MP3, M4A/ALAC, Ogg and Opus tags without anything to install):

- an album with no cover (no `cover.jpg` / `folder.jpg` / `front.jpg` in the folder and no picture
  inside the files), a cover smaller than 500 × 500 (blurry on the phone), and pictures over 8 MB
  inside every file;
- tags that don't match the names: album artist vs the Artist folder, album and year vs the album
  folder, track and disc numbers and the title vs the file name. Case, accents and punctuation are
  ignored (file names can't hold `?` or `:`), so "Björk" matches a `Bjork` folder and
  "In the Flesh?" matches `01 - In the Flesh`. The spreadsheet shows what the tag says.

Since the apps show what the tags say, a tag that doesn't match is usually the one to fix (with a
tag editor such as Mp3tag on the PC, then upload again). Skip either check with `--no-art` or
`--no-tags`. Albums in an extra folder inside the album folder (like `CD1/`) are flagged as well;
that's only a note, they still play fine.

### Checking new music automatically

Two ways, use either or both. Both check only the albums added, moved or changed since the last
check (plus any that still had problems), so they're quick even on a big library. Set up once,
on the server:

```sh
sudo pacman -S inotify-tools          # for the automatic watcher
mkdir -p ~/linked-player-tools && cd ~/linked-player-tools
for f in check_music_names.py music_tags.py check-music watch-music; do
  curl -LO "https://raw.githubusercontent.com/meeee-p/linked-player/main/tools/$f"
done
chmod +x check-music watch-music
```

If your music isn't in `~/Music`, say where (and, optionally, where to send phone notifications):

```sh
mkdir -p ~/.config/linked-player
cat > ~/.config/linked-player/check-music.conf <<'CONF'
MUSIC="$HOME/Music"
# NOTIFY="https://ntfy.sh/music-check-7fq2k"
CONF
```

**Automatically after each upload (recommended).** A small service watches the music folder and
runs the check a minute after files stop arriving, so it fires once per FileZilla upload, not once
per file:

```sh
mkdir -p ~/.config/systemd/user
curl -L -o ~/.config/systemd/user/music-name-watch.service \
  https://raw.githubusercontent.com/meeee-p/linked-player/main/tools/systemd/music-name-watch.service
systemctl --user daemon-reload
systemctl --user enable --now music-name-watch
sudo loginctl enable-linger "$USER"   # keeps it running when you're not logged in
```

See what it found with `journalctl --user -u music-name-watch -n 30`, or in the spreadsheet below.

**By hand after uploading.** Run `~/linked-player-tools/check-music` in an SSH session, or, from
Windows without opening a terminal, use `tools/windows/Check music.bat` from this repository:
change the `SERVER=` line to the user and address you use in FileZilla (like
`you@192.168.1.20`), put it on your desktop and double-click it after an upload. It asks for your
password (as FileZilla does) and shows the result. `check-music --all` checks the whole library.

What you get either way:

- **`~/music-name-problems.csv`**: the spreadsheet of what still needs fixing; it's deleted once
  everything passes. Fixed folders drop off it at the next check.
- **A notification on your phone** (optional): install the free **ntfy** app, subscribe to a topic
  only you know (e.g. `music-check-7fq2k`), and set `NOTIFY=` to `https://ntfy.sh/<that topic>`
  in `check-music.conf`. You get a message listing the folders whenever new music doesn't follow
  the format.
- Nothing is ever renamed.

(Earlier versions of this guide used a 15-minute timer. If you set that up:
`systemctl --user disable --now music-name-check.timer` and delete the two
`music-name-check.*` files from `~/.config/systemd/user`.)

**Report the real path.** By default Navidrome tells apps a path made from the tags, not the
real one. The tag-made path also works for finding songs again, but only the real one survives
tag edits. Turn it on either way (both work in Navidrome 0.64):

*In Navidrome's web page* (open your server's address in a browser on the PC): click your user
icon (top right) → **Players**. Each app that has connected shows up there (Linked Player on each
phone, iPhone and PC, possibly once per device). Click each one, switch on **Report Real Path**,
and Save.

*In the config file*, for every player at once, including ones that connect later:

```sh
sudoedit /etc/navidrome/navidrome.toml
```

```toml
[Subsonic]
DefaultReportRealPath = true
```

```sh
sudo systemctl restart navidrome
```

This only sets the default for players Navidrome hasn't seen yet. For the ones already listed,
switch them on in the web page as above (or delete them there, and each comes back with the new
default the next time that app connects).

Then run **Sync now** in each app (Server tab) so it picks up the real paths.

## Backing up Navidrome

Navidrome's database (`/var/lib/navidrome/navidrome.db`) holds the hidden "Linked Player …"
playlists: your playlists, favorites, links, play counts, History and the Last.fm history parts,
for every device. `tools/backup-navidrome` copies it every night and keeps the last 7 days, one
copy per day (`/var/backups/navidrome/navidrome-2026-12-04.db.gz`, …). It also warns on your
phone (with ntfy, optional) when the copy fails or a disk has less than 10% free.

```sh
sudo pacman -S sqlite        # for a clean copy while Navidrome runs
sudo curl -L -o /usr/local/bin/backup-navidrome \
  https://raw.githubusercontent.com/meeee-p/linked-player/main/tools/backup-navidrome
sudo chmod +x /usr/local/bin/backup-navidrome
for f in navidrome-backup.service navidrome-backup.timer; do
  sudo curl -L -o /etc/systemd/system/$f \
    https://raw.githubusercontent.com/meeee-p/linked-player/main/tools/systemd/$f
done
sudo systemctl daemon-reload
sudo systemctl enable --now navidrome-backup.timer
sudo systemctl start navidrome-backup   # one copy now, to check it works
ls -lh /var/backups/navidrome
```

Optional settings (another disk for the copies is safer, and phone notifications):

```sh
sudo mkdir -p /etc/linked-player
sudo tee /etc/linked-player/backup.conf <<'CONF'
DEST=/var/backups/navidrome
KEEP=7
# NOTIFY="https://ntfy.sh/music-check-7fq2k"
# MUSIC=/home/you/Music
CONF
```

**Restoring a day:**

```sh
sudo systemctl stop navidrome
sudo cp /var/lib/navidrome/navidrome.db /var/lib/navidrome/navidrome.db.before-restore
gunzip -c /var/backups/navidrome/navidrome-2026-12-03.db.gz | sudo tee /var/lib/navidrome/navidrome.db >/dev/null
sudo rm -f /var/lib/navidrome/navidrome.db-wal /var/lib/navidrome/navidrome.db-shm
sudo chown navidrome:navidrome /var/lib/navidrome/navidrome.db
sudo systemctl start navidrome
```

For just one playlist from an earlier day, you don't need this: each app keeps a week of daily
copies of the sync data on the server too (Server tab → Sync → **Earlier versions**).

## YouTube Music (a trial)

The Windows app can also search and play YouTube Music, through a small helper on your server:
[tools/youtube-helper/README.md](../tools/youtube-helper/README.md) says how to put it there, update it and take it off.

## Troubleshooting

- **App says it can't reach the server:** check that Tailscale is on, on both devices (`tailscale status` on the machine), and that the machine is awake. Open the same address in your phone's browser; you should see the Navidrome login page.
- **Connected, but no songs:** run `journalctl -u navidrome -e`. "permission denied" means step 2 needs redoing for your folder.
- **Plays counted twice on Last.fm:** Navidrome can also scrobble to Last.fm itself. Turn it off in Navidrome or in the app, not both.

*On Windows, macOS or another distro, use the installers at https://www.navidrome.org/docs/installation/ and https://tailscale.com/download, then follow steps 5 onward.*
