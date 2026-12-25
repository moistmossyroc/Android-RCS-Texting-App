package app.rcstext.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import app.rcstext.R
import app.rcstext.app
import app.rcstext.model.SimCard
import app.rcstext.model.SimChoice
import app.rcstext.model.SimStatus
import app.rcstext.utils.readableTextColor

const val SIM_PERMISSION_REQUEST = 71
private const val WARNING_COLOR = 0xFFD32F2F.toInt()

fun Context.simBadge(sim: SimCard): TextView = label("${sim.number}", 12, readableTextColor(sim.color)).apply {
    gravity = Gravity.CENTER
    typeface = Typeface.DEFAULT_BOLD
    background = roundedShape(sim.color, dp(4).toFloat())
}

/** Top right in a chat, next to its name: the SIM the next message leaves from, in that SIM's color. Tap to change it. */
class SimChip(private val activity: Activity, private val onTap: () -> Unit) {
    val view: LinearLayout = activity.row().apply {
        setPadding(activity.dp(9), 0, activity.dp(9), 0)
        visibility = View.GONE
        setOnClickListener { onTap() }
    }

    fun show(choice: SimChoice, simCount: Int, canSend: Boolean) = with(activity) {
        view.removeAllViews()
        val isUnknown = !app.repository.sims.canRead()
        val sim = choice.sim ?: choice.wanted
        view.visibility = if (canSend && (isUnknown || sim != null && (simCount > 1 || choice.isBlocked))) View.VISIBLE else View.GONE
        val color = if (isUnknown || sim == null) 0xFF424242.toInt() else if (choice.sim == null) WARNING_COLOR else sim.color
        val textColor = readableTextColor(color)
        // The pale edge keeps it visible on a bar of the same color.
        view.background = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), roundedShape(color, dp(14).toFloat()).apply { setStroke(dp(1), 0x99FFFFFF.toInt()) }, null)
        val name = if (isUnknown || sim == null) "Set SIM" else sim.name
        view.contentDescription = if (isUnknown || sim == null) "Choose the SIM" else if (choice.sim == null) "$name isn't available. Change SIM" else "Sending from $name. Change SIM"
        view.addView(label(name, 13, textColor, singleLine = true).apply { typeface = Typeface.DEFAULT_BOLD; maxWidth = dp(92) })
        if (!isUnknown && app.settings.onlyChosenSim) view.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_lock)
            imageTintList = ColorStateList.valueOf(textColor)
        }, LinearLayout.LayoutParams(dp(13), dp(13)).apply { marginStart = dp(5) })
    }
}

/** Right above the text field, only while the chosen SIM can't be used normally. */
class SimWarning(private val activity: Activity, onTap: () -> Unit) {
    val view: TextView = activity.label("", 13, -1).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(activity.dp(14), activity.dp(7), activity.dp(14), activity.dp(7))
        setBackgroundColor(WARNING_COLOR)
        visibility = View.GONE
        setOnClickListener { onTap() }
    }

    fun show(choice: SimChoice, canSend: Boolean) {
        val wanted = choice.wanted
        val used = choice.sim
        val text = when {
            !canSend || wanted == null || !activity.app.repository.sims.canRead() -> ""
            used == null -> "${wanted.name} isn't available, nothing will be sent"
            used.id != wanted.id -> "${wanted.name} isn't available, using ${used.name}"
            used.status != SimStatus.READY -> "${used.name} has no service"
            else -> ""
        }
        view.text = text
        view.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
    }
}

/** Reading the SIMs needs Android's phone permission. It is only asked for when the user goes looking for them. */
fun Activity.askForSims() = requestPermissions(arrayOf(Manifest.permission.READ_PHONE_STATE), SIM_PERMISSION_REQUEST)

private fun Context.simRow(sim: SimCard, palette: Palette): View = row().apply {
    addView(simBadge(sim).apply { textSize = 15f }, LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(14) })
    addView(column().apply {
        addView(label(sim.name, 17, palette.text))
        addView(label(sim.status.label, 13, if (sim.status == SimStatus.READY) palette.dimText else WARNING_COLOR))
    })
}

/** Chooses the SIM for one chat, and whether another may ever step in. */
fun Activity.chooseChatSim(conversationId: String, current: SimCard?, onChanged: () -> Unit) {
    val palette = currentPalette()
    val settings = app.settings
    choosePreviewed("Send this chat from", app.repository.sims.all, current, { simRow(it, palette) }, footer = {
        column().apply {
            addView(checkRow(palette, "Only send from the chosen SIM", "If it isn't available you are told, and nothing goes out from the other one.", settings.onlyChosenSim) {
                settings.onlyChosenSim = it
                onChanged()
            })
            addView(checkRow(palette, "Use for all chats", "Except chats with their own choice.", settings.defaultSim != 0 && settings.defaultSim == current?.id) {
                settings.defaultSim = if (it) current?.id ?: 0 else 0
                onChanged()
            })
        }
    }) { sim ->
        settings.setChatSim(conversationId, sim.id)
        onChanged()
    }
}

/** The chosen SIM is gone. [onUseOther] sends from another one, this once. */
fun Activity.showSimMissing(choice: SimChoice, onUseOther: (SimCard) -> Unit) {
    val name = choice.wanted?.name ?: "The chosen SIM"
    val other = app.repository.sims.all.firstOrNull { it.isAvailable && it.id != choice.wanted?.id }
    val text = "Nothing was sent. " + if (other == null) "No other SIM is available either." else "You can wait until it is back, or send just this message from ${other.name}."
    val palette = currentPalette()
    val body = label(text, 16, palette.text).apply { setPadding(dp(20), 0, dp(20), dp(12)) }
    showDialog("$name isn't available", body, okayText = if (other == null) "OKAY" else "USE ${other.name.uppercase()}") { other?.let(onUseOther) }
}
