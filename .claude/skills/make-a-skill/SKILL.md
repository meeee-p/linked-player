---
name: make-a-skill
description: Turn a job the owner wants done the same way every time into a skill, by asking them how they want it done instead of guessing. Use when the owner asks for a new skill, asks to change how a skill works, or says something like "always do X this way" about a job with several steps.
---

# Making a skill with the owner

A skill holds the owner's rules for a job, not Claude's habits. The point is to bring out the
choices Claude has been making on its own and let the owner decide each one. This is how the
`release` skill was made (Dec 2026).

## 1. Write down how the job is done today

- Look at what actually happens now: this conversation, CLAUDE.md, the repo's scripts and CI, and
  past commits. Don't describe it from memory.
- Show the owner the job as numbered steps in plain words, each one short. Give file names only
  where they help.
- Point out anything that doesn't line up, for example "CLAUDE.md says X, but lately we've done
  Y". Those are the first questions.

## 2. Find the choices, and check the facts behind them

- Every step where Claude picked one way among several (when, how much, what order, what to check,
  what to say) is a question for the owner.
- Before asking, look up the facts that decide it, so the options aren't guesses. For example,
  for the release skill: how long each GitHub build took, where the time went, and what the
  current version numbers were.

## 3. Ask

- Use AskUserQuestion with up to 4 questions per round. Each question has to make sense on its
  own, because the person may only see the dialog: name the skill and give the facts in the
  question itself.
- Put what's done today first and label it "(Recommended)" only if you really recommend it.
  Use multi-select when the choices can go together.
- **Read the answers closely.** The owner often types their own answer or asks a question inside
  one. Treat that as the real answer:
  - if it asks a question, answer it with facts;
  - if it changes the idea, say what that means, for example "combining the tests on GitHub
    wouldn't save time because they already run side by side; this would";
  - then ask a follow-up round for anything still open.
- Stop when every choice has an answer. Don't ask about things with an obvious answer; just state
  them in the skill.

## 4. Build what the answers need

- Answers often need more than words. The release skill, for example, needed a check script, a
  CI change and new version numbers.
- Build those, test them, and point the skill at them, so the skill describes things that really
  exist.

## 5. Write the skill

- Put it in `.claude/skills/<name>/SKILL.md`. The name is short, lowercase and hyphenated.
- At the top go the `name` and a `description`. The description says what the skill does and
  **when to use it**, including the words the owner would say, because it's the only part Claude
  sees before choosing a skill.
- The body is numbered steps in the order they happen, with exact commands where they matter.
  Say that these are the owner's rules and that they beat older notes.
- Keep the body short. Detail goes in files beside it (scripts, longer notes), which the skill
  points to. Anything the job needs that a fresh session won't have (scripts, settings) belongs
  in the repo, not in a temporary folder.
- Record each choice the owner made as a plain rule. Don't record the question or the
  alternatives.

## 6. Hook it up and hand it over

- Mention it in CLAUDE.md, in one line saying where it is and what it's for. If CLAUDE.md
  described the same job, shorten that part to a pointer so the two can't disagree.
- Commit it the way the release skill says.
- Show the owner the finished steps in short form, and say how to change them: just ask, and this
  skill runs again for the part they want different.

## Where a skill should live

- **One project only:** in that repo's `.claude/skills/`, so every session on the repo has it.
- **Every project** (how the owner likes to work, starting a new app, their design taste): in a
  place all projects can reach. For now, put it here and ask the owner whether it should move;
  check the current steps for sharing skills before suggesting a place.
