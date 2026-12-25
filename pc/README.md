# MMR Messages for the home computer

A small Windows program (Go, no console window) that keeps a copy of everything the phone app has, as normal files,
and shows it in a window. Build with `build.sh`. Settings, the certificate and a log are in `%LOCALAPPDATA%\MMR Messages PC`.

## The backup folder
| | |
|---|---|
| `messages-<date>.zip` | All messages and settings of that day: the last 7, and one of every month for good |
| `media/` | Every photo, video and file once. Never deleted here |
| `Chats/<name>/<year>.html` | Readable in any browser. Made new after each backup, only where something changed |
| `kept-<time>.zip` | A full copy that was about to be replaced by one with less than half the messages (new or emptied phone) |
| `replaced/` | Files that came again with another size |
| `mmr-backup.json` | Marks the folder. Without it nothing is written, so a network drive that is away can't be mistaken for an empty folder |

`messages-*.zip` and `media/` are laid out like the phone's own backup folder, so a copy of it on the phone restores there too.

## How it works
- `pairing.go`: a 12-character code, typed once. Both sides prove they know it with an HMAC over the certificate they see
  (`utils/PairingCode.kt` on the phone), so nobody in between can join. After that: TLS with that one certificate, and a token.
- `computer.go`: what the phone talks to, port 47820. `discover.go`: answers "where are you?" on the same port over UDP.
- `folder.go`: the only place that writes to the backup. New files get their name when they are complete.
- `archive.go`: reads the newest copy, unpacked next to the settings because databases on network drives are slow.
- `window.go`, `web/`: the window, a page on 127.0.0.1 with a secret in its address, opened with Edge.
- On the phone: `data/HomeComputer.kt` (finding, pairing, requests), `data/ComputerBackup.kt`, `notify/ComputerBackupJob.kt`.

What the phone hides is hidden here: locked and blocked chats, trash. Locked and blocked ones are in the zips. "Don't sync"
chats and messages, and the trash, never leave the phone (`MessageStore.copyToSync`).

## Next
Replying from the PC: the phone has to do the sending, so it needs a way to be woken.
