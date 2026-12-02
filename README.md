# Calendar Tracker (native Android, Kotlin)

Multiple custom calendars, trackers with Tick / Untick / Other statuses, daily reporting, monthly calendar, date-selection analytics with frozen text reports, reminders with quick-action buttons, and SAF-based recovery folder, backup and import/export. No accounts, no cloud, no WebView, no external calendar access.

## Build
**Android Studio:** File > Open this folder, let Gradle sync, press Run (JDK 17, Android SDK 34).

**Command line (APK):**
```
./gradlew assembleDebug      # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease    # app/build/outputs/apk/release/app-release.apk (debug-signed, installable)
```
**GitHub:** push this folder; `.github/workflows/build.yml` builds both APKs and uploads them as an artifact (Actions tab).

Requires Android 8.0 (API 26) or newer.

## Notes
- Storage: SQLite. Entities use stable UUIDs; records reference status IDs, so renaming never breaks history. Deleting calendars/trackers/statuses hides them (soft delete); records remain in the DB and backups.
- Not reported = no record. It is never counted as Untick. Completion % = Tick / (Tick + Untick); Other and Not reported are excluded; zero denominator shows N/A.
- Recovery: a verified JSON copy is written ~3 s after every change (app storage always; chosen folder too). The previous copy is kept until the new one verifies (`recovery_latest.json`, `recovery_prev.json`).
- Import: JSON backups are validated; Merge never overwrites existing items, Replace saves a safety copy first. CSV import (calendar,tracker,date,status,classification) only adds missing records.
- Notifications: per-tracker daily reminder, optional global check-in, status buttons (first 3 statuses), nothing is posted once reported. Exact alarms are used when allowed, otherwise inexact.
- Background images are stored in app storage and are not included in JSON backups (colors and opacity are).
