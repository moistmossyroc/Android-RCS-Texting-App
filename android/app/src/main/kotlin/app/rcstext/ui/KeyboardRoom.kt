package app.rcstext.ui

import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsAnimation

/** Keeps the bottom of [content] free for the keyboard, frame by frame while it moves when [isSmooth]. */
class KeyboardRoom(private val content: View, private val isSmooth: Boolean) : WindowInsetsAnimation.Callback(DISPATCH_MODE_STOP) {
    /** Of whatever takes the keyboard's place at the bottom. The keyboard may cover that. */
    var panelHeight: () -> Int = { 0 }
    private var bars = 0
    private var keyboard = 0
    private var held = 0
    private var isMoving = false

    fun onInsets(insets: WindowInsets) {
        bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()).bottom
        if (!isMoving) keyboard = insets.getInsets(WindowInsets.Type.ime()).bottom
        apply()
    }

    /** The panel goes, and its room is kept until the keyboard has come up. */
    fun hold() {
        if (!isSmooth) return
        held = panelHeight() + bars
        content.postDelayed({ if (!isMoving) { held = 0; apply() } }, HOLD_MS)
    }

    private fun apply() {
        val bottom = maxOf(bars, keyboard - panelHeight(), held)
        if (bottom != content.paddingBottom) content.setPadding(0, content.paddingTop, 0, bottom)
    }

    private fun WindowInsetsAnimation.isKeyboard() = typeMask and WindowInsets.Type.ime() != 0

    override fun onPrepare(animation: WindowInsetsAnimation) { if (isSmooth && animation.isKeyboard()) isMoving = true }

    override fun onProgress(insets: WindowInsets, running: List<WindowInsetsAnimation>): WindowInsets {
        if (isMoving) { keyboard = insets.getInsets(WindowInsets.Type.ime()).bottom; apply() }
        return insets
    }

    override fun onEnd(animation: WindowInsetsAnimation) {
        if (!animation.isKeyboard()) return
        isMoving = false
        held = 0
        content.rootWindowInsets?.let(::onInsets)
    }

    private companion object { const val HOLD_MS = 500L }
}
