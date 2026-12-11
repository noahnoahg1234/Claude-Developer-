package com.claudedev.app.emulator

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File

/** Real APKs: read what's inside one, and hand one to Android's installer. */
object ApkTools {

    fun info(context: Context, apk: File): String {
        require(apk.isFile && apk.extension.equals("apk", true)) { "Not an .apk file: ${apk.name}" }
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val flags = PackageManager.GET_PERMISSIONS or PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES
        val p: PackageInfo = pm.getPackageArchiveInfo(apk.path, flags)
            ?: throw IllegalArgumentException("${apk.name} isn't a valid APK (Android couldn't read it).")
        val ai = p.applicationInfo
        if (ai != null) { ai.sourceDir = apk.path; ai.publicSourceDir = apk.path }
        val label = ai?.let { runCatching { pm.getApplicationLabel(it).toString() }.getOrNull() } ?: "?"
        val installed = runCatching {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(p.packageName, 0)
        }.getOrNull()
        @Suppress("DEPRECATION")
        val code = if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else p.versionCode.toLong()
        return buildString {
            append("$label — ${p.packageName}\n")
            append("Version ${p.versionName} (code $code), ${apk.length() / 1024} KB\n")
            if (ai != null) append("SDK: min ${if (Build.VERSION.SDK_INT >= 24) ai.minSdkVersion else "?"}, target ${ai.targetSdkVersion}; this phone is API ${Build.VERSION.SDK_INT}\n")
            append("Activities: ${p.activities?.size ?: 0}, services: ${p.services?.size ?: 0}\n")
            val perms = p.requestedPermissions?.toList().orEmpty()
            append("Permissions (${perms.size}): ${perms.joinToString { it.removePrefix("android.permission.") }.ifEmpty { "none" }}\n")
            append(if (installed != null) "Installed on this phone: version ${installed.versionName}" else "Not installed on this phone")
        }
    }

    /** Opens Android's install screen for [apk]; the user confirms there. */
    fun install(context: Context, apk: File): String {
        require(apk.isFile && apk.extension.equals("apk", true)) { "Not an .apk file: ${apk.name}" }
        if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return "Claude Dev isn't allowed to install apps yet. I opened the setting: the user must turn on " +
                "\"Allow from this source\" for Claude Dev, then ask again."
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", apk)
        context.startActivity(Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        return "Opened Android's installer for ${apk.name}. The user confirms the install on screen; check afterwards with phone_list_apps."
    }
}
