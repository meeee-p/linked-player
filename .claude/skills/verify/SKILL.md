---
name: verify
description: How a Linked Player change is checked, on top of the shared check-changes skill (the owner's rules, Dec 2026) - the check command, the Windows app and Android screens drawn here, phone screens through the owner's computer when they agree, a real-PC check for big Windows changes, and the GitHub build. Use after making any Linked Player change, before the release skill, and whenever the owner asks to check, test or verify something.
---

# Checking a change

Follow the **check-changes skill** (on the owner's Claude account); this file adds the commands and tools for
Linked Player. If that skill isn't available, tell the owner, and keep to its core: try what the change does,
not just that it compiles, send screenshots of every visual change, never make up a result, and say what
wasn't checked.

## 1. Tests: `tools/dev/check.sh`

- In a fresh session, run `tools/dev/setup.sh` first: it installs the tools.
- It runs the shared Kotlin tests, the Windows app's tests, a compile of it for Windows, the Android syntax pass, Music Tools' tests and the release scripts' tests,
  and has to end with "All passed." After a change in `ios/`, also `tools/dev/check.sh iphone`.
- Tests go in `:core` (`core/src/jvmTest`) and/or beside the Rust code.

## 2. Try the change itself, where it can run here

- **Windows app:** use `tools/dev/windows-app.sh`.
  - It gives a virtual screen, a made-up library from `tools/dev/fake-library.py` and its own
    data folder (never real data).
  - Run `start`, then `click X Y` / `right` / `type` / `key` to get to the change, `shot NAME`
    to see it, `mem` for memory and CPU, `log` for the app's output, then `stop`.
  - For a change that touches many screens, or none on purpose: `tools/dev/windows-tour.py run OUT`
    (every screen, a made-up server included, about a minute; `--light` too) for the old and the
    new build, then `compare`, and look at each picture that differs.
  - Set `LP_SHOTS` to the scratchpad.
- **PC tools and web pages** (Music Tools, the check page): run them with stand-ins for the
  programs they call (fake WinSCP / rsgain / ssh scripts on `PATH`). Drive them with Playwright
  (`require('playwright')`, already installed).
- **Android app:** `tools/dev/phone-tour.py run OUT` opens it on a made-up phone and takes pictures of every screen
  (under 2 minutes; `--only Songs|Lists|Tabs|Playing|Dark|New` for a part, `--only Auto` to check that Android Auto connects, browses and plays, `--only Login` to check that 1Password can fill in
  the login). `compare OUT1 OUT2` says which differ from
  the old build's: look at each. New screens get a stop in `app/src/test/…/PhoneTour.kt`. Real playing can't be heard here.
- **iPhone:** it can't run here, but GitHub's Mac takes pictures of every screen: `tools/dev/iphone-tour.py run OUT`
  (push first; about half an hour, `--only PART` for less) and `compare OUT1 OUT2`. Look at each that differs. New
  screens get a stop in `ios/LinkedPlayerTour/Tour.swift`.

## 3. Screenshots of every visual change

- Send them with the message (SendUserFile). To get "before", build `origin/main` in a separate worktree.

## 4. Phone screens: ask about the owner's computer

- When a change touches the Android or iPhone screens, first check `list_computer_folders`.
- **If the owner's PC can be connected**, ask whether they'd like to connect it with Remote
  Control so you can see the screens (`request_computer_folder` asks them). With it:
  - **Android:** the phone over adb wireless debugging (Platform-Tools in `C:\platform-tools`,
    as in `docs/WEAR_SETUP.md`).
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
  Add the results to `docs/RUST_PORT_NOTES.md` → Measurements.

## 6. What can't be checked from the cloud

- Sound, Bluetooth, Android Auto, casting, the real phone feel, real Windows (when step 5 wasn't
  done) and the iPhone in general.
- List them in the report under "Not tried on a device", and as items in `TO_TEST.md`. The owner
  tries them after the release.

## 7. Then the GitHub build

- The branch build (release skill, "Build the branch") is the last check, for the apps that changed. Android gets its tests and the
  emulator start check; the iPhone app gets compiled; the Windows app gets its tests and MSI.
- If GitHub can't find a Mac ("not acquired by Runner … capacity"), it's not the change's fault.
  Re-run just that job:
  `gh api -X POST repos/meeee-p/linked-player/actions/runs/<id>/rerun-failed-jobs`.
