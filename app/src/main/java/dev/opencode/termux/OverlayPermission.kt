package dev.opencode.termux

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

/** SYSTEM_ALERT_WINDOW / draw-over-apps helpers for the floating messenger. */
object OverlayPermission {

    fun canDrawOverlays(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(context)
        } else {
            true
        }
    }

    /** Opens the system screen where the user grants "Display over other apps". */
    fun request(activity: Activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        if (canDrawOverlays(activity)) return
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${activity.packageName}")
        )
        activity.startActivity(intent)
    }

    fun ensureOrRequest(activity: Activity): Boolean {
        if (canDrawOverlays(activity)) return true
        request(activity)
        return false
    }
}
