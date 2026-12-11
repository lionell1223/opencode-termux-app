package dev.opencode.termux

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import java.io.File

object StorageAccess {
    const val REQUEST_CODE = 4101

    fun hasAccess(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED &&
                context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }
    }

    @Suppress("DEPRECATION")
    fun storageRoot(context: Context): File? {
        if (!hasAccess(context)) return null
        return Environment.getExternalStorageDirectory()?.takeIf { it.isDirectory }
    }

    fun describe(context: Context): String {
        return if (hasAccess(context)) {
            val path = storageRoot(context)?.absolutePath ?: "/storage/emulated/0"
            "File access: granted ($path). Linux mounts shared storage at /sdcard."
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            "File access: not granted. Enable all-files access to use /sdcard."
        } else {
            "File access: not granted. Grant storage permission to use /sdcard."
        }
    }

    fun request(activity: Activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val appSettings = Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:${activity.packageName}")
            )
            try {
                activity.startActivity(appSettings)
            } catch (_: Exception) {
                activity.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            activity.requestPermissions(
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                ),
                REQUEST_CODE
            )
        }
    }
}
