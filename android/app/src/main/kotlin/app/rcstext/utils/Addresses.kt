package app.rcstext.utils

/** One form for every way a number is written: "+1 (555) 010-0123" and "5550100123" match. Emails are lowercased. */
fun normalizeAddress(address: String): String {
    if ('@' in address) return address.trim().lowercase()
    val digits = address.filter { it.isDigit() }
    return if (digits.isEmpty()) address.trim().lowercase() else digits.takeLast(10)
}

/** Identifies a chat by who is in it, so an imported chat can be matched to its Google Messages version. */
fun addressKey(addresses: List<String>): String =
    addresses.map(::normalizeAddress).filter { it.isNotEmpty() }.distinct().sorted().joinToString(",")

private const val MAX_OWN_NUMBERS = 2 // two SIMs, so a friend can never be taken for the user

/**
 * With two SIMs, Google lists the user's other number as if it were one more person in the chat. A one-to-one chat has
 * only one other person, so a number that keeps turning up as the extra one there must be the user's own.
 */
fun findOwnNumbers(oneToOneKeys: List<String>, known: Set<String> = emptySet()): Set<String> {
    if (known.size >= MAX_OWN_NUMBERS) return known
    val withExtraNumber = oneToOneKeys.map { withoutOwnNumbers(it, known).split(',') }.filter { it.size > 1 }
    val timesSeen = withExtraNumber.flatten().groupingBy { it }.eachCount()
    val mostSeen = timesSeen.maxByOrNull { it.value } ?: return known
    if (mostSeen.value < 3 || mostSeen.value < withExtraNumber.size * 0.4) return known
    return findOwnNumbers(oneToOneKeys, known + mostSeen.key) // the second SIM only stands out once the first is known
}

/** Leaves a chat with only the user's own numbers (a note to self) as it is. */
fun withoutOwnNumbers(addressKey: String, ownNumbers: Set<String>): String {
    val others = addressKey.split(',').filter { it !in ownNumbers }
    return if (others.isEmpty()) addressKey else others.joinToString(",")
}

/** Whether typed text could be sent to: a phone number, a short code or an email address. */
fun looksLikeAddress(text: String): Boolean {
    val trimmed = text.trim()
    if ('@' in trimmed) return Regex("[^@\\s]+@[^@\\s]+\\.[^@\\s]+").matches(trimmed)
    return trimmed.count { it.isDigit() } in 3..15 && trimmed.all { it.isDigit() || it in "+-(). " }
}

/** Matches the start of any word in the name, or any part of the number. */
fun contactMatches(name: String, address: String, query: String): Boolean {
    val wanted = query.trim()
    if (wanted.isEmpty()) return true
    if (name.startsWith(wanted, ignoreCase = true) || name.contains(" $wanted", ignoreCase = true)) return true
    val digits = wanted.filter { it.isDigit() }
    return digits.length >= 2 && looksLikeNumber(wanted) && digits in address.filter { it.isDigit() }
}

private fun looksLikeNumber(text: String) = text.all { it.isDigit() || it in "+-(). " }
