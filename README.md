# MMR Messages

A personal texting app for Android with SMS, MMS and RCS, plus a Windows program that backs everything up and can reply.
Made for one phone (Galaxy S25 Ultra) and never published.

| Folder | What it is |
|---|---|
| `android/` | The app. Kotlin, plain Views, SQLite. Build: `gradlew :app:testDebugUnitTest :app:assembleRelease` (JDK 17, SDK 36) |
| `bridge/` | Go program on libgm (mautrix-gmessages) that talks to Google Messages, JSON lines on stdin/stdout. It runs inside the app |
| `pc/` | The Windows program, see `pc/README.md` |
| `app/`, `build.sh` | The first test app from step 1. Not used any more |

## How it fits together
Android has no public RCS API, so Google Messages stays installed as the default SMS app and does the RCS sending. The bridge pairs
with it like Messages for Web. There is no permanent connection: Google's notification wakes the app, which then syncs. SMS and MMS can
also go through the phone itself when RCS is down.

## Not in here
- `test.keystore`, the signing key. Updates only install over the old app when they are signed with this exact file. **Keep a copy somewhere else.**
- `session.json`, the Google sign-in, and any messages.

New settings go into `ui/SettingsCatalog.kt` too, so the search finds them. A test fails when one is missing.

Licensed AGPL-3.0 because the bridge links libgm.
