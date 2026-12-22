# Skills for every project

These skills aren't about Linked Player: they're the owner's rules for any project, kept here so
they're never lost. To use them everywhere, add them to your Claude account: claude.ai →
Customize → Skills → upload a ZIP of each folder (`how-we-work.zip`, `new-app.zip`, `design.zip` next to
this file, and `make-a-skill.zip`, which new-app uses to make a project's own skills; its source is
`.claude/skills/make-a-skill`). Skills on your account come with you into Claude Code.

After changing a SKILL.md here, make the ZIP again and upload it again:
`cd global-skills && zip -r how-we-work.zip how-we-work && zip -r new-app.zip new-app && zip -r design.zip design && (cd ../.claude/skills && zip -r ../../global-skills/make-a-skill.zip make-a-skill)`
