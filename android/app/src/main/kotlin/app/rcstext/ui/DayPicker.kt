package app.rcstext.ui

import android.app.Activity
import android.app.Dialog
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import app.rcstext.R
import app.rcstext.app
import app.rcstext.utils.monthGrid
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A month at a time. Only [days] can be picked, and the arrows skip months without any. */
fun Activity.chooseDay(days: Set<LocalDate>, start: LocalDate, onChosen: (LocalDate) -> Unit) {
    val palette = currentPalette()
    val months = days.map(YearMonth::from).distinct().sorted()
    if (months.isEmpty()) return showToast("No messages yet")
    lateinit var dialog: Dialog
    val page = column().apply { setPadding(dp(12), 0, dp(12), dp(4)) }

    fun show(index: Int) {
        val month = months[index]
        page.removeAllViews()
        fun arrow(name: String, target: Int) = iconButton(R.drawable.ic_back, name, palette.text) { show(target) }.apply {
            if (target > index) rotation = 180f
            isEnabled = target in months.indices
            alpha = if (isEnabled) 1f else 0.25f
        }
        page.addView(row().apply {
            addView(arrow("Earlier", index - 1), LinearLayout.LayoutParams(dp(44), dp(44)))
            addView(label(month.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.US)), 18, palette.highlight).apply {
                gravity = Gravity.CENTER
                contentDescription = "$text, choose a year"
                background = rippleRow(palette)
                setPadding(0, dp(10), 0, dp(10))
                setOnClickListener {
                    val years = months.map { it.year }.distinct().reversed()
                    choose("Year", years.map { "$it" }, years.indexOf(month.year)) { year -> show(months.indexOfFirst { it.year == years[year] }) }
                }
            }, stretch())
            addView(arrow("Later", index + 1), LinearLayout.LayoutParams(dp(44), dp(44)))
        })
        page.addView(row().apply { "SMTWTFS".forEach { addView(label("$it", 13, palette.dimText).apply { gravity = Gravity.CENTER }, stretch()) } })
        monthGrid(month).chunked(7).forEach { week ->
            page.addView(row().apply { week.forEach { day -> addView(dayCell(day, day in days, day == start, palette) { dialog.dismiss(); onChosen(it) }, LinearLayout.LayoutParams(0, dp(42), 1f)) } })
        }
    }
    show(months.indexOf(YearMonth.from(start)).takeIf { it >= 0 } ?: months.lastIndex)
    dialog = showDialog("Go to a date", page)
}

private fun Activity.dayCell(day: LocalDate?, hasMessages: Boolean, isStart: Boolean, palette: Palette, onClick: (LocalDate) -> Unit): View =
    label(day?.dayOfMonth?.toString().orEmpty(), 16, if (isStart) palette.onAccent else if (hasMessages) palette.text else palette.dimText).apply {
        gravity = Gravity.CENTER
        if (day == null || !hasMessages) { alpha = 0.45f; return@apply }
        typeface = Typeface.create(app.settings.typeface(), Typeface.BOLD)
        background = if (isStart) CenteredCircle(palette.accent) else rippleRow(palette)
        setOnClickListener { onClick(day) }
    }
