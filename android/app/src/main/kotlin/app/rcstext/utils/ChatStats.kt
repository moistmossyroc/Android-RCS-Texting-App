package app.rcstext.utils

import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

data class ChatStats(
    val sent: Int, val received: Int, val files: Int, val words: Int, val first: LocalDate, val daysWithMessages: Int,
    val busiestDay: LocalDate, val busiestCount: Int, val longestStreak: Int,
    val months: List<Pair<YearMonth, Int>>, val years: List<Pair<Int, Int>>, val hours: List<Int>,
    val emojis: List<Pair<String, Int>>, val senders: List<Pair<String, Int>>,
    /** Half of the answers came faster than this. Null when there were too few. */
    val yourAnswerMs: Long?, val theirAnswerMs: Long?,
) { val total: Int get() = sent + received }

/** Takes messages one by one, oldest first, so that a long history never has to be in memory. */
class StatsCounter(private val today: LocalDate, private val zone: ZoneId = ZoneId.systemDefault()) {
    private var sent = 0
    private var received = 0
    private var files = 0
    private var words = 0
    private val days = HashMap<LocalDate, Int>()
    private val hours = IntArray(24)
    private val emojis = HashMap<String, Int>()
    private val senders = HashMap<String, Int>()
    private val yourAnswers = ArrayList<Long>()
    private val theirAnswers = ArrayList<Long>()
    private var lastChat = ""
    private var lastAt = 0L
    private var wasIncoming = false

    fun add(chatId: String, sentAt: Long, isIncoming: Boolean, sender: String, text: String, fileCount: Int) {
        if (isIncoming) received++ else sent++
        files += fileCount
        words += countWords(text)
        val time = Instant.ofEpochMilli(sentAt).atZone(zone)
        days.merge(time.toLocalDate(), 1, Int::plus)
        hours[time.hour]++
        emojisIn(text).forEach { emojis.merge(it, 1, Int::plus) }
        if (isIncoming && sender.isNotEmpty()) senders.merge(sender, 1, Int::plus)
        // After half a day it is a new conversation and not an answer.
        if (chatId == lastChat && isIncoming != wasIncoming && sentAt - lastAt in 0..LONGEST_ANSWER_MS) (if (isIncoming) theirAnswers else yourAnswers) += sentAt - lastAt
        lastChat = chatId
        lastAt = sentAt
        wasIncoming = isIncoming
    }

    /** Null when there was nothing to count. */
    fun result(): ChatStats? {
        val first = days.keys.minOrNull() ?: return null
        val busiest = days.maxWith(compareBy({ it.value }, { it.key }))
        val byMonth = days.entries.groupBy({ YearMonth.from(it.key) }, { it.value }).mapValues { it.value.sum() }
        val thisMonth = YearMonth.from(today)
        return ChatStats(
            sent, received, files, words, first, days.size, busiest.key, busiest.value, longestStreak(days.keys),
            months = (11 downTo 0).map { thisMonth.minusMonths(it.toLong()) }.map { it to (byMonth[it] ?: 0) },
            years = (first.year..today.year).map { year -> year to byMonth.filterKeys { it.year == year }.values.sum() },
            hours = hours.toList(), emojis = most(emojis, 6), senders = most(senders, 8), yourAnswerMs = median(yourAnswers), theirAnswerMs = median(theirAnswers),
        )
    }

    private fun most(counts: Map<String, Int>, limit: Int) = counts.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).take(limit).map { it.key to it.value }
    private fun median(times: List<Long>): Long? = times.takeIf { it.size >= FEWEST_ANSWERS }?.sorted()?.let { it[it.size / 2] }

    private companion object { const val LONGEST_ANSWER_MS = 12 * 3_600_000L; const val FEWEST_ANSWERS = 5 }
}

fun countWords(text: String): Int {
    var count = 0
    var wasSpace = true
    text.forEach { letter -> val isSpace = letter.isWhitespace(); if (wasSpace && !isSpace) count++; wasSpace = isSpace }
    return count
}

/** Days in a row with at least one message. */
fun longestStreak(days: Collection<LocalDate>): Int {
    var longest = 0
    var length = 0
    var last: LocalDate? = null
    days.toSortedSet().forEach { day ->
        length = if (last?.plusDays(1) == day) length + 1 else 1
        longest = maxOf(longest, length)
        last = day
    }
    return longest
}

private const val JOINER = 0x200D
private const val AS_EMOJI = 0xFE0F
private val SKIN_TONES = 0x1F3FB..0x1F3FF
private val FLAG_LETTERS = 0x1F1E6..0x1F1FF
private fun isEmoji(code: Int) = code in 0x1F300..0x1FAFF && code !in SKIN_TONES || code in 0x2600..0x27BF || code in FLAG_LETTERS || code == 0x2B50 || code == 0x2B55

/** Every emoji in [text]. The parts of a joined one or of a flag count as one, and all skin tones as the same. */
fun emojisIn(text: String): List<String> {
    if (text.none { it >= '\u2600' }) return emptyList()
    val codes = text.codePoints().toArray()
    val found = ArrayList<String>()
    var at = 0
    while (at < codes.size) {
        if (!isEmoji(codes[at])) { at++; continue }
        val emoji = StringBuilder().appendCodePoint(codes[at])
        val isFlag = codes[at] in FLAG_LETTERS
        at++
        if (isFlag && at < codes.size && codes[at] in FLAG_LETTERS) emoji.appendCodePoint(codes[at++])
        while (at < codes.size && (codes[at] == AS_EMOJI || codes[at] in SKIN_TONES || codes[at] == JOINER)) {
            if (codes[at] == JOINER && at + 1 < codes.size) emoji.appendCodePoint(JOINER).appendCodePoint(codes[++at])
            else if (codes[at] == AS_EMOJI) emoji.appendCodePoint(AS_EMOJI)
            at++
        }
        found += emoji.toString()
    }
    return found
}

/** "40 sec", "12 min", "3 h 5 min". */
fun durationLabel(ms: Long): String = when {
    ms < 60_000 -> "${ms / 1000} sec"
    ms < 3_600_000 -> "${ms / 60_000} min"
    else -> "${ms / 3_600_000} h" + (ms / 60_000 % 60).let { if (it == 0L) "" else " $it min" }
}
