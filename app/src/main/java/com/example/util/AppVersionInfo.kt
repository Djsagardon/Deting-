package com.example.util

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat

/**
 * Snapshot of the installed Android application version read dynamically from PackageManager.
 */
data class InstalledVersionInfo(
    val versionName: String,
    val versionCode: Long
)

object AppVersionInfo {

    /**
     * Reads versionName and versionCode directly from the installed Android package metadata
     * instead of relying on hardcoded UI strings.
     */
    fun read(context: Context): InstalledVersionInfo {
        val packageManager = context.packageManager
        val packageInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getPackageInfo(
                context.packageName,
                PackageManager.PackageInfoFlags.of(0L)
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(context.packageName, 0)
        }
        val name = packageInfo.versionName?.takeIf { it.isNotBlank() } ?: "Unknown"
        val code = PackageInfoCompat.getLongVersionCode(packageInfo)
        return InstalledVersionInfo(versionName = name, versionCode = code)
    }

    /**
     * Formats the version label consistently for display inside the app.
     */
    fun formatLabel(info: InstalledVersionInfo): String =
        "Mini Match v${info.versionName} (Build ${info.versionCode})"
}
