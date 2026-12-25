package app.rcstext.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.TextView
import app.rcstext.app
import app.rcstext.bridge.BridgeProtocol
import app.rcstext.utils.EventLog
import org.json.JSONTokener

/**
 * Google's own sign-in page. We never see the password: once Google sends the browser on to Messages, this takes
 * the resulting cookies and a one-time token and gives both to the bridge.
 */
class GoogleSignInActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var addressText: TextView
    private val handler = Handler(Looper.getMainLooper())
    private var isFinishingSignIn = false

    @SuppressLint("SetJavaScriptEnabled") // Google's sign-in needs it, and only Google pages are allowed below
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val palette = app.settings.palette(resources.configuration)
        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            webViewClient = SignInClient()
        }
        val toolbar = pageToolbar(palette, "Google sign-in")
        addressText = toolbar.getChildAt(0) as TextView
        setScreen(palette, toolbar, column().apply { addView(web, android.widget.LinearLayout.LayoutParams(MATCH, 0, 1f)) })
        web.loadUrl(SIGN_IN_URL)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (::web.isInitialized) web.destroy()
        super.onDestroy()
    }

    @Deprecated("Simple back handling is enough here")
    override fun onBackPressed() {
        if (web.canGoBack() && !isFinishingSignIn) web.goBack() else finish()
    }

    private inner class SignInClient : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val isGoogle = request.url.scheme == "https" && isGoogleHost(request.url.host.orEmpty())
            return request.isForMainFrame && !isGoogle
        }

        /** Always show the real address, so it is clear whose page is asking for a password. */
        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            addressText.text = Uri.parse(url).host
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (Uri.parse(url).host == MESSAGES_HOST && !isFinishingSignIn) finishSignIn()
        }
    }

    private fun finishSignIn() {
        if ("SAPISID" !in googleCookies()) return // not signed in yet
        isFinishingSignIn = true
        addressText.text = "Finishing\u2026"
        val script = assets.open("botguard.js").bufferedReader().use { it.readText() }.trim().removeSuffix(";")
        web.evaluateJavascript("window.$RESULT = ''; $script.then(r => { window.$RESULT = r.botguard_token }); 0", null)
        waitForToken(attemptsLeft = TOKEN_ATTEMPTS)
    }

    private fun waitForToken(attemptsLeft: Int) {
        web.evaluateJavascript("window.$RESULT || ''") { quoted ->
            val token = runCatching { JSONTokener(quoted).nextValue() as? String }.getOrNull().orEmpty()
            when {
                token.isNotEmpty() -> {
                    EventLog.add("Google sign-in finished")
                    app.repository.pairWithGoogle(googleCookies(), token)
                    finish()
                }
                attemptsLeft == 0 -> {
                    EventLog.add("Google sign-in: no token from the page")
                    showToast("Google didn't finish the sign-in. Try again.")
                    finish()
                }
                else -> handler.postDelayed({ waitForToken(attemptsLeft - 1) }, TOKEN_WAIT_MS)
            }
        }
    }

    private fun googleCookies(): Map<String, String> =
        BridgeProtocol.parseCookies(CookieManager.getInstance().getCookie("https://$MESSAGES_HOST/web/config").orEmpty())

    private fun isGoogleHost(host: String) =
        host == "google.com" || host.endsWith(".google.com") || host == "accounts.youtube.com"

    private companion object {
        const val MESSAGES_HOST = "messages.google.com"
        const val SIGN_IN_URL = "https://accounts.google.com/AccountChooser?continue=https://messages.google.com/web/config"
        const val RESULT = "__signInToken"
        const val TOKEN_ATTEMPTS = 60
        const val TOKEN_WAIT_MS = 500L
    }
}
