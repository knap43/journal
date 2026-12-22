# Journal

A quiet, private journal for Android — dated entries, photos, search, and a full export.

Kotlin · Jetpack Compose · Material 3 · Room · Coil

## Features

- **Dated entries** on a timeline grouped by month; any entry can be moved to another day.
- **Photos** chosen with the system photo picker (no storage permission) and copied into
  private app storage, so deleting them from the gallery never breaks an entry.
- **Autosave** — there is no save button. Blank pages are discarded on the way out.
- **Search** across titles and bodies.
- **Journal folder** (optional): keep each entry as a Markdown file in a folder you choose, where
  other apps can edit, add, rename and delete them. The folder is reread whenever the app opens.
  If an entry changed both in the app and in its file, both versions are kept; a folder that is
  missing or empty never removes anything.
- **Export** to a single zip:
  - `journal.json` — every entry, machine-readable
  - `entries/YYYY-MM-DD.md` — Markdown with YAML front matter
  - `attachments/` — the original images, linked from both
- **Import** of such a zip, skipping entries that are already there.
- Kept out of cloud backup and device-to-device transfer.

## Build

Requires JDK 17 and the Android SDK (platform 36).

```fish
sudo pacman -S jdk17-openjdk
set -Ux ANDROID_HOME ~/Android/Sdk   # or wherever your SDK lives
./gradlew assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

Every build is signed with the shared key in `keystore/`, so one installs over another without
losing entries. The key is public: it proves nothing about who made a build. Debug builds
(`./gradlew assembleDebug`) install beside the real app as “Journal (test)”.

### Files in the journal folder

```markdown
---
date: 2026-12-22
title: "Optional"
created: 2026-12-22T19:51:02.123Z
tags: [anything else here is kept]
---

The text.

![](photos/picture.jpg)
```

All of the front matter may be left out: the date then comes from a file name such as
`2026-12-22.md`, or from the file's modification time. Photos belong in `photos/`, linked on the
last lines.

## Layout

```
app/src/main/java/com/knap43/journal/
├── data/        Room entities and DAO, repository (attachment files), folder sync, exporter, importer
├── ui/timeline  month-grouped list, search, export
├── ui/editor    the page itself: date, title, photos, body
└── ui/theme     dark palette, #e1a34f accent, serif for prose
```
