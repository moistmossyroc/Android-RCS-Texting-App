package app.rcstext.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import app.rcstext.app
import app.rcstext.utils.ChatStats
import app.rcstext.utils.durationLabel
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** Numbers about one chat, or about all of them. Worked out on the phone each time, nothing of it is kept. */
class ChatStatsActivity : Activity(), ShowsChat {
    override val shownChatId: String? get() = intent.getStringExtra(EXTRA_CHAT)
    private lateinit var palette: Palette

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = currentPalette()
        val chatId = shownChatId
        SettingsPage(this, "Chat Stats").apply { row("Counting\u2026") }.show()
        app.repository.load({ store -> store.statsOf(chatId) to chatId?.let(store::conversation) }) { (stats, chat) ->
            if (isDestroyed) return@load
            val page = SettingsPage(this, chat?.name?.ifEmpty { "Unknown" } ?: "All Chats")
            if (stats == null) page.row("No messages yet") else page.fill(stats, isOne = chat != null && !chat.isGroup, isGroup = chat?.isGroup == true, name = chat?.name.orEmpty())
            if (chatId == null) page.row("Locked chats aren't counted here.")
            page.show()
        }
    }

    private fun SettingsPage.fill(stats: ChatStats, isOne: Boolean, isGroup: Boolean, name: String) {
        section("Messages")
        tiles("%,d".format(stats.total) to "in all", "%,d".format(stats.sent) to "sent", "%,d".format(stats.received) to "received")
        tiles("%,d".format(stats.files) to "photos and files", "%,d".format(stats.words) to "words", "%,d".format(stats.daysWithMessages) to "days")
        section("The Last 12 Months")
        chart(stats.months.map { (month, count) -> Bar(month.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.US)), month.month.getDisplayName(TextStyle.NARROW, Locale.US), count) })
        if (stats.years.size > 1) {
            section("By Year")
            val step = (stats.years.size + 7) / 8 // so the years never run into each other
            chart(stats.years.mapIndexed { index, (year, count) -> Bar("$year", if ((stats.years.lastIndex - index) % step == 0) "$year" else "", count) })
        }
        section("Time of Day")
        chart(stats.hours.mapIndexed { hour, count -> Bar(hourName(hour), if (hour % 6 == 0) hourName(hour) else "", count) })
        section("Moments")
        row("First Message", day(stats.first))
        row("Busiest Day", day(stats.busiestDay), "%,d messages".format(stats.busiestCount))
        row("Longest Streak", if (stats.longestStreak == 1) "1 day" else "%,d days".format(stats.longestStreak), "Days in a row with a message.")
        if (stats.yourAnswerMs != null) row("You Usually Answer In", durationLabel(stats.yourAnswerMs))
        if (stats.theirAnswerMs != null) row(if (isOne) "$name Usually Answers In" else "They Usually Answer In", durationLabel(stats.theirAnswerMs))
        if (stats.emojis.isNotEmpty()) row("Most Used Emoji", summary = stats.emojis.joinToString("   ") { "${it.first} %,d".format(it.second) })
        if (isGroup || shownChatId == null) {
            if (stats.senders.isNotEmpty()) section(if (isGroup) "Who Writes Most" else "Who Writes You Most")
            stats.senders.forEach { (sender, count) -> row(sender, "%,d".format(count)) }
        }
    }

    private fun SettingsPage.tiles(vararg numbers: Pair<String, String>) = add(row().apply {
        setPadding(dp(10), dp(2), dp(10), dp(2))
        numbers.forEach { (number, name) ->
            addView(column().apply {
                background = roundedShape(palette.surface, dp(12).toFloat())
                setPadding(dp(6), dp(12), dp(6), dp(12))
                addView(label(number, 21, palette.text, singleLine = true).apply { gravity = Gravity.CENTER })
                addView(label(name, 12, palette.dimText, singleLine = true).apply { gravity = Gravity.CENTER })
            }, stretch().apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
        }
    })

    private fun SettingsPage.chart(bars: List<Bar>) = add(BarChart(this@ChatStatsActivity, palette, bars).apply {
        layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
        this@ChatStatsActivity.dp(16).let { setPadding(it, 0, it, 0) }
    }.let { chart -> column().apply { setPadding(dp(16), dp(4), dp(16), dp(4)); addView(chart) } })

    private fun day(date: LocalDate) = date.format(DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US))
    private fun hourName(hour: Int) = "${if (hour % 12 == 0) 12 else hour % 12} ${if (hour < 12) "AM" else "PM"}"

    companion object {
        private const val EXTRA_CHAT = "chat"
        /** Null for all chats. */
        fun intent(context: Context, chatId: String?): Intent = Intent(context, ChatStatsActivity::class.java).putExtra(EXTRA_CHAT, chatId)
    }
}
