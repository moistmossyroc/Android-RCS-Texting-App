package app.rcstext.model

/** One long-running job. [total] can be an estimate, so 100% is only shown by finishing. */
data class SyncProgress(val title: String, val done: Int, val total: Int) {
    val percent: Int get() = if (total <= 0) 0 else (done * 100L / total).toInt().coerceIn(0, 99)
    val label: String get() = "$title: $percent%"
}

data class HistorySummary(val messages: Int, val chats: Int, val unmatchedChats: Int)
