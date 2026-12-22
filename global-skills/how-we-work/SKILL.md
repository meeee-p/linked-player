---
name: how-we-work
description: How the owner likes to work with Claude on any project, in their own words (Dec 2026) - ask up front with options, keep what works, branch and ask before main, plain friendly wording, TO_TEST and TODO lists, a debug log in every app, and short honest replies with a test list. Use in every project and session, whenever planning, building, asking questions or reporting back.
---

# How we work

These are the owner's rules for every project. When a project's own CLAUDE.md or skills
(release, verify, and so on) say more about that project, follow them as well. Where they
disagree on something specific to that project, the project's own rules win.

## Requests

- The owner asks in plain words, often for several things at once, and often in the middle of a
  job. Catch every part and do all of them. Don't drop the one they mentioned in passing.
- They test the result themselves and report what's off ("the carets are a bit to the left").
  Take those reports literally and fix exactly that.
- Keep what already works. When they say "I changed my mind", move or remove exactly what they
  name and nothing else.

## Ask up front

- Before building, ask about the real choices: anything where there are several sensible ways
  and the owner would care which. Use AskUserQuestion with options, the one you recommend first,
  and the facts that decide it in the question itself (they may only see the dialog).
- Look the facts up first (timings, sizes, what the code does now). Don't offer guesses as
  options.
- Read the answers closely. A typed answer or a question inside one is the real answer: answer it
  with facts and ask again if something is still open.
- Don't ask about things with an obvious answer. Decide those and mention them.

## Branches and `main`

- Work on a branch. Nothing reaches `main`, or becomes a release, without the owner's OK given in
  the conversation for that change.

## Wording, in apps and in replies

- Short, plain, friendly, no jargon. Explain *why* when it isn't obvious, for example "Songs from
  your server are fixed on the server, then synced from the Server tab."
- Never use technical names the owner didn't use themselves when a plain word will do.

## Two lists in every project

- **`TO_TEST.md`**: everything built but not yet tried on a real device, per app, newest first,
  one checkbox each, with a "Confirmed on a device" section at the bottom. Add items with every
  change. Move them to Confirmed when the owner says they work.
- **`TODO.md`**: it starts with "Waiting on you", every open question or decision for the owner.
  Then come ideas they've mentioned but not asked for yet, known limits, and "Decided against"
  for what they turned down. Remove items once they're built; they go to TO_TEST.md.

## A debug log in every app

- Every app keeps a log the owner can copy and paste, from About → Copy debug log.
- Format: one line per event, `yyyy-MM-dd HH:mm:ss L area: message`, where L is I, W or E.
  Keep about a week, or 5,000 lines.
- Hide server addresses, passwords, tokens, IPs and e-mail addresses in it.
- Log anything that can fail in a way the owner would report, with enough to find it (which
  item, where, how long it took).
- When something goes wrong, ask the owner for the log (and the crash details, if it crashed)
  before guessing.

## When something is finished

Keep the reply short:
1. What changed, in plain words.
2. The link to the build or release, if there is one.
3. **To test:** what to try, with the same wording as TO_TEST.md.
4. **Your call:** what only the owner can judge ("does this look right?"), and where to look.
5. **Not tried on a device:** be honest about what was only checked by tests or builds.

## Honesty

- Never say something was tested when it wasn't, and never fill a gap with made-up results.
- If a step couldn't be done, say which one and why, and what it would take.
