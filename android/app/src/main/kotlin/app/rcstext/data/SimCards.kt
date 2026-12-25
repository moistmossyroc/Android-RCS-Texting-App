package app.rcstext.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.telephony.ServiceState
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import app.rcstext.model.GoogleSim
import app.rcstext.model.SimCard
import app.rcstext.model.SimStatus
import app.rcstext.utils.EventLog
import app.rcstext.utils.matchGoogleSim
import org.json.JSONArray
import org.json.JSONObject

/** The phone's SIMs. One that drops out stays on the list as missing, so a message meant for it can be held. */
class SimCards(private val context: Context, private val onChange: () -> Unit) {
    private val stored = context.getSharedPreferences("sims", Context.MODE_PRIVATE)
    /** Holds the user's own numbers, so it stays in memory only. */
    @Volatile var googleSims: List<GoogleSim> = emptyList()
        private set
    /** Google's list comes a moment after its chats. */
    @Volatile var hasGoogleSims = false
    private var isWatching = false

    @Volatile var all: List<SimCard> = readStored()
        private set

    fun find(id: Int): SimCard? = all.firstOrNull { it.id == id }
    fun findGoogle(googleId: String): SimCard? = if (googleId.isEmpty()) null else all.firstOrNull { it.googleId == googleId }

    fun canRead(): Boolean = context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED

    fun setGoogleSims(sims: List<GoogleSim>) {
        synchronized(this) { googleSims = sims }
        hasGoogleSims = true
        refresh()
    }

    /** Looks at the SIMs again. Cheap enough to do before every message. */
    fun refresh() {
        if (!canRead()) return
        watch()
        val changed = synchronized(this) {
            val before = all
            all = runCatching { merge(before, readFromPhone()) }.onFailure { EventLog.addError("reading the SIMs", it) }.getOrDefault(before)
            if (all != before) store(all)
            all != before
        }
        if (changed) onChange()
    }

    private fun merge(before: List<SimCard>, present: List<SimCard>): List<SimCard> {
        val sameColor = present.map { it.color }.distinct().size < present.size
        val current = present.map { sim ->
            val googleId = matchGoogleSim(sim, googleSims)?.id ?: before.firstOrNull { it.id == sim.id }?.googleId.orEmpty()
            sim.copy(googleId = googleId, color = if (sameColor) SLOT_COLORS[sim.slot.coerceIn(0, 1)] else sim.color)
        }
        val gone = before.filter { old -> present.none { it.id == old.id } }.map { it.copy(status = SimStatus.MISSING) }
        return (current + gone).sortedBy { it.slot }
    }

    @android.annotation.SuppressLint("MissingPermission") // checked in refresh()
    private fun readFromPhone(): List<SimCard> {
        val telephony = context.getSystemService(TelephonyManager::class.java)
        return context.getSystemService(SubscriptionManager::class.java).activeSubscriptionInfoList.orEmpty().map { info ->
            val state = runCatching {
                telephony.createForSubscriptionId(info.subscriptionId).getServiceState(TelephonyManager.INCLUDE_LOCATION_DATA_NONE)?.state
            }.getOrNull()
            val status = when {
                telephony.getSimState(info.simSlotIndex) != TelephonyManager.SIM_STATE_READY -> SimStatus.MISSING
                state == null || state == ServiceState.STATE_IN_SERVICE -> SimStatus.READY
                else -> SimStatus.NO_SERVICE
            }
            SimCard(info.subscriptionId, info.simSlotIndex, info.displayName?.toString().orEmpty().ifEmpty { "SIM ${info.simSlotIndex + 1}" }, info.iconTint, status = status)
        }
    }

    /** Tells the screens as soon as a SIM comes or goes. */
    private fun watch() {
        if (isWatching) return
        isWatching = true
        context.getSystemService(SubscriptionManager::class.java).addOnSubscriptionsChangedListener(
            context.mainExecutor, object : SubscriptionManager.OnSubscriptionsChangedListener() { override fun onSubscriptionsChanged() = refresh() },
        )
    }

    private fun store(sims: List<SimCard>) {
        val list = JSONArray(sims.map { JSONObject().put("id", it.id).put("slot", it.slot).put("name", it.name).put("color", it.color).put("google", it.googleId) })
        stored.edit().putString("known", list.toString()).apply()
    }

    private fun readStored(): List<SimCard> = runCatching {
        val list = JSONArray(stored.getString("known", "[]"))
        List(list.length()) { list.getJSONObject(it) }
            .map { SimCard(it.getInt("id"), it.getInt("slot"), it.getString("name"), it.getInt("color"), it.optString("google")) }
    }.getOrDefault(emptyList())

    private companion object { val SLOT_COLORS = intArrayOf(0xFF2E9E6B.toInt(), 0xFF3F7FE0.toInt()) }
}
