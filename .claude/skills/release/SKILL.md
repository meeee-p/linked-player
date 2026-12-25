---
name: release
description: Linked Player's own release details, on top of the shared ship-changes skill (the owner's rules, Dec 2026) - which files rebuild which app, where version numbers live, the docs, the build and merge commands. Use whenever a Linked Player change is ready for the owner, and when the owner says "merge" or "release".
---

# Releasing a Linked Player change

Follow the **ship-changes skill** (on the owner's Claude account) step by step; this file adds what's special
here. If that skill isn't available, tell the owner, and keep to its core: check, code review at medium
effort, a green branch build, and **never push to `main` without the owner's OK for this change**. Where
these steps differ from older notes in CLAUDE.md, these steps win.

## Check (its step 1)

- `tools/dev/check.sh` must end with "All passed." It takes about 30 s, a few minutes in a fresh container.
  After a change in `ios/`, also `tools/dev/check.sh iphone`. Then this project's verify skill.
- New pure logic gets a test, in `:core` (`core/src/jvmTest`) and/or beside the Rust code.
- Whether the iPhone app compiles, starts and plays, only CI's Mac jobs show (`ios`, `ios-play`).

## Version numbers (its step 3)

- Which apps are rebuilt follows CI's `changes` job. Only those get the new number, so About always shows
  the release an app last changed in:

  | Changed files | Apps rebuilt |
  |---|---|
  | `app/`, `shared/` | Android |
  | `ios/` | iPhone |
  | `desktop-rs/` | Windows |
  | `core/`, `gradle/`, root Gradle files, `gradlew` | Android and iPhone |
  | `.github/` | all three |

- If only `tools/`, skills or docs changed, no app is rebuilt, nothing gets a new number and there's no
  release: skip the branch build, and link the file or folder on `main` in the report.
- Where the numbers live:
  - Android: `versionName` in `app/build.gradle.kts`;
  - iPhone: `MARKETING_VERSION` in `ios/project.yml`;
  - Windows: `version` in `desktop-rs/Cargo.toml`, then run
    `cargo update -p linked-player --offline` in `desktop-rs` so `Cargo.lock` matches.

## Docs (its step 4)

- **TO_TEST.md:** a new `### x.y.z` under each rebuilt app, newest first, with one checkbox per
  thing to try. Use the same wording as the report's test list. Update the "Current versions"
  line.
- **TODO.md:** remove what's now built, put new questions under "Waiting on you", and move ideas the
  owner turned down to "Decided against".
- **CLAUDE.md:** only new rules and gotchas (keep it short). **ARCHITECTURE.md:** new files,
  features and formats. **HISTORY.md:** a short section at the top for the release: what it
  added and why it was built that way.
- **PLATFORM_DIFFERENCES.md:** whenever one app now differs from the others.
- **RUST_PORT_NOTES.md:** Windows decisions.

## Commit (its step 5)

- The last lines are the attribution lines the session specifies. No model names anywhere else.

## Build the branch (its step 6)

```
git push -u origin <branch>            # retry up to 4 times, waiting longer each time
gh workflow run build-apk.yml --ref <branch>
gh run list -R meeee-p/linked-player --workflow build-apk.yml --branch <branch> -L 1
gh run watch <id> -R meeee-p/linked-player --exit-status
```

- This builds and tests all three apps, including the emulator check. Its files are what gets released.
- If anything fails, read `gh run view <id> --log-failed` (grep for `e: ` / `error:`).

## Merge and publish (its step 7)

```
git fetch origin main
git merge-base --is-ancestor origin/main HEAD   # main must move forward cleanly
git push origin HEAD:main
```

- `main`'s build takes the files from the branch build of the exact same commit instead of rebuilding
  them (about a minute), and tags the release `build-<that branch build's number>`. That's why the branch
  is built again if `main` moved on.
- Watch it to the end, then confirm with
  `gh api repos/meeee-p/linked-player/releases/latest -q '.tag_name + " " + .html_url'`.
- If it built everything again instead, say so (the branch build was missing, failed, or wasn't
  of this commit).

## The report (its step 8)

- The release link is `https://github.com/meeee-p/linked-player/releases/tag/build-N`.
- Keep every on-screen word and every line of the report short, plain and friendly.
