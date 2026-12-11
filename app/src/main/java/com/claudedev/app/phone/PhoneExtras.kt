package com.claudedev.app.phone

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.AlarmClock
import android.speech.tts.TextToSpeech
import java.io.File
import java.util.Locale

/** Phone hardware Claude can use: torch, volume, vibration, battery, network, clipboard and speech. */
class Hardware(private val context: Context) {
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    fun battery(): String {
        val i = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val status = i?.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val temp = (i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0
        return "Battery ${level * 100 / scale}%${if (charging) " (charging)" else ""}, ${temp}°C"
    }

    fun network(): String {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return "Offline"
        val type = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile data"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
            else -> "Other"
        }
        return "Online via $type, ~${caps.linkDownstreamBandwidthKbps / 1000} Mbps down" +
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) " (metered)" else ""
    }

    fun torch(on: Boolean): String {
        val cm = context.getSystemService(CameraManager::class.java)
        val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
            ?: return "This phone has no flashlight."
        cm.setTorchMode(id, on)
        return "Flashlight ${if (on) "on" else "off"}"
    }

    fun volume(percent: Int?): String {
        val am = context.getSystemService(AudioManager::class.java)
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (percent != null) am.setStreamVolume(AudioManager.STREAM_MUSIC, (percent.coerceIn(0, 100) * max + 50) / 100, AudioManager.FLAG_SHOW_UI)
        return "Media volume ${am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max}%"
    }

    fun vibrate(ms: Long): String {
        val v = if (Build.VERSION.SDK_INT >= 31) context.getSystemService(VibratorManager::class.java).defaultVibrator
        else @Suppress("DEPRECATION") context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        v.vibrate(VibrationEffect.createOneShot(ms.coerceIn(10, 3000), VibrationEffect.DEFAULT_AMPLITUDE))
        return "Vibrated ${ms}ms"
    }

    /** Must be called on the main thread. Android only lets the app read the clipboard while it is in front. */
    fun clipboardGet(): String {
        val cb = context.getSystemService(ClipboardManager::class.java)
        return cb.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
            ?: "(clipboard empty, or Claude Dev is not in the foreground)"
    }

    fun clipboardSet(text: String): String {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Claude Dev", text))
        return "Copied ${text.length} characters"
    }

    fun speak(text: String): String {
        val t = tts
        if (t != null && ttsReady) { t.speak(text, TextToSpeech.QUEUE_ADD, null, "claude"); return "Speaking" }
        tts = TextToSpeech(context) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) { tts?.language = Locale.getDefault(); tts?.speak(text, TextToSpeech.QUEUE_ADD, null, "claude") }
        }
        return "Speaking"
    }

    /** Posts a notification. On Android 13+ the user must allow notifications first. */
    fun notify(title: String, text: String): String {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            com.claudedev.app.ClaudeDevApp.instance.activity?.get()
                ?.requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 2)
            return "Notifications are not allowed yet. The user was asked to allow them; try again after they do."
        }
        val nm = context.getSystemService(android.app.NotificationManager::class.java)
        nm.createNotificationChannel(android.app.NotificationChannel("claude", "Claude", android.app.NotificationManager.IMPORTANCE_DEFAULT))
        val open = android.app.PendingIntent.getActivity(context, 0,
            Intent(context, com.claudedev.app.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            android.app.PendingIntent.FLAG_IMMUTABLE)
        val n = android.app.Notification.Builder(context, "claude")
            .setSmallIcon(com.claudedev.app.R.drawable.ic_launcher_foreground)
            .setContentTitle(title).setContentText(text)
            .setStyle(android.app.Notification.BigTextStyle().bigText(text))
            .setContentIntent(open).setAutoCancel(true).build()
        nm.notify((System.currentTimeMillis() % 100000).toInt(), n)
        return "Notification posted"
    }

    fun alarm(hour: Int, minute: Int, label: String?): Intent = Intent(AlarmClock.ACTION_SET_ALARM)
        .putExtra(AlarmClock.EXTRA_HOUR, hour).putExtra(AlarmClock.EXTRA_MINUTES, minute)
        .putExtra(AlarmClock.EXTRA_MESSAGE, label ?: "Claude Dev").putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun timer(seconds: Int, label: String?): Intent = Intent(AlarmClock.ACTION_SET_TIMER)
        .putExtra(AlarmClock.EXTRA_LENGTH, seconds).putExtra(AlarmClock.EXTRA_MESSAGE, label ?: "Claude Dev")
        .putExtra(AlarmClock.EXTRA_SKIP_UI, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

/** Claude's files (the Claude Projects folder), long-term memory notes and a task plan. */
class Workspace(context: Context, val projects: com.claudedev.app.projects.ProjectStore) {
    val root: File get() = projects.root
    private val memoryFile = File(context.filesDir, "memory.md")
    var todos: List<Pair<String, String>> = emptyList()   // (status, task)
        private set

    fun resolve(path: String): File = projects.resolve(path)

    fun list(path: String): String {
        val d = resolve(path)
        if (!d.exists()) return "No such folder: $path"
        if (d.isFile) return "${projects.relative(d)}  (${d.length()} B)"
        // Hidden folders (.claude-history, .git …) are skipped entirely.
        return d.walkTopDown().onEnter { it == d || !it.name.startsWith(".") }.maxDepth(4).drop(1)
            .filter { !it.name.startsWith(".") }.take(400).joinToString("\n") {
            "${projects.relative(it)}${if (it.isDirectory) "/" else "  (${it.length()} B)"}"
        }.ifEmpty { "(empty)" }
    }

    fun memory(): String = if (memoryFile.exists()) memoryFile.readText() else "(no memories saved yet)"
    fun remember(note: String, replace: Boolean): String {
        if (replace) memoryFile.writeText(note + "\n") else memoryFile.appendText("- $note\n")
        return "Saved to memory"
    }

    fun setTodos(items: List<Pair<String, String>>): String {
        todos = items
        return items.joinToString("\n") { (st, t) ->
            when (st) { "done", "completed" -> "☑ $t"; "in_progress" -> "◐ $t"; else -> "☐ $t" }
        }
    }
}
