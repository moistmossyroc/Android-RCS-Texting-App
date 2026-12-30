package app.rcstext.data

import android.content.Context
import android.util.Base64
import app.rcstext.app
import app.rcstext.ui.MessagePopup
import app.rcstext.ui.barColorNow
import app.rcstext.ui.barColors
import app.rcstext.ui.barsFade
import app.rcstext.ui.gradientAmount
import app.rcstext.utils.barTones
import app.rcstext.utils.cssColor
import app.rcstext.utils.fadingBarCss
import app.rcstext.utils.mixColors
import app.rcstext.utils.readableTextColor
import org.json.JSONArray
import org.json.JSONObject

/** This phone's colors, contact photos and address book, for the window on the home computer. */
class ComputerLook(private val context: Context) {
    private val settings = context.app.settings
    private val photos = HashMap<String, String>() // by the address of the photo, which changes with it

    fun general(): JSONObject {
        val palette = settings.palette(context.resources.configuration)
        val sims = context.app.repository.sims.all.takeIf { it.size > 1 }.orEmpty().associateWith(settings::simBubbleColor).filterValues { it != 0 }
        val tone = settings.skinTone
        return JSONObject()
            .put("isLight", palette.isLight).put("background", cssColor(palette.background))
            .put("surface", cssColor(palette.surface)).put("line", cssColor(palette.tiles?.edge ?: mixColors(palette.background, palette.text, 0.13f)))
            .put("tile", palette.tiles?.let { cssColor(it.tile) }.orEmpty())
            .put("text", cssColor(palette.text)).put("dim", cssColor(palette.dimText))
            .put("accent", cssColor(palette.accent)).put("onAccent", cssColor(palette.onAccent)).put("onBar", cssColor(palette.onAccent))
            .put("bar", if (barsFade) fadingBarCss(barTones(barColorNow(palette.accent), palette.background, gradientAmount), palette.background) else barColors(palette.accent).joinToString(", ", "linear-gradient(90deg, ", ")") { cssColor(it) })
            .put("radius", "${settings.bubbleShape.radiusDp}px").put("hasTail", settings.bubbleShape.hasTail)
            .put("sims", JSONObject().also { colors -> sims.forEach { (sim, color) -> colors.put("${sim.id}", JSONArray(listOf(cssColor(color), cssColor(readableTextColor(color))))) } })
            .put("emojis", JSONArray(MessagePopup.REACTIONS.map(tone::applyTo)))
    }

    /** [addressKey] is empty for a group. */
    fun of(chatId: String, name: String, addressKey: String): JSONObject {
        val bubbles = settings.bubbleColors(chatId, settings.palette(context.resources.configuration))
        val circle = settings.avatarColor(chatId, name)
        val colors = JSONObject()
            .put("circle", cssColor(circle)).put("onCircle", cssColor(readableTextColor(circle)))
            .put("in", cssColor(bubbles.received)).put("inText", cssColor(bubbles.receivedText))
            .put("out", cssColor(bubbles.sent)).put("outText", cssColor(bubbles.sentText))
            .put("rcs", cssColor(bubbles.sentRcs)).put("rcsText", cssColor(bubbles.sentRcsText))
        return JSONObject().put("colors", colors).put("photo", photoOf(addressKey))
    }

    private fun photoOf(addressKey: String): String {
        val uri = context.app.contacts.find(addressKey)?.photoUri.orEmpty().ifEmpty { return "" }
        return photos.getOrPut(uri) { context.app.avatars.jpegOf(uri)?.let { Base64.encodeToString(it, Base64.NO_WRAP) }.orEmpty() }
    }

    /** To start chats from there. */
    fun contacts() = JSONArray(context.app.contacts.all.map { JSONObject().put("name", it.name).put("number", it.address).put("label", it.label) })
}
