package app.rcstext.utils

/** What is wrong between this app and Google Messages, in the order it has to be fixed. */
enum class BridgeProblem(val title: String, val advice: String, val fix: String) {
    SIGNED_OUT("RCS is disconnected", "Google ended the pairing. SMS and MMS still work, RCS is back once you pair again.", "Pair again"),
    NO_ALERT_ACCESS("New messages can't wake this app", "Notification access is off, so messages only come in while the app is open.", "Turn it on"),
    NOT_ANSWERING("Google Messages isn't answering", "It carries your RCS. Opening it once usually wakes it up. SMS and MMS still work.", "Open it"),
    NOT_CONNECTING("RCS can't connect", "It was restarted once and still doesn't connect. SMS and MMS still work.", "Try again"),
}

/** Notification access is about waking up, not about sending. */
val BridgeProblem.stopsRcs: Boolean get() = this != BridgeProblem.NO_ALERT_ACCESS

/** The times say for how long, in milliseconds. 0 means it isn't happening. */
data class BridgeFacts(
    val wasPaired: Boolean, val isPaired: Boolean, val isSignedOut: Boolean, val canSeeAlerts: Boolean,
    val silentFor: Long, val failingFor: Long, val wasRestarted: Boolean,
)

const val BRIDGE_PATIENCE_MS = 45_000L

fun findBridgeProblem(facts: BridgeFacts): BridgeProblem? = when {
    !facts.wasPaired -> null // never set up, or unpaired by the user
    !facts.isPaired || facts.isSignedOut -> BridgeProblem.SIGNED_OUT
    !facts.canSeeAlerts -> BridgeProblem.NO_ALERT_ACCESS
    facts.silentFor > BRIDGE_PATIENCE_MS -> BridgeProblem.NOT_ANSWERING
    facts.wasRestarted && facts.failingFor > BRIDGE_PATIENCE_MS -> BridgeProblem.NOT_CONNECTING
    else -> null
}
