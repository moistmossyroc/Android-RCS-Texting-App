package app.rcstext.ui

import android.content.Context
import app.rcstext.utils.fullTime

/** Read from Android itself, so it always shows the build that is really installed. */
class AppVersion(context: Context) {
    private val info = context.packageManager.getPackageInfo(context.packageName, 0)
    val name: String = info.versionName.orEmpty()
    val details: String = "Version $name (build ${info.longVersionCode}), installed ${fullTime(info.lastUpdateTime)}"
}
