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

## Replying, and from anywhere
- The phone does the sending. `ComputerLineService` keeps one request open (`GET /line`, held up to 4 minutes, so no polling).
- `replies.go`: what was written here until the phone confirms it. The phone stores the reply's id in the same transaction as
  the message (`computer_replies`), so an answer that got lost never sends twice. After 10 minutes nothing goes out any more.
- `live.go`, `ComputerNews.kt`: the phone tells what changed as rows of its own tables. They only go into the view, never into the backups.
- `outside.go`, `ComputerDoor.kt`: a tunnel leads to 127.0.0.1:47822. The phone opens a WebSocket at `/door`, and our own TLS and
  token run inside it, so the tunnel sees only encrypted bytes. Strangers get 404, and pairing isn't possible from there.
- Between WebSocket and web server there has to be a pipe: the server cancels reads, which would end the WebSocket.
- `/line` carries `can=2` from phone 0.42 on: files, answers, new chats, reactions and reading. Older phones only get plain texts.
- A new chat can take Google Messages a minute. The phone does it beside the line, names it in `busy`, and reports it to `POST /settled`.

## The window
- `outgoing.go`: files wait next to the settings, the phone fetches them (`GET /outgoing`) as `sent-<reply>-<n>`, and they go into `media/` here.
- `looks.go`, `ComputerLook.kt`: colors, contact photos and the address book, sent when they change and only while Reply from the Computer is on.
- `window_place_windows.go`: puts the window back where it was. Edge remembers that by address, and ours changes with every start.
- `alerts.go`, `desktop_windows.go`: the icon next to the clock and Windows notifications. The phone decides what deserves one, so what is
  muted, quiet, blocked or spam there stays silent here.
- `check.go`: once a month the newest messages are opened and `media/` is compared with what was there before. It only speaks up when something is wrong.

## Next
Tailscale Funnel as another way in: `tailscale funnel --tcp` or `--https` to port 47822.
