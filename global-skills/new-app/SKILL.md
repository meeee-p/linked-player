---
name: new-app
description: How to start a new app for the owner, the way they defined it (Dec 2026) - ask about the stack, the repository and releases for each app, then set up tests with one check command, a debug log and crash report, and the docs and skills from day one, with the signing key kept in GitHub secrets. Use whenever the owner asks for a new app, program or tool to be made from scratch.
---

# Starting a new app

These are the owner's rules. They come from what Linked Player had to learn the hard way. Follow
the how-we-work skill as well.

## 1. Ask first (one round of AskUserQuestion)

- **What it's for and where it runs:** which devices (phone, iPhone, Windows, the web…).
- **The stack:** suggest one that fits this app and say why in a line each. Choices that worked
  before: Android in Kotlin + Jetpack Compose; iPhone in SwiftUI, sharing logic with Kotlin
  Multiplatform; Windows in Rust + Slint; small PC tools in Python with a local web page. The
  owner picks.
- **Public or private repository:**
  - public means free GitHub builds (Mac builds count about 10× against a private account's
    free minutes) and the code is visible;
  - private means only they see it.
  
  Never put keys or personal data in either.
- **Releases:** does this app need builds the owner installs from GitHub? A script or a website
  may not. If yes, how do they install them (sideloaded APK, SideStore, an MSI…)?
- **Name and app id:** pick them carefully now. Changing an app's id later makes it a new app, so
  updates no longer install over the old one.

## 2. Set up on day one, every time

**Tests and one check command**
- Put the logic that can be tested (rules, sorting, formats, merging) in a plain module with no
  UI from the start, and give it tests.
- Make `tools/dev/check.sh` run everything that can run in the cloud in one go, side by side
  (tests, syntax checks), with "All passed." at the end. The repo's CI runs the tests too.

**Debug log and crash report**
- The debug log as described in how-we-work, with About → Copy debug log.
- A crash report saved when the app crashes and shown at the next start with "Copy details".

**Docs and skills**
- **`CLAUDE.md`:** what the app is, how it's built, the code layout, the testing reality (what
  can't be checked in the cloud), and a pointer to the how-we-work skill.
- **`TO_TEST.md` and `TODO.md`,** as how-we-work describes.
- **`.claude/skills/release` and `.claude/skills/verify`** for this app. Make them with the
  make-a-skill steps (the make-a-skill skill), asking the owner. Linked Player's are a good starting point: https://github.com/meeee-p/linked-player/tree/main/.claude/skills

## 3. If the app gets releases

- GitHub Actions builds on every push to `main` and publishes a release tagged `build-N`. The
  notes list the commit subjects since the last release (so keep subjects plain) and a table of
  each app's version.
- **Versions:** one shared number, `x.y.z`, for all of the app's platforms. The last digit goes
  up with each release. The build number is the GitHub run number.
- Build and test on a branch first (Run workflow). When `main` is moved up to that exact commit,
  the release reuses those files instead of building again.
- **Signing key in GitHub secrets, never in the code:**
  - make the key;
  - store it base64-encoded with its passwords as repository secrets;
  - have CI write it to a file only during the build;
  - give the owner a backup copy of the key and its passwords to keep safe. Without it, updates
    can never install over the app again.

## 4. Lessons worth keeping from the start

- Never lose the owner's data. A saved file that can't be read is kept aside
  (`<name>.unreadable-<time>`), never silently replaced. Anything that syncs refuses removals
  big enough to look like a mistake.
- Logic that two platforms need is written once (a shared module) or ported with the same tests
  on both sides.
- Secrets (API keys) come from GitHub secrets or a local file that's ignored by git, never from
  the code.
