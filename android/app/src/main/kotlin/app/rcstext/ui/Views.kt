package app.rcstext.ui

import android.app.Activity
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import app.rcstext.R
import app.rcstext.app
import app.rcstext.utils.barColorAt
import app.rcstext.utils.gradientColors

const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

fun Context.dp(value: Int): Int = Math.round(value * resources.displayMetrics.density)

fun Context.column(): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
fun Context.row(): LinearLayout = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
fun stretch(): LinearLayout.LayoutParams = LinearLayout.LayoutParams(0, WRAP, 1f)

fun Context.label(content: CharSequence, sizeSp: Int, color: Int, singleLine: Boolean = false): TextView =
    TextView(this).apply {
        text = content
        textSize = sizeSp.toFloat()
        setTextColor(color)
        typeface = app.settings.typeface()
        if (singleLine) { isSingleLine = true; ellipsize = TextUtils.TruncateAt.END }
    }

fun Context.progressBar(palette: Palette): ProgressBar =
    ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 100
        progressTintList = ColorStateList.valueOf(palette.accent)
        setPadding(dp(16), 0, dp(16), dp(8))
    }

fun roundedShape(color: Int, radius: Float): GradientDrawable =
    GradientDrawable().apply { setColor(color); cornerRadius = radius }

fun ovalShape(color: Int): GradientDrawable =
    GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }

/** How strong all gradients are. Kept here by AppSettings, so that drawing a bar needs no settings. */
@Volatile var gradientAmount = 1f

/** The time of the day bars take their light from, in minutes. -1: they always look the same. Kept here like [gradientAmount]. */
@Volatile var barMinutes = -1

/** The colors of a bar that doesn't fade, left to right. */
fun barColors(color: Int): IntArray = gradientColors(barColorNow(color), gradientAmount)
fun barColorNow(color: Int): Int = if (barMinutes < 0) color else barColorAt(color, barMinutes)

/** For bars that don't fade (see [barBackground]) and for cards. It only changes from left to right, so bars and headers stacked on each other show no seam. */
fun barGradient(color: Int): GradientDrawable = GradientDrawable(
    GradientDrawable.Orientation.LEFT_RIGHT, barColors(color),
)

/** [barGradient] that melts into [background] at the bottom. Text belongs in the upper [solidShare]. */
fun fadingGradient(color: Int, background: Int, solidShare: Float): LayerDrawable {
    val steps = 8
    val alphas = List(steps + 1) { step -> (step / steps.toFloat()).let { it * it * (3 - 2 * it) } } // soft at both ends
    val fade = GradientDrawable().apply {
        orientation = GradientDrawable.Orientation.TOP_BOTTOM
        setColors(
            alphas.map { background and 0x00FFFFFF or (Math.round(it * 255) shl 24) }.toIntArray(),
            FloatArray(steps + 1) { solidShare + (1 - solidShare) * it / steps },
        )
    }
    return LayerDrawable(arrayOf(barGradient(color), fade))
}

/** For round buttons. */
fun ovalGradient(color: Int): GradientDrawable =
    GradientDrawable(GradientDrawable.Orientation.TL_BR, gradientColors(color, gradientAmount).reversedArray()).apply { shape = GradientDrawable.OVAL }

fun rippleRow(palette: Palette): RippleDrawable =
    RippleDrawable(ColorStateList.valueOf(palette.accent and 0x33FFFFFF), null, roundedShape(-1, 0f))

/**
 * Lays out [toolbar] over [content], under the status bar and above the keyboard. [list] shows through the bar when the user
 * wants that. [barParts] belong to the bar, see [BarSpan].
 */
fun Activity.setScreen(palette: Palette, toolbar: View, content: ViewGroup, list: RecyclerView? = null, hasTallTitle: Boolean = false, barParts: List<View> = emptyList()): KeyboardRoom {
    val frosted = list?.takeIf { app.settings.frostedBars }?.let { FrostedScreen(this, palette, toolbar, content, it, hasTallTitle) }
    val root = frosted ?: column().apply {
        addView(toolbar, LinearLayout.LayoutParams(MATCH, dp(56)))
        addView(content, LinearLayout.LayoutParams(MATCH, 0, 1f))
    }
    val span = BarSpan(root)
    if (frosted == null) root.background = barBackground(palette.accent, palette.background, span, root) else frosted.span = span
    barParts.forEach { it.joinBar(span, palette) }
    root.setTag(R.id.bar_span, span)
    content.setBackgroundColor(palette.background)
    val room = KeyboardRoom(content, app.settings.smoothMotion)
    root.setWindowInsetsAnimationCallback(room)
    root.setOnApplyWindowInsetsListener { _, insets ->
        val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        root.setPadding(bars.left, if (frosted == null) bars.top else 0, bars.right, 0)
        frosted?.setStatusBar(bars.top)
        span.barHeight = bars.top + dp(56)
        room.onInsets(insets)
        WindowInsets.CONSUMED
    }
    setContentView(root)
    val lightStatus = if (palette.onAccent != -1) WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS else 0
    val lightNavigation = if (palette.isLight) WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS else 0
    window.insetsController?.setSystemBarsAppearance(
        lightStatus or lightNavigation,
        WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
    )
    return room
}

/** Makes a view right below the bar a part of it. */
fun View.joinBar(span: BarSpan, palette: Palette) {
    background = barBackground(palette.accent, palette.background, span, this)
    span.add(this)
}

/** The one [setScreen] made for the screen this is on. */
fun View.findSpan(): BarSpan? = generateSequence(this) { it.parent as? View }.firstNotNullOfOrNull { it.getTag(R.id.bar_span) as? BarSpan }

fun AppSettings.typeface(): Typeface = typefaces.of(textFont, emojiStyle)

/** Buttons are icons. Their name shows when one is held, and is read out by screen readers. */
fun Context.toolbar(palette: Palette, title: CharSequence, vararg actions: BarAction): LinearLayout = row().apply {
    setPadding(dp(16), 0, dp(4), 0)
    addView(label(title, 20, palette.onAccent, singleLine = true), stretch())
    actions.forEach { addView(iconButton(it.icon, it.description, palette.onAccent, it.onClick), LinearLayout.LayoutParams(dp(46), MATCH)) }
}

/** A toolbar with a back arrow, for every screen except the first. */
fun Activity.pageToolbar(palette: Palette, title: CharSequence, vararg actions: BarAction): LinearLayout =
    toolbar(palette, title, *actions).apply {
        setPadding(0, 0, dp(4), 0)
        addView(iconButton(R.drawable.ic_back, "Back", palette.onAccent) { finish() }, 0, LinearLayout.LayoutParams(dp(48), MATCH))
    }

fun Context.iconButton(icon: Int, description: String, color: Int, onClick: () -> Unit): ImageView = ImageView(this).apply {
    setImageResource(icon)
    imageTintList = ColorStateList.valueOf(color)
    scaleType = ImageView.ScaleType.CENTER
    contentDescription = description
    tooltipText = description
    background = RippleDrawable(ColorStateList.valueOf(color and 0x33FFFFFF), null, null)
    setOnClickListener { onClick() }
}

fun Context.searchField(palette: Palette, hintText: String, onTyped: (EditText) -> Unit): EditText = EditText(this).apply {
    hint = hintText
    textSize = 17f
    isSingleLine = true
    setTextColor(palette.text)
    setHintTextColor(palette.dimText)
    background = roundedShape(palette.surface, dp(22).toFloat())
    setPadding(dp(16), dp(10), dp(16), dp(10))
    whenTyped { onTyped(this) }
}

fun EditText.whenTyped(listener: (Editable) -> Unit) = addTextChangedListener(object : TextWatcher {
    override fun beforeTextChanged(text: CharSequence, start: Int, count: Int, after: Int) = Unit
    override fun onTextChanged(text: CharSequence, start: Int, before: Int, count: Int) = Unit
    override fun afterTextChanged(text: Editable) = listener(text)
})

