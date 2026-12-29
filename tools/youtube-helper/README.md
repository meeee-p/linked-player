# The YouTube helper (a trial)

Lets the Windows app search YouTube Music and play from it, through your own server. It has no
sign-in, saves no songs and changes nothing in Navidrome.

**Before you start:** this is unofficial. YouTube's terms don't allow players like this one, and it
can stop working when YouTube changes something. It uses no YouTube account, so there's none to lose,
but YouTube does see your home internet address.

## Putting it on the server

You need Arch Linux and Tailscale, set up as in `docs/SERVER_SETUP.md`.

1. Get the files:

   ```bash
   git clone --depth 1 https://github.com/meeee-p/linked-player ~/linked-player-helper
   ```

2. Install it. It asks for your Tailscale login, because it only answers you:

   ```bash
   sudo ~/linked-player-helper/tools/youtube-helper/install.sh
   ```

   At the end it searches for a song and reads all of it. You should see **All good.** If you don't,
   stop here and send Claude what it says.

3. Give it a private https address:

   ```bash
   sudo tailscale serve --bg --https=8445 8445
   ```

4. Check that it's private: under port 8445 it has to say **tailnet only**. (Port 8445 can't be put on
   the internet by mistake: Tailscale's Funnel only takes 443, 8443 and 10000.)

   ```bash
   tailscale serve status
   ```

5. In the Windows app: **Server → YouTube Music**, turn it on, and type the address:
   `https://` + your server's name ending in `.ts.net` + `:8445`. Press **Check**.

It starts by itself when the server does.

## When songs stop playing

First get the newest yt-dlp. That's usually all it takes, once yt-dlp has caught up with YouTube:

```bash
sudo /opt/linked-player-youtube/install.sh update
```

Still not working? Send Claude what that said, and the helper's log:

```bash
journalctl -u linked-player-youtube -n 50 --no-pager
```

Arch moving to a new Python version also stops it. The same update command fixes that.

## A newer helper

`update` only gets a newer yt-dlp. When the helper itself has changed (Claude or the release notes will say so):

```bash
git -C ~/linked-player-helper pull
```

```bash
sudo ~/linked-player-helper/tools/youtube-helper/install.sh
```

## Taking it off

```bash
sudo /opt/linked-player-youtube/install.sh remove
```

```bash
sudo tailscale serve --https=8445 off
```

There's nothing to back up: its only setting is your Tailscale login, in `/etc/linked-player-youtube.env`.

## How it works

`youtube_helper.py` listens on the server only (127.0.0.1:8445); `tailscale serve` puts https in front
and says who is asking. Searching goes through `ytmusicapi`, opening a song through `yt-dlp`. A song's
address only works from the machine that opened it, so the helper passes the sound on, in pieces, and
opens the song again when YouTube stops in the middle. Tests: `test_youtube_helper.py`, part of
`tools/dev/check.sh`.
