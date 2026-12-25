package app.rcstext.ui

import android.app.Activity
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.view.View
import app.rcstext.utils.fullTime
import app.rcstext.utils.sendLaterChoices
import app.rcstext.utils.wheelDays
import app.rcstext.utils.wheelTime
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** Picks a preset or any date and time. */
fun Activity.chooseSendTime(onChosen: (Long) -> Unit) = chooseTime("Send later", onChosen)

fun Activity.chooseTime(title: String, onChosen: (Long) -> Unit) {
    val palette = currentPalette()
    val choices = sendLaterChoices(System.currentTimeMillis()) + ("Custom date & time" to 0L)
    choosePreviewed(title, choices, null, { (name, time) ->
        column().apply {
            addView(label(name, 17, palette.text))
            if (time > 0) addView(label(fullTime(time), 13, palette.dimText))
        }
    }) { (_, time) -> if (time > 0) onChosen(time) else pickDateAndTime(title, onChosen) }
}

private const val DAYS_AHEAD = 366

/** Four wheels: day, hour, minute, AM or PM. The line above them always says what that comes down to. */
private fun Activity.pickDateAndTime(title: String, onChosen: (Long) -> Unit) {
    val palette = currentPalette()
    val today = LocalDate.now()
    val start = LocalDateTime.now().plusHours(1)
    val summary = label("", 17, palette.highlight).apply { gravity = Gravity.CENTER; setPadding(dp(12), 0, dp(12), dp(8)) }
    lateinit var wheels: List<WheelPicker>
    fun time() = wheelTime(today, wheels[0].chosen, wheels[1].chosen, wheels[2].chosen, wheels[3].chosen == 1, ZoneId.systemDefault())
    fun show() { summary.text = if (time() <= System.currentTimeMillis()) "That time has already passed" else fullTime(time()) }
    fun wheel(names: List<String>, first: Int) = WheelPicker(this, palette, names, first) { show() }
    wheels = listOf(
        wheel(wheelDays(today, DAYS_AHEAD), start.toLocalDate().toEpochDay().minus(today.toEpochDay()).toInt()),
        wheel(List(12) { if (it == 0) "12" else "$it" }, start.hour % 12),
        wheel(List(60) { "%02d".format(it) }, start.minute),
        wheel(listOf("AM", "PM"), start.hour / 12),
    )
    show()
    val frame = FrameLayout(this).apply {
        addView(View(context).apply { background = roundedShape(palette.surface, dp(10).toFloat()) }, FrameLayout.LayoutParams(MATCH, dp(WheelPicker.ROW_DP), Gravity.CENTER))
        addView(row().apply {
            wheels.zip(listOf(2.2f, 1f, 1f, 1f)).forEach { (wheel, width) -> addView(wheel, LinearLayout.LayoutParams(0, dp(WheelPicker.ROW_DP * WheelPicker.ROWS), width)) }
        })
    }
    val content = column().apply { setPadding(dp(14), 0, dp(14), dp(8)); addView(summary); addView(frame) }
    showDialog(title, content) { if (time() <= System.currentTimeMillis()) showToast("That time has already passed") else onChosen(time()) }
}
