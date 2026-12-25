package app.rcstext.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.Settings

val SEND_PERMISSIONS = arrayOf(Manifest.permission.SEND_SMS, Manifest.permission.RECEIVE_SMS, Manifest.permission.RECEIVE_MMS)

/** Android can refuse apps from outside the Play Store without showing a question. Only its own page helps then. */
fun Activity.explainSmsRefused() = confirm(
    "SMS isn't allowed yet",
    "Android has one switch for reading and sending SMS, so it can say Allowed while sending is still refused. RCS and everything through Google Messages still works.\n\n" +
        "1. Open the app's page with the button below\n" +
        "2. Tap \u22EE at the top right, then \"Allow restricted settings\". If it isn't there, go on\n" +
        "3. Permissions > SMS > Allow. If it already says Allow, choose Don't allow first, then Allow",
    "Open page",
) { openSafely(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))) }
