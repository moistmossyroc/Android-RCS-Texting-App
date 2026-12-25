package app.rcstext.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout

/** The page behind the arrow doesn't slide in from the side: it rolls down over the chat, and back up. The window is see-through. */
class RollDown(private val activity: Activity) {
    private var progress = 0f
    private var isOpening = true
    private var running: ValueAnimator? = null
    private var draw: (Float) -> Unit = {}

    /** For a page Android rebuilt: it was already open. */
    fun skipOpening() { progress = 1f; isOpening = false }

    /** The picture and name in [nameRow] grow out of the chat's header, and [arrow] turns around. [button] grows last. */
    fun open(header: ViewGroup, nameRow: ViewGroup, arrow: View, button: View?) {
        val root = (activity.findViewById<FrameLayout>(android.R.id.content)).getChildAt(0) as ViewGroup
        draw = { at -> drawFrame(at, root, header, nameRow, arrow); button?.apply { scaleX = at * at; scaleY = at * at } }
        if (!isOpening) return draw(progress)
        isOpening = false
        root.clipBounds = Rect() // nothing yet, until the sizes are known
        root.post { animateTo(1f) {} }
    }

    fun close(onClosed: () -> Unit) {
        if (progress == 0f) return onClosed()
        animateTo(0f, onClosed)
    }

    private fun animateTo(target: Float, onEnd: () -> Unit) {
        running?.cancel()
        running = ValueAnimator.ofFloat(progress, target).apply {
            duration = DURATION_MS
            interpolator = PathInterpolator(0.3f, 0f, 0.2f, 1f)
            addUpdateListener { progress = it.animatedValue as Float; draw(progress) }
            addListener(object : AnimatorListenerAdapter() {
                private var isCancelled = false
                override fun onAnimationCancel(animation: Animator) { isCancelled = true }
                override fun onAnimationEnd(animation: Animator) { if (!isCancelled) onEnd() }
            })
            start()
        }
    }

    private fun drawFrame(at: Float, root: ViewGroup, header: ViewGroup, nameRow: ViewGroup, arrow: View) {
        val isOpen = at == 1f
        val top = header.bottom
        root.clipBounds = if (isOpen) null else Rect(0, 0, root.width, top + ((root.height - top) * at).toInt())
        // The name row starts out where the chat's header has it, so it must be allowed to draw above its own place.
        var parent: ViewGroup? = nameRow.parent as? ViewGroup
        while (parent != null && parent !== root.parent) { parent.clipChildren = isOpen; parent = parent.parent as? ViewGroup }
        val density = root.resources.displayMetrics.density
        nameRow.translationY = -(header.height + nameRow.height) / 2f * (1 - at)
        nameRow.getChildAt(0).apply {
            val small = 34f / 54f
            scaleX = small + (1 - small) * at
            scaleY = scaleX
            translationX = 18 * density * (1 - at)
        }
        nameRow.getChildAt(1).translationX = 8 * density * (1 - at)
        for (index in 1 until header.childCount) header.getChildAt(index).takeIf { it !== arrow }?.alpha = at
        arrow.rotation = 180 * at
    }

    private companion object { const val DURATION_MS = 220L }
}

/** Without Android's own slide between two screens. The newer call needs Android 14. */
@Suppress("DEPRECATION")
fun Activity.noTransition() = overridePendingTransition(0, 0)
