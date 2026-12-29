---
name: release
description: Linked Player's own details for merging and for releasing, on top of the shared ship-changes skill (the owner's rules, Dec 2026) - which files rebuild which app, the docs, and the build, merge and release commands. Merging publishes nothing; a release only happens when the owner asks. Use whenever a Linked Player change is ready for the owner, and when the owner says "merge" or "release".
---

# Merging and releasing Linked Player

Follow the **ship-changes skill** (on the owner's Claude account) step by step; this file adds what's special
here. If that skill isn't available, tell the owner, and keep to its core: check, code review at medium
effort, a green branch build, **never push to `main` without the owner's OK for this change**, and **release only
when the owner says "release"**. Where these steps differ from older notes, these steps win.

- **Merging** a change to `main` builds and publishes nothing.
- **A release** hands out files that a branch build already made. It takes about a minute.

## Part A: merge

### Check (step 1)

- `tools/dev/check.sh` must end with "All passed." After a change in `ios/`, also `tools/dev/check.sh iphone`.
  Then this project's verify skill.
- New pure logic gets a test, in `:core` (`core/src/jvmTest`) and/or beside the Rust code.
- Whether the iPhone app compiles, starts and plays, only GitHub's Mac jobs show (`ios`, `ios-play`).

### Docs (step 3)

- **TO_TEST.md:** what to try, under `### x.y.z (not released yet)` of each app that changed, newest first.
  `tools/release/next-version.sh` says the number. Use the same wording as the report's test list.
- **TODO.md:** remove what's now built, put new questions under "Waiting on you", and move ideas the
  owner turned down to "Decided against".
- **CLAUDE.md:** only new rules and gotchas (keep it short). **docs/ARCHITECTURE.md:** new files,
  features and formats. **docs/HISTORY.md:** a short section at the top: what was added and why it was built that way.
- **docs/PLATFORM_DIFFERENCES.md:** whenever one app now differs from the others.
- **docs/RUST_PORT_NOTES.md:** Windows decisions.

### Commit (step 4)

- The last lines are the attribution lines the session specifies. No model names anywhere else.

### Build the branch, if an app changed (step 5)

```
git push -u origin <branch>            # retry up to 4 times, waiting longer each time
gh api -X POST repos/meeee-p/linked-player/actions/workflows/build-apk.yml/dispatches -f ref=<branch>
gh api 'repos/meeee-p/linked-player/actions/workflows/build-apk.yml/runs?branch=<branch>&per_page=1' -q '.workflow_runs[] | "\(.id) \(.run_number) \(.status) \(.conclusion)"'
gh api 'repos/meeee-p/linked-player/actions/runs/<id>/jobs' -q '.jobs[] | "\(.name) \(.id) \(.status) \(.conclusion)"'
```

(`gh run` and `gh workflow` don't work in a Claude cloud session; `gh api` does.)

- It builds and tests only the apps that changed since the last release (`-F 'inputs[all]=true'` builds all three):

  | Changed files | Apps |
  |---|---|
  | `app/`, `shared/` | Android |
  | `ios/` | iPhone |
  | `desktop-rs/` | Windows |
  | `core/`, `gradle/`, root Gradle files, `gradlew` | Android and iPhone |
  | `build-apk.yml`, `.github/actions/`, `.github/scripts/`, `tools/release/next-version.sh` | all three |

  `tools/release/changed-apps.sh build-N` says which. Anything else (docs, skills, tools) needs no build.
- It takes about 11 minutes with an iPhone change, less without. Build once, when the change is ready.
- If anything fails, read `gh api repos/meeee-p/linked-player/actions/jobs/<job id>/logs` (grep for `e: ` / `error:`). A release only uses a
  build that passed completely. When GitHub had no Mac, re-run just the failed jobs (verify skill).

### Merge (step 6)

```
git fetch origin main
git merge-base --is-ancestor origin/main HEAD   # main must move forward cleanly
git push origin HEAD:main
```

## Part B: release, only when the owner asks

- **The version** of every build is the last released one plus 1, worked out by `tools/release/next-version.sh`.
  Never raise it by hand: the 0.0.0 in the apps' files is only a stand-in.
- On an up-to-date `main`: put that version in `tools/release/released.txt`, take "(not released yet)" off the
  headings in TO_TEST.md, update its "Current versions" line, and push it to `main` as one commit `Release x.y.z`.
- `release.yml` then finds the newest build that has exactly these apps and that version, and publishes it as
  `build-N`. Apps that didn't change are taken over from the last release, with the version they had.
- Watch it to the end (the same commands, with `release.yml` and `branch=main`), then confirm with
  `gh api repos/meeee-p/linked-player/releases/latest -q '.tag_name + " " + .html_url'`.
- If no build fits, it stops and says so, for example when two branches were merged and never built together.
  Put the last released version back, build once on a branch, and release again.
- `tools/release/test_publish.sh` tries all of this in a made-up project; `check.sh` runs it too.

## The report

- The release link is `https://github.com/meeee-p/linked-player/releases/tag/build-N`.
- Keep every on-screen word and every line of the report short, plain and friendly.
