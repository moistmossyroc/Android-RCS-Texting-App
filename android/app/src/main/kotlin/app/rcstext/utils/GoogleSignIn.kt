package app.rcstext.utils

import android.webkit.CookieManager
import android.webkit.WebStorage

/** Wipes the sign-in browser. Main thread only. */
fun clearGoogleSignIn() {
    CookieManager.getInstance().apply { removeAllCookies(null); flush() }
    WebStorage.getInstance().deleteAllData()
}
