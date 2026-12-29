# Linked Player

A personal music player for Android, iPhone and Windows. You link songs that belong together (an intro and the next track,
a medley), and shuffle always plays them back to back, in the order you set. It plays the music on your device, streams
from your own Navidrome server, and scrobbles to Last.fm.

## Get the app

Everything is on this repository's **Releases** page: open the newest one and take the file for your device.

| Device | File | Setup |
|---|---|---|
| Android 8 or newer | **LinkedPlayer.apk** | Open it on the phone. If Android asks, allow your browser or Files app to "install unknown apps". |
| iPhone (iOS 26) | **LinkedPlayer.ipa** | Goes on with SideStore, set up once from a Windows PC: [IOS_SETUP.md](docs/IOS_SETUP.md) |
| Windows | **LinkedPlayer-Rust-Preview.msi** | [WINDOWS_SETUP.md](docs/WINDOWS_SETUP.md). It installs as "Linked Player (Rust preview)". |

To update, install the newest file over the old one. Your playlists and links are kept.

Your own music server: [SERVER_SETUP.md](docs/SERVER_SETUP.md), and how to keep it safe:
[SERVER_SECURITY.md](docs/SERVER_SECURITY.md).

### Last.fm in the GitHub builds (one time)

1. Get a free API key at https://www.last.fm/api/account/create (application name: anything; callback URL: leave blank).
2. In this repository on GitHub, go to **Settings → Secrets and variables → Actions → New repository secret** and add two secrets:
   - `LASTFM_API_KEY`: your API key
   - `LASTFM_API_SECRET`: your shared secret

Builds made after that have them. The keys stay out of the code; they're only added inside the built app.

## Build the Android app yourself (optional)

1. Install Android Studio from https://developer.android.com/studio and open this project (File → New → Project from Version Control, then paste the repo link).
2. For Last.fm, add these two lines to the `local.properties` file in the project folder (it isn't uploaded to GitHub):
   ```
   LASTFM_API_KEY=your_key
   LASTFM_API_SECRET=your_secret
   ```
3. Turn on USB debugging on your phone (Settings → About phone → tap "Build number" 7 times, then Developer options → USB debugging), plug it in, and press ▶ Run.

## Using it (Android)

The iPhone and Windows apps work much the same; what differs is in [PLATFORM_DIFFERENCES.md](docs/PLATFORM_DIFFERENCES.md).

- **Library:** Playlists, Artists, Albums and Songs, like Apple Music. **+** at the top right makes a new playlist. Artists open to their albums; albums show their tracks in order.
- **Sort & filter:** the button at the top right of Songs, Albums and Artists. Songs: Title, Artist (albums in order) or Recently added. Albums: Year (newest or oldest first), Artist or Recently added. Show All or Favorites, and filter Songs or Albums to one artist.
- **Songs:** sorted by artist, then album year, then album name. Tap **Sort** to sort by title, album, year or recently added instead. Tap a song to play it. Long-press a song to start selecting, then tap the others in the order you want.
  - **Link** saves the selected songs as a group. A thin colored bar on the left marks the songs in each group. Each group's color comes from its album art (on Android 10 or newer). Groups with no art, or black-and-white art, get a color from a built-in set instead.
  - **Add** puts the selected songs in a playlist.
- **Shuffle** (in Songs or in any playlist) shuffles everything but keeps each group together, in order. If a playlist only has some songs from a group, those songs still stay together.
- **Edit info:** tap ⋯ on any song to fix its title, artist, album, album artist, year or track number, or tap **Edit** on an album page to fix the whole album at once. Changes are saved into the music files, so other apps see them too. Android asks you to allow each save.
- **Artwork:** on an album page, tap ⋯ → Add or change artwork. Search for the cover online, or pick an image from your photos. It's saved into the album's files.
- **Now Playing:** tap the mini player at the bottom for the full player: big artwork, progress, volume, repeat, and Up Next. Swipe down to close.
- **Settings:** light or dark look, default song sort, album-art group colors, Last.fm, and rescanning your music.
- **Favorites:** songs (☆ on Now Playing or Favorite in a song's ⋯ menu), albums and artists (☆ at the top of their pages). Use the Favorites filter to see them. If you're logged in to Last.fm, they're also "loved" there (you can turn that off in Settings). Settings → Last.fm → **Sync loved tracks and favorites** brings your existing Last.fm loved tracks into Favorite Songs, and loves your favorites on Last.fm. Nothing is ever removed.
- **Queue:** Play next and Add to queue in every ⋯ menu (and on album and playlist pages). Queuing a linked song brings its whole group. Now Playing → Up Next shows your **Queue** (what you added) first, then **Continue Playing** (the rest of the playlist or album, shuffled if you like). Drag ≡ to reorder or tap ⊖ to remove.
- **Smart playlists:** Most Played, Recently Played, Never Played and Recently Added, on the Playlists page. Play counts are kept by the app; Settings → Last.fm → Import play counts brings in your Last.fm history.
- **Playlists:** drag ≡ to reorder songs.
- **Shuffle** asks each time: plain Shuffle, or **Smart shuffle**, which also spreads artists out. Linked songs always stay together.
- **Volume leveling** (Settings) uses ReplayGain info in your files, or the app's own **loudness scan** (EBU R128, Settings → Scan loudness; your files aren't changed). Gapless playback is always on.
- **Repeat and loop:** in Now Playing, the repeat button cycles Off → Repeat all → Repeat one. **A–B** repeats part of a song: tap at the start, tap at the end, tap again to stop.
- **Search:** the round button beside the tabs searches songs, artists, albums and playlists together.
- **Audio quality badge** in Now Playing, colored by quality: yellow = CD quality or better (lossless), green = high (about 256 kbps MP3 or better), orange = medium, red = 128 kbps MP3 or worse. Tap it for details.
- **Sleep timer** (moon button in Now Playing): 15 min to 1½ hours, or end of the song, with a gentle fade-out.
- **Equalizer:** 10 or 15 bands with presets (Now Playing or Settings → Sound). Needs Android 9 or newer.
- **Headphone EQ:** in the Equalizer, search PEQdB for your headphones or IEMs, or import a PEQdB / AutoEq / Equalizer APO parametric preset from a file or pasted text. Imported presets are played with 64 fine bands so they sound as designed. PEQdB search uses the same data the peqdb.com site loads; it isn't an official API, so it could change.
- **Streaming:** connect a Navidrome (or other Subsonic) music server in the Server tab, and stream your own collection at home or anywhere. Upcoming songs load ahead in the background, played songs are cached on the phone, and quality can differ on Wi-Fi and mobile data.
- **Playlist links and colors:** inside a playlist, long-press songs, tap them in order, then tap **Link here**. Those links only apply in that playlist (and win over library-wide links there), so the same songs can be grouped differently in different playlists. Tap a group's color dot (Library → Linked, or the playlist's ⋯ → Linked groups) to pick a custom color.
- **Downloads:** server songs, albums and playlists can be downloaded from their ⋯ menu to Music/Linked Player. They play offline and stay the same library entry.
- **Where songs live:** a cloud mark means streaming from your server, a download mark means saved from it; filter Songs and Albums by "Saved on this phone" or "Streaming only".
- **Missing info:** an orange mark flags songs with no title, artist or album; Library → Missing Info lists every gap (year, genre, track, artwork…). **Suggest fixes** fills gaps from the rest of the album, from file and folder names, and from MusicBrainz (with cover art); you tick what to keep before anything is written.
- **Download file names:** Server tab → File names. Build names from tags like `{albumartist}/{album}/[{disc}-]{track} {title}`; `/` makes folders, `[ ]` parts drop out when a tag is empty.
- **Android Auto:** browse Playlists, Albums, Artists and Songs in the car, with shuffle that keeps linked songs together, search and voice ("play Radiohead on Linked Player").
- **Wear OS app** (no longer updated since Dec 2026; its last version is linked from each release): see what's playing, control it, change volume with the crown, favorite, and browse to start music from the watch. Setup: [WEAR_SETUP.md](docs/WEAR_SETUP.md).
- **Tabs:** Library, Stats, Server (your account and offline mode, then Sync, Streaming, Downloads, Song cache, Phone songs and Server status pages), and Settings (Appearance, Sound, Library, Last.fm, Watch, Backup, About), plus Search.
- **Linked (Library → Linked):** change the order of songs in a group, or unlink a group.
- **Last.fm:** tap **Sign in with Last.fm** and allow access in the browser (no password typed into the app). A song is scrobbled after you've played half of it or 4 minutes, whichever comes first (Last.fm's standard rule). Scrobbles made while you're offline are saved and sent later.

Album art shows on Android 10 or newer.

## What's in this repository

| Where | What |
|---|---|
| `app/`, `shared/` | The Android app |
| `ios/` | The iPhone app |
| `desktop-rs/` | The Windows app |
| `core/` | What the two phones share: linked shuffle, server sync, stats |
| `tools/` | Music Tools for the PC, scripts for the server, and what builds and checks the apps |
| `docs/` | The guides above, and how it's all made: [ARCHITECTURE.md](docs/ARCHITECTURE.md) (how it's built), [HISTORY.md](docs/HISTORY.md) (why it's built that way), [AUDIT.md](docs/AUDIT.md), [RUST_PORT_NOTES.md](docs/RUST_PORT_NOTES.md) (the Windows app) |

**What still needs testing** on each device: [TO_TEST.md](TO_TEST.md). **What isn't built yet:** [TODO.md](TODO.md).
