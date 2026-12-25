package app.rcstext.ui

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.os.Bundle
import android.os.CancellationSignal
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import app.rcstext.R
import app.rcstext.app
import app.rcstext.utils.EventLog

/** A screen that shows one chat. While that chat is locked, the screen closes. */
interface ShowsChat { val shownChatId: String? }

/**
 * Chats that only open with a fingerprint or the phone's PIN. An opened one closes again when the screen goes off, or
 * when the app was out of sight for a minute. This hides, it doesn't encrypt: the messages are stored like all others.
 */
object ChatLock : Application.ActivityLifecycleCallbacks {
    private const val GRACE_MS = 60_000L
    private const val METHODS = Authenticators.BIOMETRIC_STRONG or Authenticators.DEVICE_CREDENTIAL
    private val open = HashSet<String>()
    private var visible = 0
    private var hiddenAt = 0L
    private var isAsking = false

    fun start(app: Application) {
        app.registerActivityLifecycleCallbacks(this)
        app.registerReceiver(object : BroadcastReceiver() { override fun onReceive(context: Context, intent: Intent) = open.clear() }, IntentFilter(Intent.ACTION_SCREEN_OFF))
    }

    fun isLocked(context: Context, chatId: String): Boolean = chatId !in open && context.app.repository.isPrivate(chatId)
    fun open(chatId: String) { open += chatId }

    /** Android draws the question itself, no app can. [onOkay] runs only when it was answered right. */
    fun ask(activity: Activity, title: String, onOkay: () -> Unit) {
        if (isAsking) return
        if (activity.getSystemService(BiometricManager::class.java).canAuthenticate(METHODS) != BiometricManager.BIOMETRIC_SUCCESS) {
            return activity.showToast("Set up a fingerprint or screen lock on the phone first")
        }
        isAsking = true
        BiometricPrompt.Builder(activity).setTitle(title).setAllowedAuthenticators(METHODS).build()
            .authenticate(CancellationSignal(), activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { isAsking = false; onOkay() }
                override fun onAuthenticationError(code: Int, message: CharSequence) { isAsking = false; EventLog.add("a chat stayed locked ($code)") }
            })
    }

    override fun onActivityStarted(activity: Activity) {
        if (visible++ == 0 && SystemClock.elapsedRealtime() - hiddenAt > GRACE_MS) open.clear()
        val chatId = (activity as? ShowsChat)?.shownChatId ?: return
        activity.setRecentsScreenshotEnabled(!activity.app.repository.isPrivate(chatId))
        if (activity !is ThreadActivity && isLocked(activity, chatId)) activity.finish() // the chat below it asks
    }
    override fun onActivityStopped(activity: Activity) { if (--visible == 0) hiddenAt = SystemClock.elapsedRealtime() }
    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}

/** Covers a screen until its chat is unlocked. */
class LockCover(private val activity: Activity, private val chatId: String, private val onOpened: () -> Unit) {
    private var cover: View? = null

    /** True while nothing of the chat may be shown. */
    fun isClosed(): Boolean {
        if (!ChatLock.isLocked(activity, chatId)) { remove(); return false }
        if (cover == null) { add(); ask() }
        return true
    }

    private fun content(): View = activity.findViewById(android.R.id.content)

    private fun add() = with(activity) {
        val palette = currentPalette()
        content().visibility = View.INVISIBLE
        val view = column().apply {
            gravity = Gravity.CENTER
            setBackgroundColor(palette.background)
            addView(ImageView(context).apply { setImageResource(R.drawable.ic_lock); imageTintList = ColorStateList.valueOf(palette.highlight) }, LinearLayout.LayoutParams(dp(64), dp(64)))
            addView(label("This chat is locked", 20, palette.text).apply { gravity = Gravity.CENTER; setPadding(0, dp(14), 0, dp(4)) })
            addView(label("Tap to unlock", 15, palette.dimText).apply { gravity = Gravity.CENTER })
            setOnClickListener { ask() }
        }
        (window.decorView as FrameLayout).addView(view, FrameLayout.LayoutParams(MATCH, MATCH))
        cover = view
    }

    private fun ask() = ChatLock.ask(activity, "Open the locked chat") { ChatLock.open(chatId); remove(); onOpened() }

    private fun remove() {
        val shown = cover ?: return
        (shown.parent as? FrameLayout)?.removeView(shown)
        cover = null
        content().visibility = View.VISIBLE
    }
}

/** Asks before the lock comes off, and also before it goes on, so nobody locks a chat they then can't open. */
fun Activity.changeLock(chatIds: List<String>, isLocked: Boolean, onDone: () -> Unit) = ChatLock.ask(this, if (isLocked) "Lock with this" else "Remove the lock") {
    chatIds.forEach(ChatLock::open)
    app.repository.setPrivate(chatIds, isLocked)
    if (isLocked) app.notifier.bubbles.forget(chatIds)
    showToast(if (isLocked) "Locked. It closes when the screen goes off." else "Lock removed")
    onDone()
}
