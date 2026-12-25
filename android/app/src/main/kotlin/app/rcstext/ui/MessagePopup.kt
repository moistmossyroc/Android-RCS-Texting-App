package app.rcstext.ui

import android.app.Activity
import android.view.Gravity
import android.view.View
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupWindow
import app.rcstext.R
import app.rcstext.app

/** [icon] 0 shows the name instead. */
class PopupAction(val icon: Int, val name: String, val onClick: () -> Unit)

/** The strip that appears right at a tapped message: emojis to react with, and below them what can be done with it. */
class MessagePopup(private val activity: Activity, private val palette: Palette) {
    private var window: PopupWindow? = null
    private val tone = activity.app.settings.skinTone

    fun close() { window?.dismiss(); window = null }

    /** [onReact] is null when this message can't take a reaction. */
    fun show(message: View, list: View, isIncoming: Boolean, mine: String?, onReact: ((String) -> Unit)?, actions: List<PopupAction>) = with(activity) {
        close()
        val popup = PopupWindow(this)
        fun closing(action: () -> Unit) = { popup.dismiss(); action() }
        val content = column().apply {
            background = roundedShape(if (palette.isLight) -1 else 0xFF424242.toInt(), dp(10).toFloat())
            setPadding(dp(6), dp(2), dp(6), dp(2))
            if (onReact != null) {
                addView(row().apply {
                    val shown = (listOfNotNull(mine) + REACTIONS.map(tone::applyTo)).distinct().take(REACTIONS.size)
                    shown.forEach { emoji -> addView(emojiButton(emoji, emoji == mine, closing { onReact(emoji) }), LinearLayout.LayoutParams(dp(39), dp(39))) }
                    addView(iconButton(R.drawable.ic_new_reaction, "More emojis", palette.text, closing { chooseEmoji(onReact) }), LinearLayout.LayoutParams(dp(39), dp(44)))
                })
                addView(View(context).apply { setBackgroundColor(0x33808080) }, LinearLayout.LayoutParams(MATCH, dp(1)))
            }
            addView(HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(row().apply {
                actions.forEach { action ->
                    val onClick = closing(action.onClick)
                    if (action.icon != 0) addView(iconButton(action.icon, action.name, palette.text, onClick), LinearLayout.LayoutParams(dp(42), dp(44)))
                    else addView(label(action.name.uppercase(), 14, palette.text).apply {
                        gravity = Gravity.CENTER
                        background = rippleRow(palette)
                        setPadding(dp(10), 0, dp(10), 0)
                        setOnClickListener { onClick() }
                    }, LinearLayout.LayoutParams(WRAP, dp(44)))
                }
            }) })
        }
        popup.contentView = content
        popup.setBackgroundDrawable(null)
        popup.elevation = dp(8).toFloat()
        popup.isFocusable = true // so Back closes the strip and not the chat
        popup.inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
        popup.isOutsideTouchable = true
        popup.animationStyle = R.style.DialogMotion
        content.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        popup.width = minOf(content.measuredWidth, list.width - dp(12)) // the rest of the buttons can be scrolled to
        popup.height = content.measuredHeight
        val at = IntArray(2).also(message::getLocationInWindow)
        val area = IntArray(2).also(list::getLocationInWindow).also { it[1] += list.paddingTop } // the list may start behind the bar
        val gap = dp(6)
        val above = at[1] - popup.height - gap
        val below = at[1] + message.height + gap
        val lowest = area[1] + list.height - list.paddingTop - popup.height - gap
        // A bubble taller than the screen leaves no room above or below, so then it goes on top of it.
        val y = if (above >= area[1]) above else if (below <= lowest) below else area[1] + (list.height - popup.height) / 2
        val x = if (isIncoming) at[0] + dp(4) else at[0] + message.width - popup.width - dp(4)
        popup.showAtLocation(list, Gravity.NO_GRAVITY, x.coerceIn(dp(6), maxOf(dp(6), list.width - popup.width - dp(6))), y)
        this@MessagePopup.window = popup
    }

    private fun emojiButton(emoji: String, isMine: Boolean, onClick: () -> Unit) = activity.label(emoji, 22, palette.text).apply {
        gravity = Gravity.CENTER
        if (isMine) background = ovalShape(palette.highlight and 0x00FFFFFF or 0x66000000)
        contentDescription = if (isMine) "$emoji, tap to take back" else emoji
        setOnClickListener { onClick() }
    }

    private fun chooseEmoji(onReact: (String) -> Unit) = with(activity) {
        lateinit var dialog: android.app.Dialog
        val grid = GridLayout(this).apply { columnCount = 7; setPadding(dp(14), 0, dp(14), 0) }
        MORE_EMOJIS.split(' ').map(tone::applyTo).forEach { emoji ->
            grid.addView(emojiButton(emoji, false) { dialog.dismiss(); onReact(emoji) }, android.view.ViewGroup.LayoutParams(dp(40), dp(44)))
        }
        dialog = showDialog("React", grid)
    }

    private companion object {
        val REACTIONS = listOf("\uD83D\uDC4D", "\u2764\uFE0F", "\uD83D\uDE02", "\uD83D\uDE2E", "\uD83D\uDE22", "\uD83D\uDE20", "\uD83D\uDC4E")
        const val MORE_EMOJIS = "😀 😁 🤣 😊 😍 😘 🥰 😎 🤔 🙄 😴 🤯 😱 😭 😡 🤬 🥳 🥺 😅 😉 😏 🤷 🤦 🙏 👏 🙌 💪 👀 👌 🤞 ✌️ 🤝 👋 🖕 💯 🔥 ✨ 🎉 🎂 💔 💕 💀 🤡 💩 👻 🍻 ☕ ✅ ❌ ❓ ‼️ 😬 🫡 🫠 🤗 😇"
    }
}
