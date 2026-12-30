# Daily Planner

An Android day planner with tick boxes. Everything is kept on the phone: no account, no server.

**Download (always the newest build):**
https://github.com/theboyjones-oss/daily-planner/releases/latest/download/DailyPlanner.apk

- Day view, everything view, search, repeats, carried-over tasks, swipe to clear.
- Reads the phone's own calendar, if allowed.
- Gmail accounts already on the phone, added with Google sign-in (read-only). Rules in `assets/rules.js` suggest tasks and the user picks which to keep.
- Daily routines, morning briefing, evening round-off with a one-line note, Someday list, countdowns, weather with frost and rain warnings.
- Home screen widget. Reminders, backup and restore.

## Signing
Repository secrets `PLANNER_KEYSTORE_B64` and `PLANNER_KS_PASS` sign every build with one key, so each APK installs over the last. Without them the build runs but nothing is published.

## Google sign-in
Needs a Google Cloud project with the Gmail API on and an Android OAuth client for package `org.dailyplanner.app`
with the signing key's SHA-1: `4C:1D:49:05:31:D1:8A:E0:F9:57:5E:B2:F4:B5:34:19:10:E6:28:DD`. The project's audience must be
published ("In production"), or Google signs everyone out after 7 days.
