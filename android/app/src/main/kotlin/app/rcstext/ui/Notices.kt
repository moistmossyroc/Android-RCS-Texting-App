package app.rcstext.ui

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import java.lang.ref.WeakReference

/** Short messages in the app's own look, sliding up from below. One that is shown while its screen closes moves on to the next screen. */
object Notices : Application.ActivityLifecycleCallbacks {
    private const val SHOWN_MS = 2400L
    private const val SHOWN_WITH_ACTION_MS = 5000L // the repository waits a little longer than this
    private var action: Pair<String, () -> Unit>? = null
    private var view: View? = null
    private var host = WeakReference<Activity>(null)
    private var text = ""
    private var endsAt = 0L

    fun show(activity: Activity, message: String, button: Pair<String, () -> Unit>? = null) {
        text = message
        action = button
        endsAt = SystemClock.uptimeMillis() + if (button == null) SHOWN_MS else SHOWN_WITH_ACTION_MS
        display(activity)
    }

    private fun display(activity: Activity) = with(activity) {
        remove()
        val palette = currentPalette()
        val root = window.decorView as FrameLayout
        val insets = root.rootWindowInsets
        val below = maxOf(insets?.getInsets(WindowInsets.Type.systemBars())?.bottom ?: 0, insets?.getInsets(WindowInsets.Type.ime())?.bottom ?: 0)
        val button = action
        val content = label(text, 15, palette.text)
        val notice = row().apply {
            addView(content)
            if (button != null) addView(label(button.first, 15, palette.highlight).apply { setPadding(dp(22), dp(4), dp(4), dp(4)) })
            if (button != null) setOnClickListener { remove(); endsAt = 0; button.second() }
            background = roundedShape(if (palette.isLight) -1 else 0xFF2B2B2B.toInt(), dp(14).toFloat()).apply { setStroke(dp(1), palette.highlight) }
            setPadding(dp(18), dp(12), dp(18), dp(12))
            content.maxWidth = (resources.displayMetrics.widthPixels * 0.86f).toInt()
            elevation = dp(10).toFloat()
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            alpha = 0f
            translationY = dp(28).toFloat()
        }
        root.addView(notice, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = below + dp(84) })
        notice.animate().alpha(1f).translationY(0f).setDuration(200).setInterpolator(DecelerateInterpolator()).start()
        notice.postDelayed({
            notice.animate().alpha(0f).translationY(dp(16).toFloat()).setDuration(160).withEndAction { if (view === notice) remove() }.start()
        }, (endsAt - SystemClock.uptimeMillis()).coerceAtLeast(600))
        view = notice
        host = WeakReference(activity)
    }

    private fun remove() {
        view?.let { (it.parent as? FrameLayout)?.removeView(it) }
        view = null
    }

    override fun onActivityResumed(activity: Activity) {
        val before = host.get() ?: return
        if (before !== activity && (before.isFinishing || before.isDestroyed) && SystemClock.uptimeMillis() < endsAt) activity.window.decorView.post { display(activity) }
    }

    override fun onActivityDestroyed(activity: Activity) { if (host.get() === activity) remove() }
    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
}

fun Activity.showToast(text: String) = Notices.show(this, text)
fun Activity.showToast(text: String, button: String, onButton: () -> Unit) = Notices.show(this, text, button to onButton)
