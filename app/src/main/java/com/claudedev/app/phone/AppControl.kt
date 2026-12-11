package com.claudedev.app.phone

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build

/** Lists, opens and hands data to the other apps installed on the phone. */
class AppControl(private val context: Context) {

    data class AppInfo(val label: String, val packageName: String)

    fun listApps(filter: String? = null): List<AppInfo> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val list = if (Build.VERSION.SDK_INT >= 33)
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
        else @Suppress("DEPRECATION") pm.queryIntentActivities(intent, 0)
        return list.map { AppInfo(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
            .distinctBy { it.packageName }
            .filter { filter.isNullOrBlank() || it.label.contains(filter, true) || it.packageName.contains(filter, true) }
            .sortedBy { it.label.lowercase() }
    }

    /** Opens an app by package name or by (partial) app name. */
    fun launch(nameOrPackage: String): String {
        val pm = context.packageManager
        val pkg = pm.getLaunchIntentForPackage(nameOrPackage)?.let { nameOrPackage }
            ?: listApps(nameOrPackage).firstOrNull()?.packageName
            ?: return "No app found matching \"$nameOrPackage\"."
        val intent = pm.getLaunchIntentForPackage(pkg) ?: return "App $pkg has no launcher activity."
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        return "Opened $pkg"
    }

    /** Fires an Android intent: open a URL, dial, share text, send email, etc. */
    fun sendIntent(action: String, data: String?, text: String?, pkg: String?): String {
        val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!data.isNullOrBlank()) intent.data = Uri.parse(data)
        if (!text.isNullOrBlank()) {
            intent.putExtra(Intent.EXTRA_TEXT, text)
            if (intent.data == null) intent.type = "text/plain"
        }
        if (!pkg.isNullOrBlank()) intent.setPackage(pkg)
        return try {
            context.startActivity(intent); "Intent sent: $action"
        } catch (e: ActivityNotFoundException) {
            "No app can handle $action"
        }
    }
}
