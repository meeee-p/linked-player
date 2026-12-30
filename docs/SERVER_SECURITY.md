# Turn off Tailscale Funnel and secure your home server

For the Arch Linux server from [SERVER_SETUP.md](SERVER_SETUP.md), including any other apps it runs.
Do the parts in order. Parts 1 to 3 matter most; you can stop after any part and carry on another day.

**Afterwards:** only your own devices, signed in to Tailscale, can reach the server from outside your home.

**Before you start:** be near the server, or keep a second SSH window open until you're done. If a
change locks you out, that window still works and you can undo it.

In the commands, replace `YOU` with your username on the server and `SERVER` with its name or address.

## Part 1: Turn off Funnel

### 1. Get your devices ready first

Once Funnel is off, each device needs Tailscale to reach the server.

- **Android phone and Windows PC:** install Tailscale, sign in with the same account, switch it on.
- **iPhone:** the same, from the App Store. iOS runs one VPN at a time, so for each SideStore refresh
  (at least once every 7 days) switch to LocalDevVPN, refresh, then switch Tailscale back on.
- **Watch:** it can't use Tailscale, so it can no longer stream from the server.

### 2. See what is public now

```sh
tailscale funnel status
```

Look for every address marked **Funnel on**, and note its port (none shown means 443) and the app it
leads to. The guide only ever set up Navidrome on 443, but you may have added others.

### 3. Make Navidrome private

This keeps the same `https://….ts.net` address, but only for your own devices:

```sh
sudo tailscale serve --bg 4533
tailscale funnel status
```

If it still says "Funnel on" for that address, switch it off by its port, then add the private one again:

```sh
sudo tailscale funnel --https=443 off
sudo tailscale serve --bg 4533
```

**Other apps on Funnel:** switch each off by its port (8443 or 10000), then share it privately again.
For example, for an app that runs on port 8080:

```sh
sudo tailscale funnel --https=8443 off
sudo tailscale serve --bg --https=8443 8080
```

Don't use `tailscale serve reset` if you share several apps: it removes all of their addresses.

### 4. Check it

1. On your phone, turn **Tailscale off** and use **mobile data**. Open the `https://….ts.net` address
   in the browser: it must **not** open.
2. Turn **Tailscale on**: the Navidrome page opens.
3. Open Linked Player and tap **Sync now**. If the app already used the `https://….ts.net` address,
   there's nothing to change in it.

### 5. Stop it from being turned on again (optional)

In the Tailscale admin page (https://login.tailscale.com/admin), open **Access controls**. If there's a
`nodeAttrs` part with `"funnel"` in it, remove that entry and save. Leave everything else as it is.

## Part 2: Update everything

Navidrome 0.66 (22 December 2026) fixes two serious problems that could be used **without logging in**,
and 0.65 fixed ten smaller ones. Get 0.66 or newer.

1. Back up first: 0.66 changes its database, and older versions can't read it afterwards. With the
   nightly backup from SERVER_SETUP.md:

   ```sh
   sudo systemctl start navidrome-backup
   ls -lh /var/backups/navidrome
   ```

   Copy the newest file somewhere else too. If you never set that backup up, do it first.
2. Look at https://archlinux.org for news about updates that need a manual step, then update and restart:

   ```sh
   sudo pacman -Syu
   sudo reboot
   ```

3. Check the version. Arch has had 0.66 since 23 December 2026, so it should say 0.66 or newer.

   ```sh
   navidrome --version
   ```

Do this every week or two. Apps in Docker don't update with `pacman`. In each one's folder:

```sh
docker compose pull && docker compose up -d
```

## Part 3: Protect your Tailscale account

Whoever gets into this account gets into your network. In the admin page:

- Turn on **two-step verification** for the account you sign in with (Google, Microsoft, GitHub, …).
- **Machines:** remove devices you don't use or recognise.
- **Device approval** (in the settings): turn it on, so a new device can't join until you allow it.
- **Machines → the server → ⋯ → Disable key expiry.** Otherwise the server has to sign in again every
  few months, and until then you can't reach it from outside. Leave expiry on for phones and laptops.

## Part 4: Close other ways in

### Your router

Remove any **port forwards** to the server, and turn off **UPnP** (it lets devices open ports by
themselves) unless something you use needs it. Tailscale needs neither.

### See what is listening

```sh
sudo ss -tulnp
```

Look at the "Local Address" column:

| It says | Who can reach it |
|---|---|
| `127.0.0.1` or `[::1]` | Only the server itself. Best. |
| `100.…` | Your Tailscale devices. |
| `0.0.0.0`, `*`, `[::]` or `192.168.…` | Your home network too, unless a firewall blocks it. |

For each app you don't recognise or use, find out what it is and turn it off.

### Let Navidrome answer only through Tailscale

First make sure **every** app uses the `https://….ts.net` address: `http://192.168.…:4533` and
`http://100.…:4533` stop working after this, at home too.

```sh
sudoedit /etc/navidrome/navidrome.toml
```

Add this next to `Port`, above any line that starts with `[`:

```toml
Address = "127.0.0.1"
```

```sh
sudo systemctl restart navidrome
```

Do the same for other apps that have such a setting, and share them with
`sudo tailscale serve --bg --https=PORT APP_PORT`.

### Docker apps

Docker's published ports go **around** the firewall below. In each `docker-compose.yml`, put
`127.0.0.1:` in front:

```yaml
ports:
  - "127.0.0.1:8080:8080"
```

Then run `docker compose up -d` in that folder.

## Part 5: SSH with keys only

A key can't be guessed the way a password can.

1. **Make a key** on your PC, in PowerShell (skip this if you already have one). A passphrase is safer,
   but Music Tools' Server check can't type it, so for that you'd need Windows' ssh-agent.
   Its Upload and SD card pages have an **Unlock key** button instead, which opens WinSCP's Pageant.

   ```powershell
   ssh-keygen -t ed25519
   ```

2. **Copy it to the server** (it asks for your password one last time):

   ```powershell
   type $env:USERPROFILE\.ssh\id_ed25519.pub | ssh YOU@SERVER "mkdir -p ~/.ssh && chmod 700 ~/.ssh && cat >> ~/.ssh/authorized_keys && chmod 600 ~/.ssh/authorized_keys"
   ```

3. **Test it.** This must log in without your server password:

   ```powershell
   ssh -o PasswordAuthentication=no YOU@SERVER
   ```

4. **Give WinSCP the key** too, or uploads will stop: edit the site → **Advanced** → **SSH** →
   **Authentication** → **Private key file**, pick `id_ed25519`, and let it convert the file.
   Connect once to check.
5. **Only when 3 and 4 work,** turn passwords off on the server:

   ```sh
   sudo tee /etc/ssh/sshd_config.d/10-keys-only.conf <<'CONF'
   PasswordAuthentication no
   KbdInteractiveAuthentication no
   PermitRootLogin no
   CONF
   sudo sshd -t && sudo systemctl reload sshd
   sudo sshd -T | grep -iE 'passwordauth|kbdinteractive|permitroot'
   ```

   All three should say `no`. Keep this window open and log in from a **new** one to check.

   To undo it: `sudo rm /etc/ssh/sshd_config.d/10-keys-only.conf && sudo systemctl reload sshd`

## Part 6: Firewall

This blocks everything from your home network except SSH. If you already run `firewalld`, keep that
instead: two firewalls get in each other's way.

Find your home network's range (it looks like `192.168.1.0/24`):

```sh
ip -4 route | grep 'scope link'
```

Put yours in the third line below. Add a line like it for anything else that home devices must reach
directly, such as a TV using a media server.

```sh
sudo pacman -S ufw
sudo ufw default deny incoming
sudo ufw allow from 192.168.1.0/24 to any port 22 proto tcp
sudo ufw allow in on tailscale0
sudo ufw enable
sudo systemctl enable ufw
sudo ufw status verbose
```

Older rules show up in that list too. Delete ones you don't need with `sudo ufw status numbered` and
`sudo ufw delete NUMBER`. Then check from a new window that SSH works and that your apps open.

This firewall doesn't limit your Tailscale devices: Tailscale lets their traffic in before `ufw` sees
it. To limit those, use **Access controls** in the Tailscale admin page.

To undo it: `sudo ufw disable`

## Part 7: Good habits

- **A different long password for each app**, kept in a password manager. If Navidrome's was short or
  used elsewhere, change it now, then sign in again in each Linked Player app.
- **Give each app its own user or container**, never root, with access only to its own folders. Navidrome
  already has its own user and can only read your music.
- **Back up to another machine or drive.** A copy on the same drive doesn't help if the drive dies.
- **Never put on Funnel:** SSH, file managers, admin pages, Docker tools.

## Final checklist

- [ ] `tailscale funnel status` shows nothing as "Funnel on"
- [ ] With Tailscale off and on mobile data, the address doesn't open
- [ ] With Tailscale on, every Linked Player app syncs and plays
- [ ] `navidrome --version` says 0.66 or newer
- [ ] Two-step verification is on, old devices are removed, and the server's key doesn't expire
- [ ] The router has no port forwards to the server
- [ ] `sudo ss -tulnp` shows nothing you don't recognise
- [ ] SSH works with your key and refuses passwords, and WinSCP still uploads
- [ ] `sudo ufw status` says active, and everything still works after a restart

## If something stops working

- **An app can't connect:** is Tailscale on, on that device? Is the app using the `https://….ts.net`
  address? On the server, `tailscale serve status` should list it.
- **The iPhone stopped connecting after a SideStore refresh:** LocalDevVPN is still on. Switch
  Tailscale back on.
- **Navidrome doesn't start:** `journalctl -u navidrome -e` shows why.
- **Locked out of SSH:** at the server's own keyboard, use the "To undo it" lines in Parts 5 and 6.
