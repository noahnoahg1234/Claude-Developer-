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

    fun alarm(hour: Int, minute: Int, label: String?): Intent = Intent(AlarmClock.ACTION_SET_ALARM)
        .putExtra(AlarmClock.EXTRA_HOUR, hour).putExtra(AlarmClock.EXTRA_MINUTES, minute)
        .putExtra(AlarmClock.EXTRA_MESSAGE, label ?: "Claude Dev").putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun timer(seconds: Int, label: String?): Intent = Intent(AlarmClock.ACTION_SET_TIMER)
        .putExtra(AlarmClock.EXTRA_LENGTH, seconds).putExtra(AlarmClock.EXTRA_MESSAGE, label ?: "Claude Dev")
        .putExtra(AlarmClock.EXTRA_SKIP_UI, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

/** Claude's own storage: a workspace folder, long-term memory notes and a task plan. */
class Workspace(context: Context) {
    val root = File(context.filesDir, "workspace").apply { mkdirs() }
    private val memoryFile = File(context.filesDir, "memory.md")
    var todos: List<Pair<String, String>> = emptyList()   // (status, task)
        private set

    fun resolve(path: String): File {
        val f = File(root, path.trimStart('/')).canonicalFile
        require(f.path == root.canonicalPath || f.path.startsWith(root.canonicalPath + File.separator)) { "Path is outside the workspace: $path" }
        return f
    }

    fun list(path: String): String {
        val d = resolve(path)
        if (!d.exists()) return "No such folder: $path"
        return d.walkTopDown().maxDepth(4).drop(1).joinToString("\n") {
            "${it.relativeTo(root).path}${if (it.isDirectory) "/" else "  (${it.length()} B)"}"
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
