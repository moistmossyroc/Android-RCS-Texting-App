package app.rcstext.notify

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.Bundle
import androidx.core.app.NotificationCompat
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import app.rcstext.R
import app.rcstext.app
import app.rcstext.model.Conversation
import app.rcstext.model.Message
import app.rcstext.model.Reminder
import app.rcstext.ui.AlertButton
import app.rcstext.ui.BackupActivity
import app.rcstext.ui.ChatListActivity
import app.rcstext.ui.QuickReply
import app.rcstext.ui.QuickReplyActivity
import app.rcstext.utils.BridgeProblem
import app.rcstext.ui.NewChatActivity
import app.rcstext.ui.ThreadActivity
import app.rcstext.ui.UnknownAlerts
import app.rcstext.ui.mapUri
import app.rcstext.utils.EventLog
import app.rcstext.utils.TextDetail
import app.rcstext.utils.Vibration
import app.rcstext.utils.findCode
import app.rcstext.utils.findDetails

/** Our own message notifications. Google's notification and the bridge both report each message; it is shown once. */
class MessageNotifier(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val shownKeys = LinkedHashSet<String>()
    private val recentTexts = HashMap<String, Long>() // memory only

    init {
        // Up to 0.21 the channel had no '#' in its id, and no vibration.
        if (channelOf(CHANNEL)?.id?.contains('#') != true) applyAlertSettings(null)
        showQuickCompose()
        manager.createNotificationChannels(listOf(
            NotificationChannel(SILENT_CHANNEL, "Silent", NotificationManager.IMPORTANCE_LOW),
            NotificationChannel(COMPUTER_CHANNEL, "Home computer", NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) },
        ))
    }

    /** False when this is only Google updating a notification we already handled. */
    @Synchronized fun isNewFromGoogle(title: String, text: String, sentAt: Long): Boolean {
        if (!rememberKey("$title\n$text\n$sentAt")) return false
        recentTexts[text.trim()] = SystemClock.elapsedRealtime()
        return true
    }

    @Synchronized fun showFromBridge(title: String, message: Message, conversation: Conversation?) {
        if (message.isEmptyIncoming || !rememberKey(message.id)) return
        val now = SystemClock.elapsedRealtime()
        recentTexts.values.removeAll { now - it > DUPLICATE_WINDOW_MS }
        if (message.previewText.trim() in recentTexts) return
        EventLog.add("NOTE: Google Messages posted no notification for that message")
        show(title, message.senderName.takeIf { it.isNotEmpty() && conversation?.isGroup != false } ?: title, message.previewText, message.sentAt, conversation)
    }

    @Synchronized fun wasTextShown(text: String): Boolean = text.trim() in recentTexts
    @Synchronized fun wasShown(messageId: String): Boolean = messageId in shownKeys

    /** A message whose text Android hid from us, found in Google Messages or on the phone. False when it was shown before. */
    @Synchronized fun showHidden(message: Message, chat: Conversation?): Boolean {
        if (!rememberKey(message.id)) return false
        recentTexts[message.previewText.trim()] = SystemClock.elapsedRealtime() // it can come again under another id
        val title = chat?.name.orEmpty().ifEmpty { message.senderName }
        show(title, message.senderName.takeIf { it.isNotEmpty() && chat?.isGroup != false } ?: title, message.previewText, message.sentAt, chat?.takeIf { !it.isImported || context.app.repository.canUsePhone })
        return true
    }

    /** Always loud: a message was held, or left from the wrong number. */
    fun showSimProblem(conversationId: String, title: String, text: String) {
        val id = notificationId("sim:$conversationId")
        manager.notify(id, Notification.Builder(context, channelFor(null)).setSmallIcon(R.drawable.ic_message).setContentTitle(title).setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text)).setContentIntent(openIntent(conversationId, id)).setAutoCancel(true).build())
    }

    fun showRcsWaiting(conversationId: String) = showNotSent(conversationId, "RCS is down, so this waits. Tap to send it as SMS instead.", "Message waiting for RCS")

    fun showNotSent(conversationId: String, text: String, title: String = "Message not sent") = showSimProblem(conversationId, title, text)

    /** Asks, and never decides: the RCS message may still arrive too. */
    fun showUndelivered(message: Message, canSendSms: Boolean) {
        val id = notificationId("slow:${message.conversationId}")
        val text = "Not delivered yet. Their phone may be off or have no internet. If you also send it as SMS, they may get it twice."
        val send = Intent(context, QuickReplyReceiver::class.java).setAction(QuickReplyReceiver.SEND_AS_SMS)
            .putExtra(QuickReplyReceiver.EXTRA_MESSAGE, message.id).putExtra(QuickReplyReceiver.EXTRA_NOTIFICATION, id)
        val pending = PendingIntent.getBroadcast(context, id, send, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val alert = Notification.Builder(context, channelFor(null)).setSmallIcon(R.drawable.ic_message).setContentTitle("RCS message still on its way").setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text)).setContentIntent(openIntent(message.conversationId, id, message)).setAutoCancel(true)
        if (canSendSms) alert.addAction(Notification.Action.Builder(null, "Send as SMS", pending).build())
        manager.notify(id, alert.build())
    }

    fun showReminder(reminder: Reminder) {
        val settings = context.app.settings
        val message = reminder.message
        val id = notificationId("reminder:${message.id}")
        val isPrivate = context.app.repository.isPrivate(message.conversationId)
        val text = if (settings.showTextInAlerts && !isPrivate) message.previewText else "Tap to see the message"
        manager.notify(id, Notification.Builder(context, channelFor(null)).setSmallIcon(R.drawable.ic_message).setColor(settings.accentColor)
            .setContentTitle(if (settings.showContactInAlerts && !isPrivate && reminder.chatName.isNotEmpty()) "${reminder.title}: ${reminder.chatName}" else reminder.title).setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text)).setCategory(Notification.CATEGORY_REMINDER).setContentIntent(openIntent(message.conversationId, id, message)).setAutoCancel(true).build())
    }

    fun hideBackupProblem() = manager.cancel(BACKUP_ID)
    fun computerProgress(done: Int, total: Int): Notification = Notification.Builder(context, SILENT_CHANNEL).setSmallIcon(R.drawable.ic_sync)
        .setContentTitle("Backing up to your computer").setContentText(if (total == 0) "Connecting" else "%,d of %,d files".format(done, total))
        .setProgress(total, done, total == 0).setOngoing(true).setOnlyAlertOnce(true)
        .setContentIntent(PendingIntent.getActivity(context, BACKUP_ID, Intent(context, BackupActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)).build()
    /** Android wants one for as long as the line is open. */
    fun computerLine(isConnected: Boolean): Notification = Notification.Builder(context, COMPUTER_CHANNEL).setSmallIcon(if (isConnected) R.drawable.ic_sync else R.drawable.ic_sync_off)
        .setContentTitle(if (isConnected) "Connected to your computer" else "Waiting for your computer").setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
        .setContentIntent(PendingIntent.getActivity(context, BACKUP_ID, Intent(context, BackupActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)).build()
    fun showComputerProblem(text: String) = showBackupProblem("Home computer backup didn't work", text)
    fun showBackupProblem(title: String = "Daily backup didn't work", text: String = "Check that the folder is still there and has room.") {
        val open = PendingIntent.getActivity(context, BACKUP_ID, Intent(context, BackupActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        manager.notify(BACKUP_ID, Notification.Builder(context, SILENT_CHANNEL).setSmallIcon(R.drawable.ic_sync_off).setContentTitle(title)
            .setContentText(text).setContentIntent(open).setAutoCancel(true).build())
    }

    val bubbles = ChatBubbles(context)

    private var floated = "" // a chat that is on its way into a bubble
    private var floatedAt = 0L

    /** The user asked for this chat to float. */
    fun float(chat: Conversation) {
        floated = chat.id
        floatedAt = SystemClock.elapsedRealtime()
        val name = chat.name.ifEmpty { "Unknown" }
        val style = Notification.MessagingStyle(Person.Builder().setName("Me").build()).addMessage(chat.preview.ifEmpty { "Open chat" }, chat.lastMessageAt, Person.Builder().setName(name).build())
        val alert = Notification.Builder(context, SILENT_CHANNEL).setSmallIcon(context.app.settings.alertIcon.drawable).setStyle(style)
            .setCategory(Notification.CATEGORY_MESSAGE).setContentIntent(openIntent(chat.id, notificationId(chat.id))).setAutoCancel(true)
        bubbles.addTo(alert, chat, isOpen = true)
        manager.notify(notificationId(chat.id), alert.build())
    }

    /** Quick reply is only offered when we know exactly which chat it belongs to. */
    fun show(title: String, sender: String, text: String, sentAt: Long, conversation: Conversation?, isPrivate: Boolean = false) {
        // Asked by id: not every way to find a chat brings its options along.
        if (isPrivate || conversation != null && context.app.repository.isPrivate(conversation.id)) return showLocked(conversation?.id, title, sentAt)
        val settings = context.app.settings
        val isUnknown = conversation != null && !conversation.isGroup && context.app.contacts.isUnknown(conversation.addressKey)
        val unknownAlerts = if (isUnknown) settings.unknownAlerts else UnknownAlerts.NORMAL
        if (unknownAlerts == UnknownAlerts.NONE) return
        val conversationId = conversation?.id
        val isLoud = unknownAlerts == UnknownAlerts.NORMAL && !isQuiet(conversationId)
        val notificationId = notificationId(conversationId ?: title)
        val contact = conversation?.takeIf { !it.isGroup }?.let { context.app.contacts.find(it.addressKey) }
        val showContact = settings.showContactInAlerts
        val sentBy = contact ?: conversation?.addresses?.mapNotNull(context.app.contacts::find)?.singleOrNull { it.name.equals(sender.trim(), ignoreCase = true) }
        val picture = sentBy?.takeIf { showContact }?.let(context.app.avatars::iconFor)
        val shownSender = if (showContact) sender.ifEmpty { "Unknown" } else "New message"
        val shownText = if (settings.showTextInAlerts) text else "New message"
        val style = Notification.MessagingStyle(Person.Builder().setName("Me").build())
            .addMessage(shownText, sentAt, Person.Builder().setName(shownSender).setIcon(picture).build())
        if (sender != title && showContact) style.setConversationTitle(title).setGroupConversation(true)
        val notification = Notification.Builder(context, if (isLoud) loudChannel(conversationId) else SILENT_CHANNEL)
            .setSmallIcon(settings.alertIcon.drawable)
            .setColor(settings.accentColor)
            .setStyle(style)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(if (conversationId != null && settings.quickReply == QuickReply.ON_TAP) popupIntent(conversationId, notificationId, text) else openIntent(conversationId, notificationId))
        // A bubble shows who it is, so not when alerts mustn't.
        if (settings.chatBubbles && showContact && conversation != null && !conversation.isNotes) bubbles.addTo(notification, conversation)
        // Android shows three buttons at most, so this one takes the place of the last.
        val detail = detailAction(text, notificationId)
        detail?.let(notification::addAction)
        settings.alertButtons.distinct().mapNotNull { button ->
            when (button) {
                AlertButton.NONE -> null
                AlertButton.REPLY -> conversationId?.let { replyAction(it, notificationId) }
                AlertButton.READ -> conversationId?.let { readAction(it, notificationId) }
                AlertButton.CALL -> (contact?.address ?: conversation?.addressKey?.takeIf { !conversation.isGroup })?.let { callAction(it, notificationId) }
                AlertButton.POPUP -> conversationId?.let { Notification.Action.Builder(null, "Popup", popupIntent(it, notificationId, text)).build() }
            }
        }.take(if (detail == null) MAX_BUTTONS else MAX_BUTTONS - 1).forEach(notification::addAction)
        conversationId?.let { notification.addExtras(carExtras(it, notificationId)) }
        post(notificationId, notification, isLoud, isUrgent(conversationId))
        EventLog.add("our notification posted")
        if (settings.quickReply == QuickReply.BY_ITSELF && conversationId != null && isLoud) popUp(conversationId, text)
    }

    /** Says nothing about who or what. Its buttons would work without unlocking, so it has none. */
    private fun showLocked(conversationId: String?, title: String, sentAt: Long) {
        val id = notificationId(conversationId ?: title)
        val isLoud = !isQuiet(conversationId)
        post(id, Notification.Builder(context, if (!isLoud) SILENT_CHANNEL else if (isUrgent(conversationId)) urgentChannel() else channelFor(null)).setSmallIcon(R.drawable.ic_lock).setColor(context.app.settings.accentColor)
            .setContentTitle("Locked chat").setContentText("New message").setWhen(sentAt).setShowWhen(true).setCategory(Notification.CATEGORY_MESSAGE)
            .setContentIntent(openIntent(conversationId, id)).setAutoCancel(true), isLoud, isUrgent(conversationId))
        EventLog.add("our notification posted, for a locked chat")
    }

    private fun isUrgent(conversationId: String?): Boolean = conversationId != null && context.app.settings.isUrgent(conversationId)

    /** During the user's quiet hours alerts still come, without a sound. */
    private fun isQuiet(conversationId: String?): Boolean = context.app.settings.isQuietNow() && !isUrgent(conversationId)

    private fun loudChannel(conversationId: String?): String = if (isUrgent(conversationId)) urgentChannel() else channelFor(conversationId)

    val canPassDoNotDisturb: Boolean get() = manager.isNotificationPolicyAccessGranted

    /**
     * Plays as an alarm, so a silent phone rings too. Getting through Do Not Disturb takes a permission, and Android only
     * looks at that when the channel is made. So there is one for each case.
     */
    private fun urgentChannel(): String {
        val canPass = canPassDoNotDisturb
        val key = if (canPass) URGENT_ALWAYS else URGENT
        channelOf(key)?.let { return it.id }
        val old = channelOf(if (canPass) URGENT else URGENT_ALWAYS)
        val alarm = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        val sound = old?.sound?.takeIf(::canPlay) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val channel = NotificationChannel("$key#${System.currentTimeMillis()}", "Emergency contacts", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(sound, alarm)
            enableVibration(true)
            vibrationPattern = URGENT_VIBRATION
            setBypassDnd(canPass)
        }
        manager.createNotificationChannel(channel)
        old?.let { manager.deleteNotificationChannel(it.id) }
        return channel.id
    }

    private fun post(id: Int, alert: Notification.Builder, isLoud: Boolean, isUrgent: Boolean) {
        val settings = context.app.settings
        val postedAt = System.currentTimeMillis()
        manager.notify(id, alert.addExtras(Bundle().apply { putLong(AlertRepeatReceiver.EXTRA_POSTED, postedAt) }).build())
        if (!isLoud) return
        if (settings.alertRepeats > 0) AlertRepeatReceiver.schedule(context, id, postedAt, settings.alertRepeats)
        if (settings.wakesScreen || isUrgent) wakeScreen(isUrgent)
    }

    /** The only way without covering the lock screen. Android marks it as old but has nothing in its place. */
    @Suppress("DEPRECATION")
    private fun wakeScreen(isUrgent: Boolean) {
        val power = context.getSystemService(PowerManager::class.java)
        val isAllowed = isUrgent || manager.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL // not during Do Not Disturb
        if (!power.isInteractive && isAllowed) power.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "rcstext:alert").acquire(SCREEN_ON_MS)
    }

    /** Android's own settings screen for this chat's sound, vibration and pop-up. The chat gets its own channel for it. */
    fun settingsIntent(conversation: Conversation?): Intent {
        val isUrgent = isUrgent(conversation?.id)
        if (!isUrgent && conversation != null && channelOf(CHAT_CHANNEL + conversation.id) == null) applyAlertSettings(conversation)
        val channel = loudChannel(conversation?.id)
        return Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName).putExtra(Settings.EXTRA_CHANNEL_ID, channel)
    }

    /** A quiet line in the notification drawer that starts a new message. */
    fun showQuickCompose() {
        if (!context.app.settings.quickCompose) return manager.cancel(QUICK_COMPOSE_ID)
        manager.createNotificationChannel(NotificationChannel(QUICK_COMPOSE, "Quick Compose", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        val target = Intent(context, NewChatActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val open = PendingIntent.getActivity(context, QUICK_COMPOSE_ID, target, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        manager.notify(QUICK_COMPOSE_ID, Notification.Builder(context, QUICK_COMPOSE).setSmallIcon(R.drawable.ic_message)
            .setContentTitle("New message").setContentText("Tap to write").setContentIntent(open).setOngoing(true).setShowWhen(false).build())
    }

    /** Puts the chosen vibration and badge to work, for one chat or for all. */
    fun applyAlertSettings(conversation: Conversation?) {
        val settings = context.app.settings
        if (conversation != null) {
            return replaceChannel(CHAT_CHANNEL + conversation.id, conversation.name, settings.chatVibration(conversation.id) ?: settings.vibration)
        }
        replaceChannel(CHANNEL, "Messages", settings.vibration)
        manager.notificationChannels.filter { it.id.startsWith(CHAT_CHANNEL) }.forEach { channel ->
            val key = channel.id.substringBefore('#')
            replaceChannel(key, channel.name.toString(), settings.chatVibration(key.removePrefix(CHAT_CHANNEL)) ?: settings.vibration)
        }
    }

    /**
     * Android never lets an app change a channel's vibration, and brings old settings back when an id is used again.
     * So a new channel takes over, with the sound and pop-up the user chose. Ids are "key#time".
     */
    private fun replaceChannel(key: String, name: String, vibration: Vibration) {
        val old = channelOf(key)
        val source = old ?: channelOf(CHANNEL)
        val channel = NotificationChannel("$key#${System.currentTimeMillis()}", name.ifEmpty { "Unknown" }, source?.importance ?: NotificationManager.IMPORTANCE_HIGH)
        if (source != null) {
            if (canPlay(source.sound)) channel.setSound(source.sound, source.audioAttributes)
            channel.enableLights(source.shouldShowLights())
            channel.lightColor = source.lightColor
            channel.lockscreenVisibility = source.lockscreenVisibility
        }
        channel.setShowBadge(context.app.settings.showBadge)
        if (vibration.isPattern) channel.vibrationPattern = vibration.timings.orEmpty().toLongArray()
        channel.enableVibration(vibration != Vibration.NONE)
        manager.createNotificationChannel(channel)
        old?.let { manager.deleteNotificationChannel(it.id) }
    }

    /** Posting with a sound this app may not read would fail. Null is a chosen silence. */
    private fun canPlay(sound: Uri?): Boolean = sound == null || runCatching {
        context.contentResolver.openAssetFileDescriptor(sound, "r")?.use { true } ?: false
    }.getOrDefault(false)

    private fun channelOf(key: String): NotificationChannel? = manager.notificationChannels.firstOrNull { it.id.substringBefore('#') == key }

    private fun channelFor(conversationId: String?): String =
        (conversationId?.let { channelOf(CHAT_CHANNEL + it) } ?: channelOf(CHANNEL))?.id ?: CHANNEL

    fun dismiss(conversation: Conversation, evenIfFloating: Boolean = false) {
        // Taking the alert away would take the bubble with it, and the full-size chat is still open for a moment.
        if (!evenIfFloating && conversation.id == floated && SystemClock.elapsedRealtime() - floatedAt < FLOATS_AFTER_MS) return
        manager.cancel(notificationId(conversation.id))
        manager.cancel(notificationId(conversation.name))
    }

    private fun rememberKey(key: String): Boolean {
        if (!shownKeys.add(key)) return false
        if (shownKeys.size > MAX_KEYS) shownKeys.remove(shownKeys.first())
        return true
    }

    private fun popupIntent(conversationId: String, requestCode: Int, text: String): PendingIntent = PendingIntent.getActivity(
        context, requestCode, QuickReplyActivity.intent(context, conversationId, text), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /** Only over an unlocked, lit screen, and not over this app itself. Android allows it with "Appear on top". */
    private fun popUp(conversationId: String, text: String) {
        val isInUse = context.getSystemService(PowerManager::class.java).isInteractive && !context.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        if (!isInUse || context.app.repository.hasVisibleScreen || !Settings.canDrawOverlays(context)) return
        runCatching { context.startActivity(QuickReplyActivity.intent(context, conversationId, text)) }.onFailure { EventLog.addError("opening the popup", it) }
    }

    private fun callAction(address: String, notificationId: Int): Notification.Action? {
        if (address.isEmpty() || '@' in address) return null
        val dial = Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", address, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pending = PendingIntent.getActivity(context, notificationId, dial, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Action.Builder(null, "Call", pending).build()
    }

    /** Loud, and it can't be swiped away by accident. The same problem rings again after half a day at the earliest. */
    fun showBridgeProblem(problem: BridgeProblem?) {
        if (problem == null) return manager.cancel(PROBLEM_ID)
        manager.createNotificationChannel(NotificationChannel(PROBLEM_CHANNEL, "RCS connection problems", NotificationManager.IMPORTANCE_HIGH))
        val stored = context.getSharedPreferences("bridge_reports", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val isRepeat = now - stored.getLong(problem.name, 0) < SAME_PROBLEM_MS
        if (!isRepeat) stored.edit().putLong(problem.name, now).apply()
        manager.notify(PROBLEM_ID, Notification.Builder(context, if (isRepeat) SILENT_CHANNEL else PROBLEM_CHANNEL).setSmallIcon(R.drawable.ic_sync_off).setColor(0xFFD32F2F.toInt())
            .setContentTitle(problem.title).setContentText(problem.advice).setStyle(Notification.BigTextStyle().bigText(problem.advice))
            .setContentIntent(openIntent(null, PROBLEM_ID)).setOngoing(true).build())
    }

    private fun openIntent(conversationId: String?, requestCode: Int, message: Message? = null): PendingIntent {
        val target = if (conversationId == null) Intent(context, ChatListActivity::class.java)
        else ThreadActivity.intent(context, conversationId, message)
        return PendingIntent.getActivity(
            context, requestCode, target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /** Android Auto needs both of these on every alert, also when the user chose other buttons. The phone doesn't show them. */
    private fun carExtras(conversationId: String, notificationId: Int): Bundle {
        val reply = NotificationCompat.Action.Builder(0, "Reply", replyIntent(conversationId, notificationId))
            .addRemoteInput(androidx.core.app.RemoteInput.Builder(QuickReplyReceiver.REPLY_TEXT).setLabel("Reply").build())
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY).setShowsUserInterface(false).build()
        val read = NotificationCompat.Action.Builder(0, "Mark as read", readIntent(conversationId, notificationId))
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ).setShowsUserInterface(false).build()
        val carrier = NotificationCompat.Builder(context, SILENT_CHANNEL).setSmallIcon(R.drawable.ic_message).addInvisibleAction(reply).addInvisibleAction(read).build()
        return Bundle().apply { putBundle(CAR_EXTRAS, carrier.extras.getBundle(CAR_EXTRAS)) }
    }

    private fun replyIntent(conversationId: String, notificationId: Int): PendingIntent {
        val intent = Intent(context, QuickReplyReceiver::class.java)
            .putExtra(QuickReplyReceiver.EXTRA_CONVERSATION, conversationId)
            .putExtra(QuickReplyReceiver.EXTRA_NOTIFICATION, notificationId)
        // Mutable because Android fills in the typed reply.
        return PendingIntent.getBroadcast(context, notificationId, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
    }

    private fun replyAction(conversationId: String, notificationId: Int): Notification.Action =
        Notification.Action.Builder(null, "Reply", replyIntent(conversationId, notificationId)).setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
            .addRemoteInput(RemoteInput.Builder(QuickReplyReceiver.REPLY_TEXT).setLabel("Reply").build())
            .setAllowGeneratedReplies(false)
            .build()

    /** Copies a one-time code or a phone number, or opens an address in the maps app. Null when the message has none. */
    private fun detailAction(text: String, notificationId: Int): Notification.Action? {
        val code = findCode(text)
        val detail = findDetails(text).firstOrNull()
        if (code == null && detail?.kind == TextDetail.Kind.ADDRESS) {
            val open = Intent(Intent.ACTION_VIEW, mapUri(detail.text)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val pending = PendingIntent.getActivity(context, notificationId, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            return Notification.Action.Builder(null, "Open in Maps", pending).build()
        }
        val copied = code ?: detail?.text ?: return null
        val intent = Intent(context, QuickReplyReceiver::class.java).setAction(QuickReplyReceiver.COPY)
            .putExtra(QuickReplyReceiver.EXTRA_TEXT, copied).putExtra(QuickReplyReceiver.EXTRA_SECRET, code != null)
        val pending = PendingIntent.getBroadcast(context, notificationId, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        // The button must not give away what the alert itself hides.
        val name = if (code == null) "Copy number" else if (context.app.settings.showTextInAlerts) "Copy $code" else "Copy code"
        return Notification.Action.Builder(null, name, pending).build()
    }

    private fun readIntent(conversationId: String, notificationId: Int): PendingIntent {
        val intent = Intent(context, QuickReplyReceiver::class.java).setAction(QuickReplyReceiver.MARK_READ)
            .putExtra(QuickReplyReceiver.EXTRA_CONVERSATION, conversationId)
            .putExtra(QuickReplyReceiver.EXTRA_NOTIFICATION, notificationId)
        return PendingIntent.getBroadcast(context, notificationId, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun readAction(conversationId: String, notificationId: Int): Notification.Action =
        Notification.Action.Builder(null, "Mark as read", readIntent(conversationId, notificationId)).setSemanticAction(Notification.Action.SEMANTIC_ACTION_MARK_AS_READ).build()

    private fun notificationId(key: String) = key.hashCode()

    private companion object {
        const val CAR_EXTRAS = "android.car.EXTENSIONS"
        const val CHANNEL = "messages"
        const val CHAT_CHANNEL = "chat_"
        const val SILENT_CHANNEL = "unknown_silent"
        const val COMPUTER_CHANNEL = "home_computer"
        const val URGENT = "urgent"
        const val URGENT_ALWAYS = "urgent_always"
        val URGENT_VIBRATION = longArrayOf(0, 500, 200, 500, 200, 800)
        const val DUPLICATE_WINDOW_MS = 120_000L
        const val MAX_KEYS = 300
        const val FLOATS_AFTER_MS = 5_000L
        const val SCREEN_ON_MS = 5_000L
        const val MAX_BUTTONS = 3
        const val PROBLEM_CHANNEL = "bridge_problem"
        const val PROBLEM_ID = 2
        const val BACKUP_ID = 3
        const val SAME_PROBLEM_MS = 12 * 3_600_000L
        const val QUICK_COMPOSE = "quick_compose"
        const val QUICK_COMPOSE_ID = 1
    }
}
