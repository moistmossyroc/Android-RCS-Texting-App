package app.rcstext.utils

import java.text.Normalizer

/** [score] is 100 for the exact words and falls the looser the match is. [ranges] are the parts that matched. */
data class SearchMatch(val score: Int, val ranges: List<IntRange>)

private const val WHOLE_PHRASE = 100
private const val PHRASE = 90
private const val WORD = 80
private const val WORD_START = 72
private const val INSIDE_WORD = 60
private const val TYPO = 45
private const val TYPO_AT_START = 38

/** Lowercase and without accents, one character for one, so positions stay the same. */
fun foldForSearch(text: String): String {
    val folded = CharArray(text.length)
    for (index in text.indices) {
        val char = text[index]
        folded[index] = when {
            char < '\u0080' -> if (char in 'A'..'Z') char + 32 else char
            char == '\u2019' -> '\''
            char.isLetter() -> Normalizer.normalize(char.toString(), Normalizer.Form.NFD)[0].lowercaseChar()
            else -> char
        }
    }
    return String(folded)
}

/** Finds what was typed, and also words that only start with it, contain it or are a typo away. */
class LooseSearch(typed: String) {
    private val phrase = foldForSearch(typed.trim())
    private val words = wordsIn(phrase).map { phrase.substring(it) }.distinct()

    fun match(text: String): SearchMatch? {
        if (phrase.isEmpty()) return null
        val folded = foldForSearch(text)
        val at = folded.indexOf(phrase)
        if (at >= 0) {
            val end = at + phrase.length
            val isWhole = (at == 0 || !folded[at - 1].isLetterOrDigit()) && (end == folded.length || !folded[end].isLetterOrDigit())
            return SearchMatch(if (isWhole) WHOLE_PHRASE else PHRASE, listOf(at until end))
        }
        if (words.isEmpty()) return null
        val textWords = wordsIn(folded)
        val found = words.map { word -> textWords.map { quality(word, folded, it) to it }.maxByOrNull { it.first }?.takeIf { it.first > 0 } }
        val hits = found.filterNotNull()
        // Half of the words is enough, but not when all that is left are words like "at".
        if (hits.size * 2 < words.size || words.indices.none { found[it] != null && (words[it].length > 2 || words.size == 1) }) return null
        return SearchMatch(hits.sumOf { it.first } / words.size, hits.map { it.second }.distinct().sortedBy { it.first })
    }

    private fun quality(word: String, text: String, range: IntRange): Int {
        val length = range.last - range.first + 1
        val allowed = when { word.length >= 8 -> 2; word.length >= 4 -> 1; else -> 0 }
        val inside = if (length >= word.length) text.indexOf(word, range.first).takeIf { it >= 0 && it + word.length - 1 <= range.last } else null
        return when {
            inside == range.first -> if (length == word.length) WORD else WORD_START
            inside != null && word.length > 2 -> INSIDE_WORD
            allowed == 0 || length < word.length - allowed -> 0
            length <= word.length + allowed && isWithin(word, text, range.first, length, allowed) -> TYPO
            word.length >= 5 && length > word.length && isWithin(word, text, range.first, word.length, 1) -> TYPO_AT_START
            else -> 0
        }
    }

    private fun wordsIn(text: String): List<IntRange> = buildList {
        var start = -1
        for (index in 0..text.length) {
            val isWord = index < text.length && text[index].isLetterOrDigit()
            if (isWord && start < 0) start = index
            if (!isWord && start >= 0) { add(start until index); start = -1 }
        }
    }

    /** Edits are a wrong, missing or extra letter, or two swapped ones. */
    private fun isWithin(word: String, text: String, from: Int, length: Int, allowed: Int): Boolean {
        var beforeLast = IntArray(length + 1)
        var last = IntArray(length + 1) { it }
        for (row in 1..word.length) {
            val current = IntArray(length + 1)
            current[0] = row
            var lowest = row
            for (column in 1..length) {
                val isSame = word[row - 1] == text[from + column - 1]
                var cost = minOf(last[column] + 1, current[column - 1] + 1, last[column - 1] + if (isSame) 0 else 1)
                if (row > 1 && column > 1 && word[row - 1] == text[from + column - 2] && word[row - 2] == text[from + column - 1]) cost = minOf(cost, beforeLast[column - 2] + 1)
                current[column] = cost
                lowest = minOf(lowest, cost)
            }
            if (lowest > allowed) return false
            beforeLast = last
            last = current
        }
        return last[length] <= allowed
    }
}

/** Cuts a long text so that its first match is visible in the two lines of a search result. Returns the text and its matches. */
fun searchSnippet(text: String, ranges: List<IntRange>, lead: Int = 30): Pair<String, List<IntRange>> {
    val first = ranges.firstOrNull()?.first ?: 0
    if (first <= lead * 2) return text to ranges
    val start = text.indexOf(' ', first - lead).takeIf { it in 0 until first }?.plus(1) ?: (first - lead)
    return "\u2026" + text.substring(start) to ranges.map { it.first - start + 1..it.last - start + 1 }
}
