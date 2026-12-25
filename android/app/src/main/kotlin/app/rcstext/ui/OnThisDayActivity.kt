package app.rcstext.ui

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import app.rcstext.R
import app.rcstext.app
import app.rcstext.data.DayMemory
import app.rcstext.utils.countOf
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What was written on this date in the years before. */
class OnThisDayActivity : Activity() {
    private lateinit var palette: Palette
    private var day = LocalDate.now()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = currentPalette()
        savedInstanceState?.getString(DAY)?.let { day = LocalDate.parse(it) }
        load()
    }

    override fun onSaveInstanceState(state: Bundle) { super.onSaveInstanceState(state); state.putString(DAY, day.toString()) }

    private fun load() {
        val asked = day
        show(emptyList(), "Looking\u2026")
        app.repository.load({ it.onThisDay(asked) }) { found -> if (!isDestroyed && asked == day) show(found, "Nothing on this day in the years before") }
    }

    private fun move(days: Long) { day = day.plusDays(days); load() }

    private fun show(memories: List<DayMemory>, emptyLine: String) {
        val thumbnails = Thumbnails(this)
        val rows = column().apply { setPadding(0, 0, 0, dp(24)); clipChildren = false }
        rows.addView(row().apply {
            addView(iconButton(R.drawable.ic_back, "The day before", palette.text) { move(-1) }, LinearLayout.LayoutParams(dp(56), dp(56)))
            addView(label(day.format(DateTimeFormatter.ofPattern("MMMM d", Locale.US)), 22, palette.text).apply { gravity = Gravity.CENTER }, stretch())
            addView(iconButton(R.drawable.ic_back, "The day after", palette.text) { move(1) }.apply { rotation = 180f }, LinearLayout.LayoutParams(dp(56), dp(56)))
        })
        if (memories.isEmpty()) rows.addView(label(emptyLine, 16, palette.dimText).apply { gravity = Gravity.CENTER; setPadding(dp(32), dp(48), dp(32), 0) }, LinearLayout.LayoutParams(MATCH, WRAP))
        memories.groupBy { it.year }.forEach { (year, chats) ->
            val ago = day.year - year
            rows.addView(label("$year  \u2022  ${countOf(ago, "year")} ago", 15, palette.highlight).apply { setPadding(dp(16), dp(18), dp(16), dp(6)) })
            chats.forEach { rows.addView(memoryRow(it, thumbnails), LinearLayout.LayoutParams(MATCH, WRAP)) }
        }
        setScreen(palette, pageToolbar(palette, "On This Day"), ScrollView(this).apply { addView(rows) })
    }

    private fun memoryRow(memory: DayMemory, thumbnails: Thumbnails): View = row().apply {
        setPadding(dp(16), dp(10), dp(16), dp(10))
        clipToPadding = false // for the glow around the circle
        clipChildren = false
        background = rippleRow(palette)
        val circle = label("", 16, palette.onAccent).apply { gravity = Gravity.CENTER }
        app.avatars.show(circle, memory.chatName, app.settings.avatarColor(memory.message.conversationId, memory.chatName), null)
        addView(circle, LinearLayout.LayoutParams(dp(44), dp(44)))
        addView(column().apply {
            setPadding(dp(14), 0, dp(10), 0)
            addView(label(memory.chatName.ifEmpty { "Unknown" }, 17, palette.text, singleLine = true))
            if (memory.message.previewText.isNotEmpty()) addView(label((if (memory.message.isIncoming) "" else "You: ") + memory.message.previewText, 15, palette.dimText).apply { maxLines = 3; ellipsize = android.text.TextUtils.TruncateAt.END })
            addView(label(countOf(memory.count, "message"), 12, palette.dimText))
        }, stretch())
        memory.picture?.let { picture ->
            addView(ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = roundedShape(palette.surface, dp(8).toFloat())
                clipToOutline = true
                thumbnails.show(picture, this, dp(56))
            }, LinearLayout.LayoutParams(dp(56), dp(56)))
        }
        setOnClickListener { startActivity(ThreadActivity.intent(context, memory.message.conversationId, memory.message)) }
    }

    private companion object { const val DAY = "day" }
}
