package app.rcstext.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import app.rcstext.R
import app.rcstext.utils.VIBRATION_PRESETS
import app.rcstext.utils.Vibration
import app.rcstext.utils.readableTextColor
import app.rcstext.utils.tappedVibration
import app.rcstext.utils.vibrationName

private const val LONGEST_HOLD_MS = 5_000L
private const val LONGEST_PATTERN_MS = 10_000L

// As media, so trying one out also works while the phone is on silent.
private val TRY_OUT = VibrationAttributes.createForUsage(VibrationAttributes.USAGE_MEDIA)
private fun Context.vibrator(): Vibrator = getSystemService(VibratorManager::class.java).defaultVibrator

private fun Context.tryOut(vibration: Vibration) {
    vibrator().cancel()
    if (vibration.isPattern) vibrator().vibrate(VibrationEffect.createWaveform(vibration.timings.orEmpty().toLongArray(), -1), TRY_OUT)
}

/** Draws a vibration as bars on a line of time. While it plays, the bars light up along with it. */
private class RhythmView(context: Context, color: Int) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    private var playing: ValueAnimator? = null
    private var playedMs = Float.MAX_VALUE
    var vibration = Vibration.NONE
        set(value) { field = value; stop() }

    fun play() {
        stop()
        val length = vibration.timings.orEmpty().sum()
        if (length == 0L) return
        playing = ValueAnimator.ofFloat(0f, length.toFloat()).apply {
            duration = length
            interpolator = LinearInterpolator()
            addUpdateListener { playedMs = it.animatedValue as Float; invalidate() }
            doOnEnd { playedMs = Float.MAX_VALUE; invalidate() }
            start()
        }
    }

    fun stop() { playing?.cancel(); playing = null; playedMs = Float.MAX_VALUE; invalidate() }

    override fun onDetachedFromWindow() { stop(); super.onDetachedFromWindow() }

    override fun onDraw(canvas: Canvas) {
        val timings = vibration.timings.orEmpty()
        val scale = width / maxOf(timings.sum(), SHOWN_MS).toFloat()
        var startMs = 0L
        timings.forEachIndexed { index, length ->
            if (index % 2 == 1) {
                paint.alpha = if (startMs <= playedMs) 255 else 70
                val left = startMs * scale
                canvas.drawRoundRect(left, 0f, left + maxOf(length * scale, height / 3f), height.toFloat(), height / 6f, height / 6f, paint)
            }
            startMs += length
        }
    }

    private companion object { const val SHOWN_MS = 1_800L }
}

private fun ValueAnimator.doOnEnd(action: () -> Unit) = addListener(object : AnimatorListenerAdapter() {
    override fun onAnimationEnd(animation: Animator) = action()
})

private class VibrationOption(val name: String, val vibration: Vibration?)

/** A tap plays an option and marks it, SAVE keeps it. With [canFollow], a chat can also use whatever the other chats use: that is null. */
fun Activity.chooseVibration(current: Vibration?, canFollow: Boolean, onChosen: (Vibration?) -> Unit) {
    val palette = currentPalette()
    val own = current?.takeIf { it !in VIBRATION_PRESETS.values }
    val options = buildList {
        if (canFollow) add(VibrationOption("Same as Other Chats", null))
        VIBRATION_PRESETS.forEach { (name, vibration) -> add(VibrationOption(name, vibration)) }
        if (own != null) add(VibrationOption("My Own", own))
    }
    var chosen = options.firstOrNull { it.vibration == current } ?: options.first()
    lateinit var dialog: Dialog
    val rows = column().apply { setPadding(dp(8), 0, dp(8), 0) }
    val marks = mutableListOf<() -> Unit>()
    options.forEach { option ->
        val name = label(option.name, 17, palette.text)
        val icon = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER }
        val rhythm = RhythmView(this, palette.highlight).apply { vibration = option.vibration ?: Vibration.NONE }
        val row = row().apply {
            minimumHeight = dp(50)
            setPadding(dp(8), 0, dp(14), 0)
            addView(icon, LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(14) })
            addView(name, stretch())
            if (option.vibration?.isPattern == true) addView(rhythm, LinearLayout.LayoutParams(dp(104), dp(16)))
        }
        fun mark() {
            val isChosen = option === chosen
            row.background = if (isChosen) roundedShape(palette.highlight and 0x00FFFFFF or 0x2E000000, dp(12).toFloat()) else null
            name.setTextColor(if (isChosen) palette.highlight else palette.text)
            icon.setImageResource(if (isChosen) R.drawable.ic_done else if (option.vibration?.isPattern == true) R.drawable.ic_try else 0)
            icon.imageTintList = ColorStateList.valueOf(if (isChosen) readableTextColor(palette.highlight) else palette.highlight)
            icon.background = ovalShape(if (isChosen) palette.highlight else palette.highlight and 0x00FFFFFF or 0x24000000)
        }
        marks += ::mark
        row.setOnClickListener {
            chosen = option
            marks.forEach { it() }
            option.vibration?.let(::tryOut) ?: vibrator().cancel()
            rhythm.play()
        }
        mark()
        rows.addView(row, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(2) })
    }
    rows.addView(row().apply {
        minimumHeight = dp(50)
        setPadding(dp(8), 0, dp(14), 0)
        background = rippleRow(palette)
        addView(ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER
            setImageResource(R.drawable.ic_new)
            imageTintList = ColorStateList.valueOf(palette.highlight)
        }, LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(14) })
        addView(label(if (own == null) "Tap Your Own\u2026" else "Tap a New One\u2026", 17, palette.text), stretch())
        setOnClickListener { dialog.dismiss(); tapVibration(own ?: Vibration.NONE, onChosen) }
    }, LinearLayout.LayoutParams(MATCH, WRAP))
    dialog = showDialog("Vibration", ScrollView(this).apply { addView(rows) }, okayText = "SAVE") { onChosen(chosen.vibration) }
    dialog.setOnDismissListener { vibrator().cancel() }
}

/** A pad that vibrates while it is held. The rhythm tapped on it becomes the vibration. */
@SuppressLint("ClickableViewAccessibility")
private fun Activity.tapVibration(start: Vibration, onChosen: (Vibration) -> Unit) {
    val palette = currentPalette()
    val moments = mutableListOf<Long>()
    var made = start
    val rhythm = RhythmView(this, palette.highlight).apply { vibration = start }
    val pad = label("Tap or hold your rhythm here", 17, palette.onAccent).apply {
        gravity = Gravity.CENTER
        background = barGradient(palette.accent).apply { cornerRadius = dp(16).toFloat() }
    }
    pad.setOnTouchListener { view, touch ->
        val now = SystemClock.uptimeMillis()
        val isDown = moments.size % 2 == 1
        when (touch.actionMasked) {
            MotionEvent.ACTION_DOWN -> if (moments.isEmpty() || now - moments.first() < LONGEST_PATTERN_MS) {
                moments += now
                view.alpha = 0.7f
                vibrator().vibrate(VibrationEffect.createOneShot(LONGEST_HOLD_MS, VibrationEffect.DEFAULT_AMPLITUDE), TRY_OUT)
            } else showToast("That's as long as it gets. Start over to change it.")
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (isDown) {
                vibrator().cancel()
                moments += now
                view.alpha = 1f
                made = tappedVibration(moments)
                rhythm.vibration = made
            }
        }
        true
    }
    fun button(name: String, onClick: () -> Unit) = label(name, 15, palette.text).apply {
        gravity = Gravity.CENTER
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = rippleRow(palette)
        setOnClickListener { onClick() }
    }
    val content = column().apply {
        setPadding(dp(20), 0, dp(20), dp(4))
        addView(pad, LinearLayout.LayoutParams(MATCH, dp(150)))
        addView(rhythm, LinearLayout.LayoutParams(MATCH, dp(18)).apply { topMargin = dp(16); bottomMargin = dp(8) })
        addView(row().apply {
            addView(button("Play") { tryOut(made); rhythm.play() }, stretch())
            addView(button("Start Over") { moments.clear(); made = Vibration.NONE; rhythm.vibration = made; vibrator().cancel() }, stretch())
        })
    }
    val dialog = showDialog("Tap Your Own", content) { if (made.isPattern) onChosen(made) else showToast("Nothing tapped, so nothing changed") }
    dialog.setOnDismissListener { vibrator().cancel() }
}

fun chatVibrationName(vibration: Vibration?): String = vibration?.let(::vibrationName) ?: "Same as Others"
