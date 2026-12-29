# MMR Messages (step 2)

Our own Textra-style app: Kotlin, plain Android views, SQLite, no ads, analytics or trackers. Personal use, sideloaded.
Shown as "MMR Messages" on the phone. The package id stays `app.rcstext` so updates keep the data. Installs next to the step 1 test app (`app.rcstest`), and pairs separately.

## Layout (`app/src/main/kotlin/app/rcstext`)
- `bridge/` `BridgeProtocol` turns JSON lines into typed events (pure). `BridgeProcess` runs the Go program.
- `data/` `MessageStore` is the local database. `MessageRepository` is the only thing screens talk to.
- `notify/` `GoogleMessagesListener` is the wake-up. `MessageNotifier` shows each message once. `QuickReplyReceiver` sends replies.
- `ui/` screens, theming (`AppSettings`, `Palette`) and small view helpers.
- `utils/` pure helpers, plus `EventLog` (timings only: never log message text, names or numbers).

## Rules worth knowing
- The bridge and database run on one worker thread, so there are no locks.
- The bridge closes 90 seconds after the last screen closes. There is no permanent connection.
- The bridge can only send to chats it has listed since it started, so messages queue until the first sync.
- Quick reply is only offered when exactly one chat has the notification's name.

## Pairing and the Google sign-in
Google has been removing QR pairing, so the main path is Google Account pairing: `GoogleSignInActivity` opens Google's own
page, then hands the cookies and a one-time token to the bridge. The cookies can open the whole Google account. They live
only in the bridge's `session.json` in private app storage, go only to Google, and the WebView's copy is wiped after pairing.
Never log or share them. The bridge does not write the session until pairing has finished.

## Everything is kept on the phone
The user's rule: once a message or file is here it stays until they delete it here. Nothing may depend on a cloud.
- `HistoryLoader` first fills gaps (`history.missed_since`), then walks every chat back to its start, once. It stores its
  place after each page. SMS/MMS come from the phone's own storage instead, so those are skipped.
- `MediaSaver` copies the phone's MMS files and downloads Google's files into `files/media`. `attachments.source` says
  where a file came from. Failures are retried with growing waits, never dropped. Over 10 MB waits for Wi-Fi.
- Deleting or unsending in Google Messages never deletes our copy. Deleting here is final (`deleted_messages`).
- Unpairing removes only the Google sign-in.
- Google's chat and message ids belong to one phone's Google Messages database. If that database is ever reset, or a
  backup is restored on another phone, ids can clash: old rows must get new ids first. NOT handled yet.

## Chat options, new chats and contacts
- `chat_options` holds pin, mute, sync off and deletion time, apart from `conversations`, whose rows are replaced on sync.
- "Don't sync" stops fetching old history and files. The coming PC backup must skip those chats and `sync_off_messages`.
- `NewChatActivity` reuses an existing chat, or has Google Messages make one. That alone sends nothing.
- Picked files are copied to `files/media` first (`sent:` source). With several files, each is its own message.
- `ContactBook` reads names and pictures from the phone's contacts. Pictures show for one-to-one chats only.

## Sending later, reactions and per-chat choices
- A scheduled message is a normal row with status SCHEDULED and `sent_at` in the future. Send delay uses the same path.
  `ScheduledSendReceiver` sets one exact alarm, for the next one due, and again after a restart.
- Blocking and renaming only affect this app. `CHATS` puts the custom name in place, alert matching uses Google's.
- A chat gets its own Android notification channel only once its notification settings or vibration are opened or changed.
- Android locks a channel's vibration, so `MessageNotifier.applyVibration` replaces the channel ("key#time") and carries over sound and pop-up.
- `ShareTarget` is the only screen other apps can open with data. It must keep refusing our own file addresses.

## Reactions without RCS, and settings
- `utils/TextReactions.kt` writes Google's reaction text for SMS and turns Google, Textra and iPhone reaction texts back into
  reactions. This happens only when a chat is shown (`foldReactions`): the stored texts never change. English wording only.
- Settings follow Textra's sections, names and order (read from Textra 4.77 on the phone). `SettingsPage` builds every page.
  Only add a row once it works. A chat's own choices live in `ChatSettingsActivity`; null means "follow the main settings".
- The installed version is next to the title in the chat list and under Settings > About. Raise it for every install.

## The chat screen
Copied from how Textra 4.77 behaves on the phone, except photos, which follow Discord.
- Tap a message: `MessagePopup` at that message (reactions, copy, share, forward, delete, info, select). Tap a photo: opens it.
  Hold anything: selection (`SelectionBar`), and React for a photo is under its More menu.
- `ThreadActivity` holds the screen; `MessageAdapter` draws messages, `MessageActions` does things with them.
- `RollDown` unrolls that page over the chat like Textra (see-through window, no Android slide).
- The arrow at the top opens `ChatInfoActivity` (mute, pin, delete, call, look, media, people).
- `PhotoPanel` shows recent photos where the keyboard was; `AttachedStrip` the picked ones; `CropActivity` works on our copy only.
  GIFs and stickers from the keyboard arrive through the text field's content listener.
- Colors: `ColorDialog` + `ColorCarousel`. Previews use `BubbleDrawable`, the same code as real bubbles.
- Every screen but the first has a back arrow (`pageToolbar`).

## Popups and the chat list
Rule: no stock Android popups. Use these, never AlertDialog, Toast or the system date pickers:
- `showMenu` (grows out of the top right corner), `showActions`, `confirm`, `showText`, `choosePreviewed`, `showDialog`, `showToast` (`Notices`).
- Top bars use `barGradient` (left to right only, so stacked bars show no seam), the tall title `fadingGradient`, round buttons `ovalGradient`. Colors come from `gradientColors`, tested to keep text readable on any theme color.
- `WheelPicker` for date and time. Android's permission questions, share sheet and photo picker can't be restyled.
- `ReachHeader` is the tall title that starts the chat list lower (Settings > Customize Look > One-Handed List, on by default).
- The app icon is a plain transparent PNG on purpose: Android paints black behind an adaptive icon without a background.

## SIMs
Rule: a message never leaves from another SIM without asking.
- `SimCards` reads Android's SIMs (needs the Phone permission) and remembers ones that drop out. `matchGoogleSim` links them to
  Google's list; its number is Android's subscription id, not the slot. When name and number disagree there is no link, because a guess could use the wrong number.
- `chooseSim` order: the chat's own, the default in Settings, Google's for that chat, the last one used there.
- Every message stores its SIM (`messages.sim_id`) and is sent with it. SIM gone: status `NO_SIM`, nothing is sent, an alert says so.
  The bridge refuses too (`errNoSIM`). Afterwards `checkSim` compares with the SIM Google reports and warns when it differs.
- Which SIM received an SMS comes from the phone's own copy. Google Messages doesn't say it for received RCS messages.
- `SimChip` next to the chat name shows it; tap to change. `SimWarning` above the text field only appears when that SIM can't be used.

## RCS, SMS and MMS settings
- Google Messages sends, so only these can be real: read receipts (we simply don't report the chat as read; `privately_read` keeps it read here),
  typing both ways, `ForceRCS` (no fallback to SMS), picture size, accents and splitting. Delivery reports and "convert to MMS" are Google's alone.
- `Your Mobile Number` comes from Google with the SIM list. It stays in memory: never log or store it.
- `fileToSend` makes pictures smaller right before sending. The bridge sends the messages of one chat strictly in order (`chains`).
- Channel settings (vibration, badge) only change through `applyAlertSettings`.

## Notes, links, codes and the sync icon

- Notes to Self is the chat `local:notes`. The `local:` prefix keeps it away from everything that talks to Google; it is
  written by `MessageStore.saveNote`, never queued. It has no other copy, so delete questions say so (`otherCopy`).
- `utils/TextDetails.kt` finds phone numbers, US style addresses and one-time codes. `ui/DetailLinks.kt` underlines and opens them.
- Android hides texts with one-time codes from notification listeners. `MessageRepository.showHiddenAlert` waits for the text
  from the bridge or the phone's SMS (25 s at most) and only then posts our alert, with its Copy button.
- Google's "Device pairing" notice is hidden only within 10 minutes of our own connection, so one about a stranger's device
  stays visible. `SyncLine.kt` decides what the sync icon says; `notify/SyncJob.kt` also checks every 6 hours.
- Sent bubble color order: SIM, chat, RCS, general. The second SIM is purple by default. The send arrow follows the same SIM color.
- `SnugTextView` keeps bubbles as narrow as their longest line. Messages of 1 to 6 emoji are drawn large without a bubble.

## Matching imported history to live chats
Chats are matched by the numbers in them (`addressKey`). With two SIMs, Google lists the user's other number as an extra
participant, so `findOwnNumbers` learns both and they are left out. `EventLog` also goes to logcat (`adb logcat -s rcstext`).

## Build
`local.properties` (not committed) needs `sdk.dir` and `go.exe`. JDK 17. Then:
`./gradlew :app:testDebugUnitTest :app:assembleRelease`
Gradle builds the Go bridge itself. Builds are signed with `../test.keystore`, or with the debug key when that is missing.

## Not done yet
The PC app is on hold until the Textra features are in and tested. Improvements on Textra also wait for that.
Textra batch 2 (look and notifications): Quick Reply popup, emoji style and
skin tone, app icon color, auto-theme contacts, notification actions and icon, repeat alerts, in-chat sounds, undo delete.
Other Textra settings still missing: Group Messaging mode (send to each separately), Smart Reply, chat shortcut on the home screen, share chat as email.
Textra batch 3 (media): voice memos, contact cards, web previews, GIF search (needs a Giphy key), messages-to-keep limit.
Every feature listed here has to end up in the app.
Also: encrypted backup and restore, home computer sync.

## Search, themes, swipes, quick reply, saved page and the bridge flag (0.25)
- `utils/LooseSearch.kt` (pure): scores a text 0..100. Exact phrase, words in any order, word starts, inside a word, then typos. Exact hits show first from SQL, then `MessageStore.searchLoosely` goes through everything on its own thread.
- `utils/BridgeProblem.kt` (pure) decides what is wrong, `data/BridgeHealth.kt` keeps the clocks. No sync for 45 s: one restart. Another 45 s: flag (alert, red banner in list, chats and Connection). No internet, a chat that was never paired and the user's own Unpair are not problems.
- `ui/LookThemes.kt` holds the ready-made themes. `AppSettings.useTheme` sets the general colors only; colors of single chats and SIMs stay. The wallpaper is copied to `files/wallpaper.jpg`.
- `ui/SwipeRows.kt`: the row always glides back. ItemTouchHelper has to be attached anew for that, because the list has no item animator.
- `ui/QuickReplyActivity.kt`: opened by an alert, its Popup button, or by itself (needs Appear on top). It never marks as read on its own.
- `ui/SavedActivity.kt`: everything saved, by kind and by chat. `ui/PictureGrid.kt` is shared with a chat's Media page.
- After a one-time code Android also hides the ordinary texts that follow in that chat; `showFoundAlerts` looks those up too.

## Sending without Google, viewer, backup and undo (0.26)
- `utils/SendRouting.kt` decides per message: Google Messages (bridge), the phone itself, wait, or ask. SMS/MMS chats go
  through the phone when RCS is down, or after 20 s without a connection. RCS chats follow "When RCS Is Down" (default: ask).
  "Never fall back" always waits.
- `data/PhoneSender.kt` sends with SmsManager, `utils/MmsPdu.kt` writes the MMS. Such messages have ids `tmp_phone_...` until
  the phone's own copy is imported (`MessageStore.recognize`). No result after 30 min means not sent (checked at app start).
- `notify/PhoneReceivers.kt` hears incoming SMS/MMS from Android. The default SMS app still stores them, so some default SMS
  app must exist. Being that app ourselves is a possible later step.
- Doubles: Google's copy sometimes lacks our id, so placeholders are also matched by content. Old doubles are removed at start.
- `ui/ViewerActivity.kt` + `ui/ZoomImageView.kt`: photos and videos of one chat, full screen, swipe between them.
- `data/Backup.kt` + `ui/BackupActivity.kt`: one unencrypted zip (messages.db + media). Restore only adds what is missing.
  Not included: Google sign-in and settings.
- Deleting hides at once and deletes after 6 s (`MessageRepository.deleteSoon`), which is what Undo uses.
- Checked on an emulator only: real carrier MMS and a real RCS outage are still to be confirmed on the phone.
- Next (0.28): reminders, background per chat, day/night themes, voice memos, search filters.

## Unread list, failed messages and choosing how to send (0.27)
- The "N unread" button in the tall title opens the chat, or a list when there are several (`ReachHeader`, `openUnread`).
- Failed or held messages are red. A tap offers Resend, Send as SMS/MMS, Copy, Delete (`ThreadActivity.decideFailed`).
  Resending one Google already knows makes a new message and removes the failed one (`MessageRepository.renew`).
- `ui/TapOnlyField.kt`: while the keyboard is closed, a swipe over a text field never opens it.
- The RCS/SMS/MMS label is a button. `SendWay` is kept per chat until changed; filled label = fixed, outline = automatic.
  RCS can only be forced in chats Google Messages says are RCS.
- No internet at all: SMS/MMS chats go through the phone at once instead of after 20 s. RCS chats ask after 20 s.
- 0.27.1: copies are only paired within 3 seconds. 0.27 briefly used 2 minutes, which hid texts that were really sent twice;
  `HistoryImporter.bringBackMerged` reads the recent SMS again once to restore those. Don't widen it again.
- 0.27.1: the delivery line no longer names the SIM, the notice above and the bubble color already show it.

## Contact circles and a wrong unread count (0.27.2)
- Contact Circles: all in the theme color (now the default), a color each, grey, or one picked color. Circle Edge: off, glow
  (default) or fade out, drawn by `ui/CircleDrawable.kt`. It paints past the view, so `Avatars` turns off clipping around it.
- In top bars a circle in the bar's own color is lightened, and has no glow.
- Chats that only come from the phone's storage keep their own read state on every import (`saveImportedConversations`).
  Before, each new text made all of them unread again.

## Swipes in the chat list (0.27.3)
- `ui/SwipeRows.kt` is our own touch handling, no ItemTouchHelper: a pulled row rests open next to one button and only a tap on
  that button does something. Tapping the row, pushing it back, touching elsewhere, scrolling or a list change closes it.
- `utils/SwipeRest.kt` decides whether it stays open (past 35% of the button, 65% when moving back).
- Pulling right also shows the chat's message count. The new-message button hides while it would cover the row's button.

## SMS permission and a flat icon (0.27.4)
- Updates installed from a file can leave SEND_SMS refused without a question. "Send this chat as" now always lists SMS and MMS,
  asks when one is picked, and `ui/SmsPermission.kt` explains Android's own page when it is refused.
- The icon is flat: one soft fade each for stone and moss (`app/icon-source.svg`).

## Circle in chats, snug bubbles, refused SMS (0.27.5)
- READ_SMS and SEND_SMS share one switch on Android's page, but sending can be refused while it says Allowed. A message that needs
  the phone then becomes `NEEDS_SMS` (red, tap to fix) instead of waiting silently. It stays in the queue: it goes out when SMS is
  allowed (`sendBlocked`) or Google Messages is back. The log line says which part is refused (`describePermission`).
- SMS chats give Google Messages 8 s to connect, RCS chats 20 s. A VPN with nothing under it counts as offline.
- Bubbles shrink with their status line. Its layout width must stay WRAP: a stretched TextView doesn't ask for a new layout.
- Circle in Chats: Outline (default) or Filled, for the top bar of a chat, contact page and quick reply (`Avatars.barOutline`).

## Selecting single pictures (0.27.6)
- What is selected is a `MessagePart` (a file by position, or the text), not a message. `PickedMessage` says which parts and whether
  that is all of it. Copy, share, forward, save and delete use only the picked parts; lock, sync, info and reactions the message.
- `ui/SelectionMarks.kt` draws the check marks next to each part; the adapter only keeps the room free.
- A deleted file keeps its row with `retry_at` = NEVER and no path, a deleted text leaves a "text:<id>" row in `deleted_messages`, so
  a sync can't bring them back. On purpose no new database version: a backup can only be restored into the version it came from.

## Group details page and empty alerts (0.27.7)
- The page behind the arrow shows a group's size in its circle, a rename button on the bar's edge, Group Theme Color, and each person with
  picture, number, color and menu. `model/GroupMember.kt` finds a message's sender among them by name or number.
- One color per person: `AppSettings.personColor` (by number) and the contact color of their own chat are always written together
  (`setChatColor`, `ChatInfoActivity.pickColor`). In a group it beats the group's color for that person's bubbles.
- A group text is an MMS. While it downloads it sits empty in the sender's own chat, in Google Messages and in the phone's storage.
  `Message.isEmptyIncoming` never makes an alert, one Google is still fetching isn't stored, and `HistoryImporter.lastFinishedMms` stops
  before an MMS without content (up to 6 hours) so it is read once it is complete. Before, it was read empty and never again.

## SMS permission on the real phone (checked 2026-12-23, 0.27.7)
- Installed from a file, Android closed the permission question by itself in under 0.1 s. SEND_SMS, RECEIVE_SMS and RECEIVE_MMS stayed refused
  while the App permissions page showed SMS as allowed (that was only READ_SMS).
- Fixed over USB, with the owner's okay: `adb shell pm grant app.rcstext android.permission.SEND_SMS` (also RECEIVE_SMS and RECEIVE_MMS).
  Needed again after an uninstall.
- Confirmed: with Wi-Fi and data off, a text left through the phone in under a second, from the chosen SIM. Offline receiving and MMS not yet.

## Chats Android hides from us (0.27.9)
- For an app that isn't the default SMS app, the phone's thread list (`content://mms-sms/conversations?simple=true`) leaves some chats out
  (provider log: canReadRestrictedMessages=false), while their messages can be read. The importer skipped those messages for good.
  `HistoryImporter.addUnlistedThreads` now takes who is in the chat from the messages themselves.
- `rereadOnce` reads the last 3 days of SMS and MMS again, once. On the phone: 232 read, 7 not known from Google, the missing text among them.
  Older messages from before that window, received while Google Messages was offline, may still be missing. The import log line says how many were new.
- 0.27.8 was a diagnostic build on the cable only.

## Times, trash, reminders, daily backup and missing messages (0.28)
- **Time pull** (`ui/TimePull.kt`): pulling a chat left slides the user's own bubbles away and shows when each message
  came. `sent_times` holds the sender's time only when it is at least 60 s earlier (as in Textra), from `date_sent` of the
  phone's SMS/MMS. Google's bridge doesn't give it for RCS.
- **New tables** are made in `MessageStore.onOpen` with IF NOT EXISTS. The database VERSION stays 6 so old backups restore.
- **Trash**: deleted messages keep their row, filed under conversation `trash:<batch>` (`IN_TRASH`). Every query over all
  messages must leave those out. A deleted text or file of a message that stays becomes a message of its own
  (`trash_parts`). Thrown out after `TRASH_DAYS`. `saveMessages` skips whatever is in the trash.
- **Missing messages**: `utils/MissedMessages.kt` pairs the phone's SMS/MMS with ours one to one, nearest in time first.
  Daily for 30 days back; more than 25 missing is never added without asking.
- **Reminders**: `reminders` table, one alarm for the next one (`notify/Alarms.kt`).
- **Slow RCS**: 5 minutes after a one-to-one RCS message left, `checkDelivery` loads the chat again and offers SMS. Never
  sends by itself.
- **Doubles**: Google cuts spaces off the ends of a text, the phone keeps them. Texts are compared trimmed since 0.28.1,
  still within 3 s only. A one-time pass removed the 900 or so doubles this had left on the user's phone.
- **Daily backup** (`data/BackupFolder.kt`, `BackupJob`): a folder picked by the user gets `messages-<date>.zip` (7 kept) and
  `media/` (only grows). An unfinished run never replaces a good copy.

## Folders, locks, spam, codes and moving around a chat (0.29)
- **Grouped bubbles** (`utils/Grouping.kt`): same person, under 2 minutes apart, nothing drawn in between. `MessageAdapter.onCurrentListChanged`
  redraws rows whose neighbors changed, because DiffUtil only sees the message itself.
- **`ui/ScrollHelp.kt`**: the floating day, and the button back down with the number of new messages. **Go to a Date** is `ui/DayPicker.kt`.
- **`data/ChatSorter.kt`** works out spam, code senders and Needs reply each time the list loads. Only the user's own decisions are
  stored (`chat_extras`, `chat_folders`), so a changed rule counts at once. The rules are pure functions in `utils/ChatSorting.kt`.
  A contact, anyone the user wrote to, and a one-time code are never spam.
- **Old codes** go to the trash from `SyncJob`, only from senders that send little else, and only codes from after it was switched on.
- **Locked chats** (`ui/ChatLock.kt`): this hides, it doesn't encrypt. Every screen for one chat implements `ShowsChat` and closes by itself while
  locked; `ThreadActivity` covers itself and asks. Search, the saved page, reminders and alerts leave locked chats out.
  New code that shows or announces messages must check `repository.isPrivate(id)`.
- **Chats read with `SELECT *`** (`conversationWith`, `liveConversationFor`) have none of the user's options. For anything that depends on muted,
  blocked or locked, load them again with `conversation(id)`. An alert leaked a locked chat's text this way during testing.

## Words in pictures, voice memos, widget and the car (0.30)
- **`file_texts`** holds the words in pictures and voice memos, by message and position. An empty text means "looked, nothing there".
  `MessageStore.searchFiles` searches them; hits carry the file they were found in.
- **`data/PictureReader.kt`** uses ML Kit's bundled reader (adds 7 MB to the APK, works offline). Its usage reports to Google are taken out: the
  manifest removes the `datatransport` services, and the log then says "Transport backend 'cct' is not registered". Check that line
  after every update of the library. The latest 40 pictures are read when the search page opens, all others by `PictureTextJob` while charging.
- **`data/VoiceReader.kt`** hands a recording, decoded to 16 kHz, to Android's on-device recognizer. Never the online one. The emulator's
  speech model doesn't load, so this is only confirmed up to the recognizer being called. `ui/AudioDialog.kt` plays and shows the text.
- **`notify/ChatsWidget.kt`** redraws from `notifyListeners`, only when something shown has changed.
- **Android Auto**: `carExtras` adds reply and mark-as-read as invisible actions to every alert. Not tried in a car. As a sideloaded app it needs
  "Unknown sources" in Android Auto's developer settings.

## Search filters, day and night, chat backgrounds, recording (0.31)
- **`model/SearchFilter.kt`** turns who/when/what into SQL. All four searches in `MessageStore` go through `searchable(filter)`, which also keeps
  trash and locked chats out. With no text typed, a filter alone lists the newest matches.
- **`ui/AutoTheme.kt`** switches between a day and a night theme before a screen is drawn. Colors changed by hand are kept in the theme in use.
  `LookTheme` now also holds text colors, RCS bubble and send button; themes saved with 5 colors still load.
- **`ui/Wallpaper.kt`**: a chat's own picture is `wallpaper-<uuid>.jpg` in `filesDir`.
- **`ui/VoiceRecorder.kt`** records AAC (24 kbit/s for MMS, 64 for RCS). Leaving the app ends the recording and keeps it.

## Contacts, shortcuts, sharing and alerts (0.32)
- **`utils/ContactCard.kt`** reads vCards. Sent ones are attached as `text/vcard`: libgm doesn't know `text/x-vcard`, which is what Android calls them.
- **`ui/Sharing.kt`**: chat shortcut, chat as a text file (`cache/shared`, emptied each time), contact card dialog.
- **`AlertRepeatReceiver`** posts the alert that is still in the drawer again. Nothing about it is stored. `EXTRA_POSTED` tells a newer alert of the same chat apart.
- **Wake the screen** uses the old bright wake lock; the newer ways need a full-screen page. Not during Do Not Disturb.
- `raw/received.wav` was generated for this app.

## Backups hold everything, emergency contacts, clean-up (0.33)
- **`data/BackupExtras.kt`** adds `settings.json` and the chat backgrounds (`look/`) to both kinds of backup. SIM choices and what only means something
  on one phone stay out (`ONLY_HERE` in AppSettings). After a restore the user is asked whether to use the settings.
- **Restoring**: the messages come first in the zip, so a file that ends early still gives them back. A file that didn't come along leaves the message
  without a path, so it is loaded again. A later, complete backup fills it in. Nothing unsent goes out: it comes back as failed. The folder restore
  skips copies it can't read. All of this was checked with whole, cut-off and damaged files.
- **Emergency contacts** (`urgent_<chat>` in the settings): their own channel, played as an alarm. Android only lets a channel through Do Not Disturb if the
  app had that permission when the channel was made, so `urgentChannel()` has one channel for each case.
- **Quiet hours** put alerts on the silent channel. Reminders and warnings about unsent messages still ring.
- **Reminders** have `only_unanswered`, added to the table in `onOpen`. An answer drops them.
- **`utils/FileCopies.kt`** finds files with the same content. Merging points every message at one file, so always ask `isFileUsed` before deleting a
  file. Files of messages that aren't sent yet are left alone.
- **`ui/Templates.kt`**: texts in the settings as a JSON list, behind the plus in a chat.

## Replies, dates, parcels and PDF (0.34)
- **Replies**: `reply_to` goes to and comes from the bridge (libgm's `ReplyPayload`). Table `replies(id, reply_to)`. Only offered in RCS chats and for messages
  Google knows. `Message.quote` is filled in by `MessageStore.messages`. Answers loaded before 0.34 have no quote. Not yet confirmed with a real RCS chat.
- **`utils/EventTimes.kt`** finds days with a time, counted from when the message was sent. A bare "tomorrow" is left alone. A tap opens the calendar app with a
  new entry, so this app needs no calendar permission.
- **`utils/Parcels.kt`**: UPS and USPS numbers are recognized by their form, FedEx and DHL only when the carrier is named. Nothing goes online before a tap.
- **`ui/ChatPdf.kt`** draws a chat on pages, with small copies of up to 400 photos.

## Pins, pinching, app icon, list photos and motion (0.35)
- **Pinned messages** (`ui/PinBar.kt`): table `pins(id, pinned_at, until)`, `until` 0 is for good. Only on this phone, nobody else sees it. Pins that ran out
  are left out by the query and removed with the next change. An open chat refreshes itself when the next one runs out.
- **`PinchToResize`** (`ui/Motion.kt`) changes the general text size. `ThreadActivity.keepTextSize` keeps the screen from being drawn again for it.
- **App icon** (`ui/AppIcon.kt`): two activity-aliases. `.ui.ConversationListActivity` is only an alias now, the class is `ChatListActivity`. Never rename that
  alias: icons on the home screen hang on it. Start `ChatListActivity` from code, because the alias may be off.
- **My Wallpaper** (`ui/WallpaperTheme.kt`): `wallpaperTheme` holds the theme last made, so a new wallpaper is noticed. Off while Day and Night is on.
- **`KeyboardRoom`** is the only thing that sets the bottom padding of a screen. The photo panel counts as covered by the keyboard.
- **`countArrivals`** decides which messages slide in. A sent message changes its id twice, and must not slide in again.
- **`Thumbnails`** keeps its cache by size. Without that, the small copy from a list showed up blurry in the chat.

## Pull to reply, a notch for the text size, renaming, split photos (0.35.1)
- **`ReplyPull`** (`ui/ReplyPull.kt`): a received message pulled to the right starts an answer. `ThreadActivity.linksReply` decides what kind: RCS gets a real reply, anything else gets the quote written into the text (`utils/QuotedReply.kt`). An RCS reply that ends up going out as SMS gets the quote too.
- **`utils/TextZoom.kt`**: pinching holds on to 100 % for about two steps. `ScrollHelp.showZoom` shows the percentage.
- **Split photos**: Google turns an RCS photo with a caption into two messages, and our own id can come back on both. `isCaptionOf` keeps the photo for the message that is really the photo. `joinSplitPhotos` fixed older ones once, and only where both pictures look the same (`utils/SamePicture.kt`).
- **`renameChat`** (`ui/DetailLinks.kt`) for every chat. Queries that show a chat's name use `CHAT_NAME`, so search and alerts follow. Google's alerts are still matched by the original name.

## New in 0.36

- **Secondary buttons**: icons in menus use `Palette.button`. With no color picked it is white or black, whichever has more contrast (`clearestOn`). A picked color is lightened or darkened until it is clear (`visibleOn`).
- **Bars**: frosted (`FrostedScreen`, a blurred copy of the list behind the bar, only as see-through as `glassShare` allows for readable text) and colored by time of day (`barColorAt`). Both off until switched on, like the floating text field.
- **Bubbles**: `ChatBubbles` gives an alert its shortcut and bubble. `BubbleActivity` is `ThreadActivity` with another manifest entry. Never for locked chats. `MessageNotifier.dismiss` leaves a chat alone for a few seconds after Float This Chat, because taking its alert away closes the bubble.
- **Quick Settings** (`notify/Tiles.kt`): New message, and Quiet messages, which overrides quiet hours until they would next change (`quietOverride`).
- **Read aloud** (`ReadAloud`): only voices that work without internet.
- **Translate** (`data/Languages.kt`, `ui/Translate.kt`): ML Kit on the phone. A language is about 30 MB, downloaded from Google once and only after asking. Text is never sent. Adds 8 MB to the app. ML Kit is started by `MlKitStart` only.
- **Chat Stats** (`StatsCounter`, `BarChart`): counted fresh each time. All-chats numbers leave out locked, blocked and trashed chats.
- **On This Day**: same date in earlier years, also without locked, blocked and trashed chats.

## New in 0.37

- **App icon colors** (`AppIcon`): one activity-alias and one `drawable/icon_*` each. They are plain vectors, not adaptive icons, because Android always fills the shape behind an adaptive one. Some launchers (Google's) still add a circle of their own.
- **Quoted messages** (`QuoteCard`): inside the bubble, with a stripe in the color of who wrote it and a small copy of a photo. `BubbleColumn` lets the card be as wide as the bubble and also widen it. A jump ends with `pointOut`.
- **Group messages separately** (`SendWay.EACH`, `AppSettings.splitsGroups`): `MessageRepository.sendSeparately` puts one message into everyone's own chat. The group keeps the original with the status `SENT_EACH`, still with a `tmp_` id, because Google never knows it.
- **Color Each Contact** (`ContactColors.kt`, `photoColor`): worked out from the photo or the name, kept in `contact_colors`, looked at again only when that changes. `contactColor` gives the user's own choice first.
- **Suggest Replies** (`ReplyChips`, `suggestReplies`): ML Kit on the phone, English only, only for a fresh incoming message that isn't a code. A tap writes, never sends.
- **Emoji styles** (`Typefaces`): another emoji font as fallback behind the letters. Fonts in `assets/emoji`: Noto Emoji (OFL 1.1), Twemoji by Twitter/Mozilla (CC BY 4.0). The APK has to stay under 30 MiB to be sent in chat, so the code in it is compressed too.
- Fixed: with frosted bars, messages showed through the reply strip below the list.

## Home computer backup (0.38)

The program for the PC and how both sides work together: `../pc/README.md`. Settings > Backup > Home Computer connects,
backs up now and restores. `ComputerBackupJob` does it once a day on Wi-Fi (not only while charging: those two rarely came together), and "now" as a
user-initiated transfer, which Android lets run with the app closed. Since 0.39 a dropped connection is tried again. The key (`home_computer`) is in
`ONLY_HERE`, so it never gets into a backup. The user is told when the computer wasn't reached for three days.

## Fading bars (0.43)
- `BarDrawable` draws every bar: `barTones` picks two tones around the user's color, and it all melts into the screen color. Where the bar's text wouldn't
  be readable on that color, the fade waits until below the text. `fadingBarCss` is the same for the computer: change both together.
- `BarSpan` lets views below the bar (tall title, name row) share one fade with it, also while scrolling: `joinBar`. Off switch: Customize Look.

## Layered tiles (0.44)
- `tileLayers(background)` gives the tile, raised and edge colors for any screen color. `Palette.tiles` holds them, null when switched off, and `surface` is then the raised one.
- `ui/Tiles.kt` draws them: `listRowBackground` and `placeInList` for lists, `groupTile` for a section in `SettingsPage`. Menus and dialogs use `panelBackground`.
- The computer gets `tile`, `surface` and `line` from `ComputerLook` and sets the class `tiles`.

## Source control
On GitHub, public, as is and without support (see `../README.md`). `.gitignore` keeps `test.keystore`, `session.json`, databases and APKs out.
Keep names, numbers and anything else about the user out of code, docs and commit messages.
