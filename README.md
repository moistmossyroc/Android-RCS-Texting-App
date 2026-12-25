# RCS Test (step 1)

Proves the risky parts before any Textra-style interface is built: pairing with
Google Messages, waking up on its notification while closed, and sending RCS.

- `bridge/` Go program built on libgm (mautrix-gmessages, AGPL-3.0). Talks JSON lines on stdin/stdout.
- `app/` plain Java Android app. `Listener` is the wake-up, `Bridge` runs the Go program, `Notes` posts notifications.
- `build.sh` builds `RcsTest.apk` on Ubuntu 24.04 (package list is at the top of the file).
- `test.keystore` signs test builds. Keep it, or updates won't install over the old version. Don't use it for a public release.

Licensed AGPL-3.0 because the bridge links libgm.
