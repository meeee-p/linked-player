---
name: design
description: The owner's design rules for every app (Dec 2026) - Apple's Cupertino look with Liquid Glass on every platform, color asked per app, a mockup before big changes, a polish look after every visual change and a full polish pass on request. Use whenever building or changing any screen, choosing colors or layout, or when the owner says "UX polish", "make it look nicer" or asks how something should look.
---

# Design

These are the owner's rules for how apps look and feel, chosen after comparing Cupertino,
Material, Fluent, glass, neo-brutalism and neumorphism side by side
(https://claude.ai/artifact/EkiegeYhGW7D6igsuRfZKn, which only the owner can open).
A project's own CLAUDE.md can say more about that app. An app that already exists keeps its look
unless the owner asks for a change.

## 1. The look: Cupertino with Liquid Glass, on every platform

- **Apple's layout and controls everywhere,** so every version of an app looks like one app:
  - large bold page titles;
  - content in grouped cards with rounded corners;
  - thin lines between list rows;
  - one accent color for buttons, the chosen tab and highlights;
  - a tab bar at the bottom on phones and a sidebar on desktop.
- **Liquid Glass surfaces:**
  - the tab bar floats as a frosted capsule;
  - toolbars, sheets, menus and the cards at the top are frosted glass over the colors behind
    them, for example colors taken from the album art or a photo;
  - lists and long content stay mostly solid.
- **How to build glass on each platform:**
  - **iPhone (SwiftUI):** the system's own glass (`glassEffect`, iOS 26); on older iOS, the
    system materials (`.ultraThinMaterial`).
  - **Android (Compose):** a backdrop blur library (for example Haze) on Android 12 and newer;
    a see-through tinted color on older phones.
  - **Windows:** Windows 11's Mica or Acrylic behind the window where the toolkit allows it.
    Inside the app, see-through tinted panels, since many toolkits (Slint's software renderer,
    for one) can't blur what's behind a panel.
  - **Web pages and PC tools:** CSS `backdrop-filter`.
- **Glass must never cost readability or speed:**
  - Text on glass needs 4.5:1 contrast over the **busiest** background it can sit on. Tint the
    glass more, or darken behind the text, until it passes.
  - The main action (Play, Save, Upload) stays a solid button.
  - Follow the device's "Reduce transparency" setting: glass becomes solid.
  - Blur only bars, sheets and a few cards, never every list row. Check that scrolling stays
    smooth, and use the debug log to note slow frames.
- Light, Dark and "Match the device", from the first version.

## 2. Color: ask for each app

- At the start of each new app, ask (AskUserQuestion) for its accent color and whether Settings
  should offer a choice of accents. Linked Player has red by default with 8 to choose from.
- In code, every tinted part reads the one accent value. Never hard-code a color twice.
- Colors that must be told apart also differ in lightness, not only in hue.

## 3. The feel

- Subtle motion: things slide and fade where they come from and go to. Nothing just appears.
- Haptics on taps that change something, on toggles, and at the end of a drag.
- Swipes that really move things: a sheet follows the finger and springs back if let go early.
- No clutter. One way to do each thing; rare actions go in the ⋯ menu.
- The same everywhere: a menu lists its items in the same order on every page and every platform,
  each with an icon. Counts read "1 song" / "2 songs".
- Long lists get letter headers and an A–Z bar. Removing something offers Undo. An empty list
  says something friendly instead of showing nothing.
- Touch targets at least 44 pt. On desktop, every icon-only button shows a label on hover.
- Dragging to reorder uses a handle, and taps right after a drag are ignored.

## 4. Mockups before big changes only

- **New screens and redesigns:** make a quick mockup first, on a Design canvas, with the real
  words and a made-up example of the content. Show it and wait for the owner's OK before
  building. If there are real alternatives, show them side by side. The owner may prefer what's
  already there, so keep that as an option.
- **Small changes:** build them, then show screenshots, as the verify skill says.

## 5. Polish

- **After every visual change,** a quick look at the screens it touched:
  - a missing transition or haptic;
  - wording that's out of date or not plain;
  - spacing that doesn't line up with the rest of the screen;
  - a control that looks or behaves differently from the same control elsewhere;
  - text that's too faint, especially on glass;
  - a state that was forgotten: empty, loading, an error, very long names, dark mode.
  
  Fix what you find before showing the change.
- **When the owner says "UX polish":** do the same checks across the whole app, page by page.
  List what you found in plain words, grouped by screen, then fix it (ask first about anything
  that changes how something works, not just how it looks).
