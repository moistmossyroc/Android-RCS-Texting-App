package app.rcstext.ui

import android.app.Activity
import android.app.Dialog
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.rcstext.app
import app.rcstext.model.SearchFilter
import app.rcstext.model.SearchKind
import app.rcstext.model.SearchPerson
import app.rcstext.utils.foldForSearch
import app.rcstext.utils.startOfDay
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** From whom, when and what, under the search field. */
class SearchFilters(private val activity: Activity, private val palette: Palette, chatId: String?, private val onChanged: () -> Unit) {
    var filter = SearchFilter(chatId)
        private set(value) { field = value; draw(); onChanged() }
    private val chips = activity.row()
    val view: View = HorizontalScrollView(activity).apply {
        isHorizontalScrollBarEnabled = false
        clipToPadding = false
        setPadding(activity.dp(16), 0, activity.dp(8), activity.dp(8))
        addView(chips)
    }
    init { draw() }

    private fun draw() {
        chips.removeAllViews()
        chips.addChip(palette, filter.person?.label ?: "From", filter.person != null, ::choosePerson)
        chips.addChip(palette, filter.dateLabel.ifEmpty { "Date" }, filter.dateLabel.isNotEmpty(), ::chooseDate)
        chips.addChip(palette, if (filter.kind == SearchKind.ANY) "Photos, links\u2026" else filter.kind.label, filter.kind != SearchKind.ANY) {
            activity.choose("Show", SearchKind.entries.map { it.label }, filter.kind.ordinal) { filter = filter.copy(kind = SearchKind.entries[it]) }
        }
    }

    private fun choosePerson() = activity.app.repository.load({ store ->
        val chatId = filter.chatId
        if (chatId != null) store.sendersIn(chatId).map { SearchPerson(it, it) }
        else store.conversations().filter { !it.isPrivate && !it.isNotes && it.name.isNotEmpty() }.map { SearchPerson(it.name, if (it.isGroup) "" else it.name, it.id) }
    }) { people -> if (!activity.isDestroyed) activity.choosePerson(listOf(null, SearchPerson.ME) + people, palette) { filter = filter.copy(person = it) } }

    private fun chooseDate() {
        val today = LocalDate.now()
        val choices = listOf<Pair<String, LocalDate?>>("Any time" to null, "Today" to today, "Last 7 days" to today.minusDays(6), "Last 30 days" to today.minusDays(29), "This year" to today.withDayOfYear(1))
        activity.choose("When", choices.map { it.first } + listOf("Last year", "One day\u2026"), -1) { index ->
            when (index) {
                in choices.indices -> choices[index].let { (name, from) -> filter = filter.copy(since = from?.let(::startOfDay) ?: 0, until = Long.MAX_VALUE, dateLabel = if (from == null) "" else name) }
                choices.size -> show(today.withDayOfYear(1).minusYears(1), today.withDayOfYear(1), "${today.year - 1}")
                else -> activity.app.repository.load({ it.daysWithMessages(filter.chatId) }) { days ->
                    if (!activity.isDestroyed) activity.chooseDay(days, today) { show(it, it.plusDays(1), it.format(DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US))) }
                }
            }
        }
    }

    private fun show(from: LocalDate, until: LocalDate, name: String) { filter = filter.copy(since = startOfDay(from), until = startOfDay(until), dateLabel = name) }
}

/** A list with a field to narrow it down. Null is everyone. */
private fun Activity.choosePerson(people: List<SearchPerson?>, palette: Palette, onChosen: (SearchPerson?) -> Unit) {
    lateinit var dialog: Dialog
    val adapter = EntryAdapter(palette)
    fun show(typed: String) = adapter.show(people.filter { typed in foldForSearch(it?.label ?: "Anyone") }.map { person ->
        val name = person?.label ?: "Anyone"
        ListEntry(name, "", isSelected = false, drawAvatar = { app.avatars.show(it, name, app.settings.avatarColor(person?.chatId.orEmpty(), name), null) }) { dialog.dismiss(); onChosen(person) }
    })
    show("")
    val content = column().apply {
        addView(searchField(palette, "Name") { show(foldForSearch(it.text.toString().trim())) }, LinearLayout.LayoutParams(MATCH, WRAP).apply { setMargins(dp(16), 0, dp(16), dp(8)) })
        addView(RecyclerView(context).apply { layoutManager = LinearLayoutManager(context); this.adapter = adapter }, LinearLayout.LayoutParams(MATCH, dp(340)))
    }
    dialog = showDialog("From", content)
}
