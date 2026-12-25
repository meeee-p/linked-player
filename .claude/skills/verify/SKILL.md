---
name: verify
description: How to check a Linked Player change works before telling the owner it's done, the way the owner defined it (Dec 2026) - tests, trying it on the Windows app and PC tools here, screenshots of every visual change, phone screens through the owner's computer when they agree, a real-PC check for big Windows changes, and an honest list of what couldn't be checked. Use after making any change, before the release skill, and whenever the owner asks to check, test or verify something.
---

# Checking a change

The owner defined these steps. "It builds" is not the same as "it works", so check what the
change does, not just that it compiles. Never stand in for a check with made-up results. If
something wasn't checked, say so.

## 1. Tests: `tools/dev/check.sh`

- It runs the shared Kotlin tests, the Windows app's tests, a compile of it for Windows, the Android syntax pass and Music Tools' tests,
  and has to end with "All passed." After a change in `ios/`, also `tools/dev/check.sh iphone`.
- New logic gets a test in `:core` (`core/src/jvmTest`) and/or beside the Rust code. A bug fix
  gets a test that would have caught it.

## 2. Try the change itself, where it can run here

- **Windows app:** use `tools/dev/windows-app.sh`.
  - It gives a virtual screen, a made-up library from `tools/dev/fake-library.py` and its own
    data folder (never real data).
  - Run `start`, then `click X Y` / `right` / `type` / `key` to get to the change, `shot NAME`
    to see it, `mem` for memory and CPU, `log` for the app's output, then `stop`.
  - For a change that touches many screens, or none on purpose: `tools/dev/windows-tour.py run OUT`
    (every screen, a made-up server included, about a minute; `--light` too) for the old and the
    new build, then `compare`, and look at each picture that differs.
  - Set `LP_SHOTS` to the scratchpad. Look at each screenshot yourself before sending it.
  - Use the change the way the owner would: the normal case first, then an empty list, a long
    name, and going back and forth.
- **PC tools and web pages** (Music Tools, the check page): run them with stand-ins for the
  programs they call (fake WinSCP / rsgain / ssh scripts on `PATH`). Drive them with Playwright
  (`require('playwright')`, already installed).
- **Android app:** `tools/dev/phone-tour.py run OUT` opens it on a made-up phone and takes pictures of every screen
  (under 2 minutes; `--only Songs|Lists|Tabs|Playing|Dark|New` for a part). `compare OUT1 OUT2` says which differ from
  the old build's: look at each. New screens get a stop in `app/src/test/…/PhoneTour.kt`. Real playing can't be heard here.
- **iPhone:** it can't run here, but GitHub's Mac takes pictures of every screen: `tools/dev/iphone-tour.py run OUT`
  (push first; about half an hour, `--only PART` for less) and `compare OUT1 OUT2`. Look at each that differs. New
  screens get a stop in `ios/LinkedPlayerTour/Tour.swift`.

## 3. Screenshots of every visual change

- Anything the owner would see differently gets screenshots of each screen it touches.
- Send them with the message (SendUserFile), with a one-line caption saying what to look at.
- Show before and after when the difference is small or easy to miss. To get "before", build
  `origin/main` in a separate worktree.

## 4. Phone screens: ask about the owner's computer

- When a change touches the Android or iPhone screens, first check `list_computer_folders`.
- **If the owner's PC can be connected**, ask whether they'd like to connect it with Remote
  Control so you can see the screens (`request_computer_folder` asks them). With it:
  - **Android:** the phone over adb wireless debugging (Platform-Tools in `C:\platform-tools`,
    as in `WEAR_SETUP.md`).
    - Say first that this installs the test build over the app on their phone, and wait for
      their OK.
    - Then run `adb install -r` with the branch build's `LinkedPlayer.apk` (from the GitHub run,
      downloaded with `gh run download` on the PC), open the screen, and take
      `adb exec-out screencap -p > shot.png`.
  - **iPhone:** a Windows PC can't capture iPhone screens without extra tools, so describe it as
    below.
- **If it can't be connected, or they'd rather not:** describe exactly what changed and where to
  find it ("Now Playing → swipe up: the bar under the group strip"). The owner checks it on the
  device.
- If the PC is listed but not usable from cloud sessions, tell them in one line why (from the
  tool's answer).

## 5. Big Windows changes: a check on the real PC

- This is for performance, playback, the installer, or anything Windows-only (media keys, the
  title bar, file paths).
- It's done by a Claude session on the owner's PC that builds the branch and measures it. Write
  that session's instructions:
  - which branch;
  - work on a copy of `%APPDATA%\Linked Player`, with sync off and Last.fm signed out;
  - what to try and what to measure (memory, CPU, start time);
  - report back to this session.
- The owner starts that session, or you message it with `send_message` if it's already running.
  Add the results to `RUST_PORT_NOTES.md` → Measurements.

## 6. What can't be checked from the cloud

- Sound, Bluetooth, Android Auto, casting, the real phone feel, real Windows (when step 5 wasn't
  done) and the iPhone in general.
- List them in the report under "Not tried on a device", and as items in `TO_TEST.md`. The owner
  tries them after the release.

## 7. Then the GitHub build

- The branch build (release skill, step 7) is the last check. Android gets its tests and the
  emulator start check; the iPhone app gets compiled; the Windows app gets its tests and MSI.
- If GitHub can't find a Mac ("not acquired by Runner … capacity"), it's not the change's fault.
  Re-run just that job:
  `gh api -X POST repos/meeee-p/linked-player/actions/runs/<id>/rerun-failed-jobs`.
