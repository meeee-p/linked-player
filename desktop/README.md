# Windows app, Kotlin version (no longer updated)

Replaced by the Rust Windows app in `desktop-rs/` (December 2026), which reads the same
`%APPDATA%\Linked Player` files. This version isn't built or released any more: CI skips it and it's
left out of `settings.gradle.kts`. Its last installer is linked from every release's notes ("No longer
updated").

To build it again, add `include(":desktop")` back to `settings.gradle.kts` and its job back to
`.github/workflows/build-apk.yml`.
