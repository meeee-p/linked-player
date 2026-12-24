---
name: release
description: How a finished Linked Player change becomes a release, the way the owner defined it (Dec 2026) - check here, code review, one shared version number, docs, branch build, ask before merging, publish, report. Use whenever a change is ready for the owner, and when the owner says "merge" or "release".
---

# Releasing a change

The owner defined these steps. Follow them in order and don't skip any. If one can't be done,
say so in the report. Where these steps differ from older notes in CLAUDE.md, these steps win.

## 1. Work on the branch

- All work goes on this session's `claude/…` branch. Never push to `main` without the owner's
  OK, given in this conversation for this change.
- If the owner asks for more before the merge, add it to the same release.

## 2. Check here first: `tools/dev/check.sh` (and the verify skill)

- Check the change with the verify skill: tests, trying it, and screenshots of anything visual.

- It runs the shared Kotlin tests (`:core`), the Windows app's tests (`cargo test`) and a syntax
  pass over the Android code. They run side by side and take about 30 s (a few minutes in a fresh
  container while Rust builds).
- It must end with "All passed." Fix what fails before anything goes to GitHub, so a mistake
  never costs a GitHub wait.
- New pure logic gets a test, in `:core` (`core/src/jvmTest`) and/or beside the Rust code.
- The iPhone app (Swift): `tools/dev/check.sh iphone` finds typing mistakes and tests its downloads. Whether it
  compiles, starts and plays, CI's Mac jobs show (`ios`, `ios-play`).
- Never skip, delete or weaken a test to make it pass.

## 3. Code review

- Review the branch's change against `origin/main` with the code-review skill at medium effort.
- Fix the real bugs it finds and run step 2 again.
- Mention anything you chose not to fix in the report, with the reason.

## 4. Version numbers: one shared number

- All three apps use one version number, `x.y.z`, starting at 3.0.0.
- Each release, take the **highest** version among the three apps and add 1 to the last digit.
  Give that number to **every app this release rebuilds**.
- Which apps are rebuilt follows the same rules as CI's `changes` job:

  | Changed files | Apps rebuilt |
  |---|---|
  | `app/`, `shared/` | Android |
  | `ios/` | iPhone |
  | `desktop-rs/` | Windows |
  | `core/`, `gradle/`, root Gradle files, `gradlew` | Android and iPhone |
  | `.github/` | all three |

- An app that isn't rebuilt keeps its old number. So About always shows the release an app last
  changed in.
- The last digit just keeps counting: 3.0.9 → 3.0.10. Change the first or middle digit only when
  the owner asks.
- If only `tools/` or docs changed, no app is rebuilt, nothing gets a new number and there's no
  release.
- Where the numbers live:
  - Android: `versionName` in `app/build.gradle.kts`;
  - iPhone: `MARKETING_VERSION` in `ios/project.yml`;
  - Windows: `version` in `desktop-rs/Cargo.toml`, then run
    `cargo update -p linked-player --offline` in `desktop-rs` so `Cargo.lock` matches.
- Build numbers are set by CI (the GitHub run number). Never set them by hand.

## 5. Docs

- **TO_TEST.md:** a new `### x.y.z` under each rebuilt app, newest first, with one checkbox per
  thing to try. Use the same wording as the report's test list. Update the "Current versions"
  line.
- **TODO.md:**
  - remove what's now built;
  - put new questions for the owner under "Waiting on you";
  - move ideas the owner turned down to "Decided against".
- **CLAUDE.md:** only new rules and gotchas (keep it short). **ARCHITECTURE.md:** new files,
  features and formats. **HISTORY.md:** a short section at the top for the release: what it
  added and why it was built that way.
- **PLATFORM_DIFFERENCES.md:** whenever one app now differs from the others.
- **RUST_PORT_NOTES.md:** Windows decisions.

## 6. Commit

- **First line:** short and plain. The owner reads it in the release notes ("What's new").
- **Body:** what changed and why.
- **Last lines:** the attribution lines this session specifies.
- No model names anywhere.

## 7. Push the branch and build it on GitHub

```
git push -u origin <branch>            # retry up to 4 times, waiting longer each time
gh workflow run build-apk.yml --ref <branch>
gh run list -R meeee-p/linked-player --workflow build-apk.yml --branch <branch> -L 1
gh run watch <id> -R meeee-p/linked-player --exit-status
```

- This builds and tests all three apps, including the emulator check.
- If anything fails, read `gh run view <id> --log-failed` (grep for `e: ` / `error:`), fix it, and
  go back to step 2.
- Only ask the owner to merge once this build is green. Its files are what gets released.

## 8. Ask before merging

- Tell the owner in a few lines what's ready, then ask: "Should I merge it to `main`?"
- Wait for a clear yes.

## 9. Merge and publish

```
git fetch origin main
git merge-base --is-ancestor origin/main HEAD   # main must move forward cleanly
git push origin HEAD:main
```

- If `main` moved on in the meantime: merge `origin/main` into the branch, run step 2 again, and
  build the branch again (step 7). The release reuses the branch build only for the exact same
  commit.
- `main`'s build then takes the files from the branch build instead of rebuilding them (about a
  minute), and tags the release `build-<that branch build's number>`.
- Watch it to the end, then confirm with
  `gh api repos/meeee-p/linked-player/releases/latest -q '.tag_name + " " + .html_url'`.
- If it built everything again instead, say so (the branch build was missing, failed, or wasn't
  of this commit).
- If only tools or docs changed, there's no release: say so, and link the folder on `main`
  instead.

## 10. The report, in this order

1. **The release link:** `https://github.com/meeee-p/linked-player/releases/tag/build-N`.
2. **Versions:** a small table with each app, its version, and whether it's new in this release
   or unchanged.
3. **What changed**, in plain words, by app. No jargon and no file names.
4. **To test:** a checklist of what to try on each device, with the same wording as TO_TEST.md.
5. **Your call:** things only the owner can judge, like "does this look right?" or "do you like
   how this feels?". Say exactly where to look and what to compare.
6. **Not tried on a device:** be honest about what was only checked by tests and builds, and
   anything that might be shaky.

Keep every on-screen word and every line of the report short, plain and friendly.
