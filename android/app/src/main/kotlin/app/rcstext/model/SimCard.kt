package app.rcstext.model

enum class SimStatus(val label: String) { READY("Ready"), NO_SERVICE("No service right now"), MISSING("Not available") }

/** [id] is Android's own number for this SIM. It stays the same when the SIM drops out and comes back. */
data class SimCard(
    val id: Int, val slot: Int, val name: String, val color: Int,
    /** What Google Messages calls it. Empty until it has told us. */
    val googleId: String = "",
    val status: SimStatus = SimStatus.MISSING,
) {
    val number: Int get() = slot + 1
    val isAvailable: Boolean get() = status != SimStatus.MISSING
}

/** A SIM as Google Messages describes it. [number] is Android's SimCard.id, not the slot. */
data class GoogleSim(val id: String, val number: Int, val name: String, val phone: String = "", val hasRcs: Boolean = false)

/** What Google Messages itself is set to. Only it can change these. */
data class GoogleRcsSettings(val sendsReceipts: Boolean, val showsTyping: Boolean)

/** [wanted] is the SIM a message should leave from, [sim] the one it will. No [sim]: hold it and say so. */
data class SimChoice(val wanted: SimCard?, val sim: SimCard?) {
    val isBlocked: Boolean get() = wanted != null && sim == null
}
