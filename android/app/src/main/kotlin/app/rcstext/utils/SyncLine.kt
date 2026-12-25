package app.rcstext.utils

import app.rcstext.model.ConnectionState

enum class SyncHealth { UP_TO_DATE, BUSY, STALE, PROBLEM }
data class SyncLine(val health: SyncHealth, val text: String)

private const val STALE_AFTER_MS = 24 * 3_600_000L

/** What the chat list says about RCS. Between two connections, it counts from the last moment everything was in. */
fun syncLine(state: ConnectionState, isPaired: Boolean, isLive: Boolean, lastSyncedAt: Long, now: Long): SyncLine = when {
    !isPaired -> SyncLine(SyncHealth.PROBLEM, "RCS is not connected")
    isLive -> SyncLine(SyncHealth.UP_TO_DATE, "RCS up to date")
    state == ConnectionState.CONNECTED || state == ConnectionState.CONNECTING || state == ConnectionState.PAIRED || state == ConnectionState.PAIRING ->
        SyncLine(SyncHealth.BUSY, "Checking RCS\u2026")
    state != ConnectionState.IDLE -> SyncLine(SyncHealth.PROBLEM, "RCS: ${state.label}")
    lastSyncedAt == 0L -> SyncLine(SyncHealth.STALE, "RCS not checked yet")
    now - lastSyncedAt > STALE_AFTER_MS -> SyncLine(SyncHealth.STALE, "RCS last checked ${bubbleTime(lastSyncedAt, now)}")
    else -> SyncLine(SyncHealth.UP_TO_DATE, "RCS up to date, ${bubbleTime(lastSyncedAt, now)}")
}

/** Google Messages' "Your messages are available on the device you've paired", which comes back with every connection. */
fun isPairingNotice(title: String, text: String): Boolean =
    title.trim().equals("Device pairing", ignoreCase = true) && text.contains("available on", ignoreCase = true) && text.contains("paired", ignoreCase = true)
