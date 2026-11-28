# SideStore on your iPhone (from a Windows PC)

There's no iPhone version of Linked Player yet. When there is, it won't be on the App Store, so
it goes on the iPhone through **SideStore**: an app that installs other apps using a free Apple
Account, the same way developers try out their own apps. This guide sets SideStore up once, so
the iPhone is ready.

What to know before you start:

- **Apps last 7 days at a time.** SideStore renews them by itself (it calls this "refreshing").
  If one runs out, it won't open until you refresh it, but nothing in it is lost.
- **3 apps at most, SideStore included,** with a free Apple Account. Also, at most 10 *different*
  apps can be installed in any 7 days. (A paid Apple Developer account, $99/year, removes both
  limits and makes apps last a year. You don't need one.)
- **The PC is only needed once.** After setup, everything happens on the iPhone over Wi-Fi.

Written in November 2026 from SideStore's own guide (docs.sidestore.io). The tools change now and
then; if a screen doesn't match, check there first.

## What you need

- An iPhone on **iOS 15 or newer**, with a **passcode** set.
- A **Windows 10 or 11 PC, 64-bit** (Windows on ARM doesn't work). To check: press **Win + R**,
  type `control /name microsoft.system`, press Enter and look at **System type**: it should say
  "64-bit operating system, x64-based processor".
- A **USB cable** for the iPhone.
- **Wi-Fi** for the iPhone. Refreshing doesn't work on mobile data.
- An **Apple Account** (Apple ID). Your normal one works. Many people make a separate free one
  just for SideStore: if Apple ever objects to it, your main account isn't involved, and you
  never type your main password into a third-party tool. Your choice; either works.

## Part 1: on the PC

1. **Install iTunes from Apple's website**: https://www.apple.com/itunes/download/win64
   (SideStore recommends Apple's download over the Microsoft Store version). iTunes brings the
   USB drivers Windows needs to talk to the iPhone. You don't need to open or sign in to it.
   - If it won't install or the iPhone isn't found later, try Apple's **Apple Devices** app from
     the Microsoft Store instead.
2. **Plug the iPhone into the PC.** Unlock it; if it asks **Trust This Computer?**, tap
   **Trust** and enter your passcode.
3. **Download iloader**, the tool that puts SideStore on the iPhone:
   https://github.com/nab138/iloader/releases/latest/download/iloader-windows-x64.msi
   (only download it from there or from https://iloader.app). Run it to install.
4. **Open iloader** and **sign in with your Apple Account**. The email is case-sensitive: type it
   exactly as Apple has it. If a code appears on your other Apple devices, type it in.
5. **Pick your iPhone** in the list, then click **Install SideStore (Stable)**. Wait until it
   says it's done. Keep the iPhone unlocked and plugged in meanwhile.

That's all for the PC. You can unplug the iPhone.

## Part 2: on the iPhone

1. **Install LocalDevVPN** from the App Store:
   https://apps.apple.com/app/localdevvpn/id6755608044
   Open it and tap **Connect**. If iOS asks to **Allow VPN Configurations**, tap **Allow** and
   enter your passcode.
   - It isn't a real VPN: nothing leaves the phone. It's a trick that lets SideStore talk to the
     iPhone itself (instead of to a PC) when it installs and refreshes apps. It only has to be on
     while SideStore is installing or refreshing; it's fine to leave it on all the time.
2. **Trust your Apple Account for apps:** Settings → **General** → **VPN & Device Management** →
   under **Developer App**, tap your Apple Account's email → **Trust "…"** → **Trust**.
   (On some iOS versions the button is **Allow & Restart**, then your passcode.)
3. **Turn on Developer Mode** (iOS 16 and newer): Settings → **Privacy & Security** → scroll to
   the bottom → **Developer Mode** → on. The iPhone restarts; after it does, tap **Turn On** and
   enter your passcode. (On iOS 15 there's no such switch; skip this step.)
4. **Open LocalDevVPN** and make sure it says connected, and that you're on **Wi-Fi**.
5. **Open SideStore** and **sign in** with the same Apple Account you used in iloader.
6. Go to the **My Apps** tab and tap the **7 DAYS** button next to SideStore. If it asks to
   revoke or create a new signing certificate, tap **Yes** / **Refresh Now**. When it's done,
   SideStore jumps back to the Home Screen: that means it worked.

SideStore is set up. 🎉

## Keeping it working

- SideStore **refreshes apps in the background** when it can (Wi-Fi + LocalDevVPN on). The
  number next to each app in **My Apps** counts down the days left.
- To refresh by hand: turn on LocalDevVPN, open SideStore → **My Apps** → tap the days button
  (or **Refresh All**). Doing this once a week, e.g. on Sunday evening, means nothing ever runs out.
- **If an app runs out:** it won't open, but its data is still there. Refresh it in SideStore and
  it opens again.
- **If SideStore itself runs out,** it can't refresh itself any more: plug the iPhone into the PC
  and run iloader's **Install SideStore (Stable)** again. Your other apps and their data stay.
- Don't delete LocalDevVPN, and don't let another VPN or a DNS ad-blocker take over while
  refreshing (switch them off for the refresh).

## Installing Linked Player (later)

Once there's an iPhone build, each GitHub release will have an **LinkedPlayer.ipa** next to
the Android files. On the iPhone:

1. Open the release page in Safari and tap **LinkedPlayer.ipa** to download it (it lands in the
   Files app, under Downloads).
2. Turn on LocalDevVPN, open SideStore → **My Apps** → **+** (top left) → pick the
   `LinkedPlayer.ipa` you downloaded.
3. Updates work the same way: install the new `.ipa` over the old one; your music, links and
   settings stay.

## When something goes wrong

| What you see | Try this |
|---|---|
| The iPhone doesn't show up in iloader | Unlock it, tap **Trust** on the phone, try another cable or USB port. Make sure iTunes (from Apple) or Apple Devices is installed. |
| Sign-in fails or hangs (in iloader or SideStore) | Check the PC's date and time are right. In SideStore: Settings → **Anisette Server** → pick another one, then sign in again. |
| Error about accepting terms (1102) | Sign in once at https://developer.apple.com with the same Apple Account and accept the agreement, or use a separate Apple Account. |
| No verification code appears | On the iPhone: Settings → your name → **Sign-In & Security** → **Two-Factor Authentication** → **Get Verification Code**, and type that in. |
| "AFC connection failure", "No Wi-Fi/VPN" or error 27 | Wi-Fi on, LocalDevVPN connected (not WireGuard or StosVPN), DNS blockers off. Close and reopen SideStore and LocalDevVPN. If it still fails, plug into the PC, open iloader → **Manage Pairing File** → **Place** next to SideStore. |
| "Cannot register more than 10 App IDs" (1009) | The 10-apps-a-week limit: wait until a week after the first of those installs. |
| An app says it can't open (1011) | Trust the Apple Account again (Part 2, step 2), and tap **Open**, not Cancel, when SideStore asks to open an app. |
| Apps vanished from the Home Screen | Install them again in SideStore (without deleting anything), then refresh. |

On iOS 26.4 and newer, SideStore's own guide says some fixes need its **nightly** version
(iloader can install it instead of Stable). Use Stable unless the guide or an error says so.

More help: SideStore's guide at https://docs.sidestore.io (Troubleshooting and Error Codes
pages). Problems with iloader itself are answered on the idevice Discord linked from
https://iloader.app.
