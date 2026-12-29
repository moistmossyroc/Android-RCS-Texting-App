# MMR Messages

A personal texting app for Android with SMS, MMS and RCS, plus a Windows program that backs everything up and can reply.
Made for one person and one phone (Galaxy S25 Ultra, Android 17).

**As is, without support.** Anyone may try it, but it is only made to work on that one phone. If it doesn't work on yours, you are on your own.
RCS goes through an unofficial way into Google Messages: Google can break it or object to it at any time. Keep that in mind before you pair your account.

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

## Building it yourself
You need an arm64 phone with Android 13 or newer, Google Messages with RCS turned on, and on the computer JDK 17, Go 1.26 or newer, and the
Android SDK with platform 36 and build-tools 36.0.0.
1. Set `ANDROID_HOME` to the SDK, or write `sdk.dir=...` into `android/local.properties`. If `go` isn't on the path, add `go.exe=...` there too.
2. In `android/`: `./gradlew :app:assembleRelease` (`gradlew.bat` on Windows). The app is then `app/build/outputs/apk/release/app-release.apk`.
3. `adb install` it, open it, and follow the setup. Keep Google Messages as the default SMS app.
4. To send SMS and MMS without Google Messages, allow it once over USB: `adb shell pm grant app.rcstext android.permission.SEND_SMS`, and the same
   for `RECEIVE_SMS` and `RECEIVE_MMS`.

Without `test.keystore`, the app is signed with the debug key of your own computer. Update it from that same computer, or Android refuses the update.

The Windows program is optional: `sh pc/build.sh`.

## Not in here
- `test.keystore`, the owner's signing key. Their updates only install when signed with this exact file.
- `session.json`, the Google sign-in, and any messages.

New settings go into `ui/SettingsCatalog.kt` too, so the search finds them. A test fails when one is missing.

Licensed AGPL-3.0 because the bridge links libgm.
