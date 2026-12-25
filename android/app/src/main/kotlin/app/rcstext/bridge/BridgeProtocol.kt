package app.rcstext.bridge

import app.rcstext.model.Attachment
import app.rcstext.model.ConnectionState
import app.rcstext.model.Conversation
import app.rcstext.model.DeliveryStatus
import app.rcstext.model.GoogleRcsSettings
import app.rcstext.model.GoogleSim
import app.rcstext.model.Message
import app.rcstext.model.Reaction
import app.rcstext.utils.addressKey
import org.json.JSONArray
import org.json.JSONObject

/** Where the next, older page of a chat starts. */
data class PageCursor(val messageId: String, val timestamp: Long)

/** Why a page was asked for. The bridge sends [tag] back with it. */
enum class PageKind(val tag: String, val size: Int) {
    LATEST("latest", 50), OLDER("older", 50), CATCH_UP("catch_up", 50), HISTORY("history", 100);

    companion object { fun fromTag(tag: String): PageKind = entries.firstOrNull { it.tag == tag } ?: LATEST }
}

sealed interface BridgeEvent {
    data class Log(val text: String) : BridgeEvent
    data class State(val state: ConnectionState, val error: String) : BridgeEvent
    data class DnsLookup(val requestId: String, val host: String) : BridgeEvent
    data class PairingCode(val pngBase64: String, val pageUrl: String) : BridgeEvent
    /** Google Messages shows several emojis and this is the right one. */
    data class PairingEmoji(val emoji: String) : BridgeEvent
    data class Conversations(val conversations: List<Conversation>) : BridgeEvent
    data class ConversationsPage(val conversations: List<Conversation>) : BridgeEvent
    data class ConversationListEnded(val isComplete: Boolean) : BridgeEvent
    data class ConversationUpdated(val conversation: Conversation) : BridgeEvent
    data class Messages(
        val conversationId: String, val messages: List<Message>, val kind: PageKind, val next: PageCursor?,
    ) : BridgeEvent
    data class MessagesFailed(val conversationId: String, val kind: PageKind) : BridgeEvent
    data class MediaResult(val requestId: String, val succeeded: Boolean, val size: Long, val mimeType: String) : BridgeEvent
    data class MessageReceived(val message: Message, val isOld: Boolean, val conversationName: String) : BridgeEvent
    data class SendResult(val localId: String, val error: String?, val isSimMissing: Boolean) : BridgeEvent
    data class Sims(val sims: List<GoogleSim>) : BridgeEvent
    /** [conversation] is null when Google Messages could not start it. */
    data class ChatStarted(val requestId: String, val conversation: Conversation?) : BridgeEvent
    data class Typing(val conversationId: String, val isTyping: Boolean) : BridgeEvent
    data class RcsSettings(val settings: GoogleRcsSettings) : BridgeEvent
    data class ReactionResult(val isAccepted: Boolean) : BridgeEvent
    data object Ignored : BridgeEvent
}

/** The JSON lines spoken by rcsapp/bridge/main.go. Pure functions only. */
object BridgeProtocol {
    /** "a=1; b=2=3" -> {a: 1, b: 2=3} */
    fun parseCookies(header: String): Map<String, String> = header.split(';').mapNotNull { pair ->
        val name = pair.substringBefore('=').trim()
        if ('=' !in pair || name.isEmpty()) null else name to pair.substringAfter('=').trim()
    }.toMap()

    fun parse(line: String): BridgeEvent {
        val json = JSONObject(line)
        return when (json.optString("ev")) {
            "log" -> BridgeEvent.Log(json.optString("msg"))
            "state" -> BridgeEvent.State(ConnectionState.fromWire(json.optString("state")), json.optString("error"))
            "dns" -> BridgeEvent.DnsLookup(json.optString("id"), json.optString("host"))
            "qr" -> BridgeEvent.PairingCode(json.optString("png"), json.optString("page"))
            "emoji" -> BridgeEvent.PairingEmoji(json.optString("emoji"))
            "convs" -> BridgeEvent.Conversations(json.getJSONArray("list").objects().map(::conversation))
            "convs_page" -> BridgeEvent.ConversationsPage(json.getJSONArray("list").objects().map(::conversation))
            "convs_done" -> BridgeEvent.ConversationListEnded(json.optBoolean("ok"))
            "conv" -> BridgeEvent.ConversationUpdated(conversation(json.getJSONObject("conv")))
            "msgs" -> BridgeEvent.Messages(
                json.optString("conv"), json.getJSONArray("list").objects().map(::message), PageKind.fromTag(json.optString("tag")),
                json.optString("next_id").takeIf { it.isNotEmpty() }?.let { PageCursor(it, json.optLong("next_ts")) },
            )
            "msgs_failed" -> BridgeEvent.MessagesFailed(json.optString("conv"), PageKind.fromTag(json.optString("tag")))
            "media" -> BridgeEvent.MediaResult(
                json.optString("id"), json.optBoolean("ok"), json.optLong("size"), json.optString("mime"),
            )
            "msg" -> BridgeEvent.MessageReceived(message(json), json.optBoolean("old"), json.optString("name"))
            "newconv" -> BridgeEvent.ChatStarted(json.optString("id"), json.optJSONObject("conv")?.let(::conversation))
            "sent" -> BridgeEvent.SendResult(
                json.optString("id"),
                if (json.optBoolean("ok")) null else json.optString("error", "unknown error"),
                json.optBoolean("no_sim"),
            )
            "sims" -> BridgeEvent.Sims(json.getJSONArray("list").objects().map { GoogleSim(it.optString("id"), it.optInt("number"), it.optString("name"), it.optString("phone"), it.optBoolean("rcs")) })
            "typing" -> BridgeEvent.Typing(json.optString("conv"), json.optBoolean("on"))
            "rcs_settings" -> BridgeEvent.RcsSettings(GoogleRcsSettings(json.optBoolean("receipts"), json.optBoolean("typing")))
            "reacted" -> BridgeEvent.ReactionResult(json.optBoolean("ok"))
            else -> BridgeEvent.Ignored
        }
    }

    fun connect(): String = command("connect", "sync" to true)
    fun pair(wifiAddress: String): String = command("pair", "lan_ip" to wifiAddress)
    /** Contains Google sign-in secrets. Never log the result. */
    fun pairWithGoogle(cookies: Map<String, String>, token: String): String =
        command("pair_google", "cookies" to JSONObject(cookies), "token" to token)
    fun unpair(): String = command("unpair")
    fun loadAllConversations(): String = command("allconvs")
    /** The newest page, or the one before [cursor]. */
    fun loadMessages(conversationId: String, kind: PageKind = PageKind.LATEST, cursor: PageCursor? = null): String = command(
        "msgs", "conv" to conversationId, "tag" to kind.tag, "count" to kind.size,
        "cursor_id" to cursor?.messageId.orEmpty(), "cursor_ts" to (cursor?.timestamp ?: 0L),
    )
    /** Contains the key to the file. Never log the result. */
    fun saveMedia(requestId: String, mediaId: String, key: String, path: String): String =
        command("media", "id" to requestId, "media_id" to mediaId, "key" to key, "path" to path)
    fun markRead(conversationId: String, newestMessageId: String): String =
        command("read", "conv" to conversationId, "id" to newestMessageId)
    /** With a [googleSimId] it leaves from that SIM or not at all. */
    fun send(
        localId: String, conversationId: String, text: String, file: Attachment?, filePath: String, googleSimId: String, isOnlyRcs: Boolean = false, replyToId: String = "",
    ): String = command(
        "send", "force_rcs" to isOnlyRcs, "id" to localId, "conv" to conversationId, "text" to text, "sim" to googleSimId,
        "path" to filePath, "mime" to file?.mimeType.orEmpty(), "name" to file?.name.orEmpty(), "reply_to" to replyToId,
    )
    fun typing(conversationId: String, isTyping: Boolean, googleSimId: String): String =
        command("typing", "conv" to conversationId, "on" to isTyping, "sim" to googleSimId)
    /** [action] is add, switch or remove. */
    fun react(conversationId: String, messageId: String, emoji: String, action: String): String =
        command("react", "conv" to conversationId, "id" to messageId, "text" to emoji, "action" to action)
    fun startChat(requestId: String, numbers: List<String>): String = command("newconv", "id" to requestId, "numbers" to JSONArray(numbers))
    fun dnsAnswer(requestId: String, addresses: List<String>): String =
        command("dns", "id" to requestId, "ips" to JSONArray(addresses))

    private fun command(operation: String, vararg fields: Pair<String, Any>): String =
        JSONObject().put("op", operation).apply { fields.forEach { (key, value) -> put(key, value) } }.toString()

    private fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }

    private fun conversation(json: JSONObject) = Conversation(
        id = json.getString("id"),
        name = json.optString("name"),
        isGroup = json.optBoolean("group"),
        isRcs = json.optBoolean("rcs"),
        isUnread = json.optBoolean("unread"),
        isReadOnly = json.optBoolean("readonly"),
        lastMessageAt = json.optLong("ts"),
        googleSimId = json.optString("sim"),
        preview = json.optString("preview"),
        addressKey = addressKey(json.optJSONArray("numbers")?.let { list -> List(list.length()) { list.getString(it) } }.orEmpty()),
    )

    private fun message(json: JSONObject) = Message(
        id = json.getString("id"),
        conversationId = json.optString("conv"),
        sentAt = json.optLong("ts"),
        text = json.optString("text"),
        senderName = json.optString("sender"),
        isIncoming = json.optBoolean("in"),
        isSystem = json.optBoolean("system"),
        isRcs = json.optString("kind") == "rcs",
        status = DeliveryStatus.fromGoogle(json.optString("status")),
        localId = json.optString("tmp"),
        attachments = json.optJSONArray("files")?.objects().orEmpty().mapIndexed { position, file ->
            Attachment(
                messageId = json.getString("id"), position = position, mimeType = file.optString("mime"),
                name = file.optString("name"), size = file.optLong("size"), key = if (file.isNull("key")) "" else file.getString("key"),
                source = (if (file.optBoolean("preview")) Attachment.GOOGLE_PREVIEW else Attachment.GOOGLE) + file.optString("id"),
            )
        },
        reactions = json.optJSONArray("reactions")?.objects().orEmpty().map {
            Reaction(it.optString("emoji"), it.optInt("count", 1), it.optBoolean("mine"))
        },
        googleSimId = json.optString("sim"),
        replyToId = json.optString("reply_to"),
        isDeletedByGoogle = json.optBoolean("deleted"),
        isDownloading = json.optString("status").let { it.startsWith("INCOMING") && "AUTO_DOWNLOAD" in it },
    )
}
