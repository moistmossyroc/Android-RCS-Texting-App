package app.rcstext.utils

import app.rcstext.model.Attachment
import app.rcstext.model.DeliveryStatus
import app.rcstext.model.Message
import kotlin.math.abs

/** BLOCKED would go by phone, but Android doesn't let this app send SMS. */
enum class SendRoute { GOOGLE, PHONE, WAIT, ASK, BLOCKED }

/** What happens to a message for an RCS chat while RCS is down. Stored by position, so new ones go at the end. */
enum class RcsDownPlan(val label: String) { ASK("Ask me"), SMS("Send as SMS or MMS"), WAIT("Wait for RCS") }

/** How long Google Messages gets to connect. An SMS is the same whoever sends it, so it waits less than RCS. */
const val SMS_PATIENCE_MS = 8_000L
const val RCS_PATIENCE_MS = 20_000L

/** How a chat's messages have to go out. Stored by position, so new ones go at the end. */
enum class SendWay(val label: String, val shortLabel: String) {
    AUTO("Automatic", ""), RCS("Always RCS, never SMS or MMS", "RCS"), SMS("Always SMS (photos as MMS)", "SMS"), MMS("Always MMS", "MMS"),
    EACH("Separately, to each person", "1:1");

    val isByPhone: Boolean get() = this == SMS || this == MMS
    val isNeverRcs: Boolean get() = isByPhone || this == EACH
}

/** [isBroken] means a problem was found, not just that connecting takes a moment. [isOffline] is no internet at all. */
data class SendFacts(
    val isRcs: Boolean, val isOnGoogle: Boolean, val isConnected: Boolean, val isBroken: Boolean, val waitedMs: Long, val plan: RcsDownPlan, val canUsePhone: Boolean,
    val isOffline: Boolean = false, val way: SendWay = SendWay.AUTO,
)

/** An RCS chat never turns into SMS by itself unless the user chose that. */
fun chooseRoute(facts: SendFacts): SendRoute {
    val isConnected = facts.isConnected && !facts.isOffline
    val hasWaited = facts.waitedMs >= if (facts.isRcs) RCS_PATIENCE_MS else SMS_PATIENCE_MS
    val byPhone = if (facts.canUsePhone) SendRoute.PHONE else SendRoute.BLOCKED
    return when {
        facts.way.isByPhone -> byPhone
        facts.way == SendWay.RCS -> if (!facts.isRcs) SendRoute.ASK else if (isConnected) SendRoute.GOOGLE else SendRoute.WAIT
        facts.isOnGoogle && isConnected -> SendRoute.GOOGLE
        !facts.isOnGoogle -> byPhone
        !facts.isRcs -> if (facts.isBroken || facts.isOffline || hasWaited) byPhone else SendRoute.WAIT
        !facts.isBroken && !(facts.isOffline && hasWaited) -> SendRoute.WAIT
        else -> when (facts.plan) { RcsDownPlan.ASK -> if (facts.canUsePhone) SendRoute.ASK else SendRoute.WAIT; RcsDownPlan.SMS -> byPhone; RcsDownPlan.WAIT -> SendRoute.WAIT }
    }
}

private const val CLOCK_SLACK_MS = 60_000L
private const val LONGEST_WAIT_MS = 24 * 3_600_000L
private const val LONGEST_WAIT_AFTER_FAILURE_MS = 15 * 60_000L
private const val SENT_TOGETHER_MS = 1_000L
private val HANDED_OVER = setOf(DeliveryStatus.SENDING, DeliveryStatus.SENT, DeliveryStatus.FAILED)

/**
 * Google Messages doesn't always send our own id back with a message. Then the placeholder is found by what it says, or the
 * message would show twice. [placeholders] are the unsent ones of the same chat. [message] must be new to us.
 * A photo with a caption comes back as two messages, and there the caption is the one that is matched.
 */
fun findPlaceholder(message: Message, placeholders: List<Message>): Message? {
    if (message.isIncoming || message.isSystem || message.isUnsent) return null
    fun isSameContent(own: Message) = own.text.trim() == message.text.trim() && own.attachments.isEmpty() == message.attachments.isEmpty()
    return placeholders.filter { own ->
        val waited = message.sentAt - own.sentAt
        val limit = if (own.status == DeliveryStatus.FAILED) LONGEST_WAIT_AFTER_FAILURE_MS else LONGEST_WAIT_MS
        own.isUnsent && own.status in HANDED_OVER && waited in -CLOCK_SLACK_MS..limit &&
            // The phone's own copy can only belong to what this app sent through the phone itself.
            (!message.isImported || own.isSentByPhone) &&
            (isSameContent(own) && !mayBelongToCaption(message, own, placeholders) || own.text.trim() == message.text.trim() && message.isCaptionOf(own.attachments))
    }.minWithOrNull(compareBy<Message> { !isSameContent(it) }.thenBy { abs(message.sentAt - it.sentAt) })
}

/** Of several photos sent at once only the first has the caption. Until that caption is here, a photo could be the first one or [own]. */
private fun mayBelongToCaption(message: Message, own: Message, placeholders: List<Message>): Boolean =
    message.isRcs && message.text.isBlank() && message.attachments.isNotEmpty() &&
        placeholders.any { it.text.isNotBlank() && it.attachments.isNotEmpty() && own.sentAt - it.sentAt in 1..SENT_TOGETHER_MS }

/** Google makes two RCS messages out of a photo with a caption. This is the one with the caption. [ownFiles] were sent with it. */
fun Message.isCaptionOf(ownFiles: List<Attachment>): Boolean = isRcs && !isImported && !isUnsent && text.isNotBlank() && attachments.isEmpty() && ownFiles.isNotEmpty()
