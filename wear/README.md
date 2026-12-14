# Wear OS app (no longer updated)

Since December 2026 the watch app isn't built or released any more: CI skips it and it's left out of
`settings.gradle.kts`. Its last build is linked from every release's notes ("No longer updated").
The phone app keeps its side of the watch features (Settings → Watch, the watch bridge), so a watch
that already has the app goes on working.

To build it again, add `include(":wear")` back to `settings.gradle.kts`.
