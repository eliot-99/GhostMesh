package com.ghostmesh.app

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * Single source of truth for the displayed / advertised app version:
 * the installed package's versionName from the manifest. Never hardcode
 * a version label in UI or protocol code again (that is how the header
 * stayed on V1.2 through V1.5).
 */
object AppVersion {
    @Volatile private var cached: String? = null

    fun name(context: Context): String {
        cached?.let { return it }
        val resolved = try {
            val pm = context.packageManager
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(context.packageName, 0)
            }
            info.versionName?.takeIf { it.isNotBlank() } ?: "?"
        } catch (e: Exception) {
            "?"
        }
        cached = resolved
        return resolved
    }

    /** Header label, e.g. "- V1.6", derived from the installed versionName. */
    fun label(context: Context): String = "- V" + name(context)
}
