# Daily Planner

An Android day planner with tick boxes. Everything is kept on the phone: no account, no server.

**Download (always the newest build):**
https://github.com/theboyjones-oss/daily-planner/releases/latest/download/DailyPlanner.apk

- Day view, everything view, search, repeats, carried-over tasks, swipe to clear.
- Reads the phone's own calendar, if allowed.
- One Gmail account per phone, read-only over IMAP with a Google app password. Rules in `assets/rules.js` suggest tasks and the user picks which to keep.
- Reminders, backup and restore.

## Signing
Repository secrets `PLANNER_KEYSTORE_B64` and `PLANNER_KS_PASS` sign every build with one key, so each APK installs over the last. Without them the build runs but nothing is published.
