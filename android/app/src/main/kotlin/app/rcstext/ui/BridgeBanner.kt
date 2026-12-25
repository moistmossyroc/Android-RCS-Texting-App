package app.rcstext.ui

import android.app.Activity
import android.content.Intent
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import app.rcstext.app
import app.rcstext.utils.BridgeProblem

private const val PROBLEM_COLOR = 0xFFD32F2F.toInt()
private const val GOOGLE_MESSAGES = "com.google.android.apps.messaging"

/** Red, and it stays until the connection works again. */
class BridgeBanner(private val activity: Activity) {
    private val title = activity.label("", 15, -1)
    private val advice = activity.label("", 13, -1)
    private val fix = activity.label("", 14, -1).apply {
        gravity = Gravity.CENTER
        setPadding(activity.dp(14), activity.dp(8), activity.dp(14), activity.dp(8))
        background = roundedShape(0x33000000, activity.dp(16).toFloat())
    }
    val view: View = activity.row().apply {
        setPadding(activity.dp(16), activity.dp(10), activity.dp(12), activity.dp(10))
        setBackgroundColor(PROBLEM_COLOR)
        visibility = View.GONE
        addView(activity.column().apply { addView(title); addView(advice) }, stretch())
        addView(fix, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = activity.dp(12) })
    }

    fun show(problem: BridgeProblem?) {
        view.visibility = if (problem == null) View.GONE else View.VISIBLE
        if (problem == null) return
        title.text = problem.title
        advice.text = problem.advice
        fix.text = problem.fix
        view.setOnClickListener { activity.fixBridge(problem) }
    }
}

fun Activity.fixBridge(problem: BridgeProblem) {
    when (problem) {
        BridgeProblem.SIGNED_OUT -> startActivity(Intent(this, SetupActivity::class.java))
        BridgeProblem.NO_ALERT_ACCESS -> openSafely(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        BridgeProblem.NOT_ANSWERING -> packageManager.getLaunchIntentForPackage(GOOGLE_MESSAGES)?.let(::openSafely) ?: showToast("Google Messages isn't installed")
        BridgeProblem.NOT_CONNECTING -> { app.repository.reconnect(); showToast("Trying again") }
    }
}
