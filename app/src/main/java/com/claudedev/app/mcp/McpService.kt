package com.claudedev.app.mcp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.claudedev.app.BuildConfig
import com.claudedev.app.ClaudeDevApp
import com.claudedev.app.MainActivity
import com.claudedev.app.agent.PhoneTools
import java.net.Inet4Address
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Runs the MCP server for Claude Code and shows its state in the app. */
class McpController(private val app: ClaudeDevApp, private val tools: PhoneTools) {
    val server = McpServer(
        tools = { tools.specs },
        execute = { name, input -> tools.execute(name, input) },
        instructions = { INTRO + tools.systemPrompt() },
        version = BuildConfig.VERSION_NAME,
    )
    /** The Roblox-Studio-style installer folder for a computer. */
    val installer = ComputerInstaller(app)
    val running = mutableStateOf(false)
    val client = mutableStateOf<String?>(null)
    val error = mutableStateOf<String?>(null)
    /** Recent activity, newest last. */
    val log = mutableStateListOf<String>()
    private val main = Handler(Looper.getMainLooper())
    private val time = SimpleDateFormat("HH:mm:ss", Locale.US)

    init {
        server.onEvent = { e ->
            main.post {
                log.add("${time.format(Date())}  $e")
                while (log.size > 60) log.removeAt(0)
                client.value = server.client
            }
        }
    }

    /** Turns the connection on (keeps running in the background) or off, and remembers the choice. */
    fun setEnabled(on: Boolean) {
        app.settings.mcpEnabled = on
        val i = Intent(app, McpService::class.java)
        if (on) ContextCompat.startForegroundService(app, i) else app.stopService(i)
    }

    /** Starts the service if the user left the connection on. Call while the app is on screen. */
    fun resume() {
        if (app.settings.mcpEnabled && !server.running) runCatching { setEnabled(true) }
            .onFailure { error.value = "Couldn't start: ${it.message}" }
    }

    /** Restarts with the current settings (after a new code or a Wi-Fi change). */
    fun restart() { if (server.running) startServer() }

    internal fun startServer(): Boolean {
        val s = app.settings
        return try {
            server.start(s.mcpPort, s.mcpToken, s.mcpLan)
            running.value = true; error.value = null
            server.onEvent("Listening on ${if (s.mcpLan) "Wi-Fi and this phone" else "this phone only"}, port ${server.port}")
            true
        } catch (e: Exception) {
            running.value = false
            error.value = if (e is java.net.BindException) "Port ${s.mcpPort} is in use. Pick another port." else "Couldn't start: ${e.message}"
            false
        }
    }

    internal fun stopServer() { server.stop(); running.value = false }

    fun localCommand() = McpServer.addCommand("127.0.0.1", app.settings.mcpPort, app.settings.mcpToken)
    fun wifiCommand() = wifiAddress()?.let { McpServer.addCommand(it, app.settings.mcpPort, app.settings.mcpToken) }

    /** The phone's address on the local network, if it has one. */
    fun wifiAddress(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { it.isSiteLocalAddress }?.hostAddress
    }.getOrNull()

    fun status(): String {
        val s = app.settings
        return buildString {
            append("Claude Code connection: ").append(if (running.value) "on, port ${server.port}" else "off").append('\n')
            if (running.value) {
                append("Reachable from: ").append(if (s.mcpLan) "this phone and Wi-Fi (${wifiAddress() ?: "no Wi-Fi address"})" else "this phone only").append('\n')
                append("Last client: ").append(client.value ?: "none yet").append('\n')
            }
            error.value?.let { append("Problem: ").append(it).append('\n') }
            append("Add it to Claude Code (in Termux on this phone):\n").append(localCommand())
        }
    }

    companion object {
        val INTRO = """
            These tools come from the Claude Dev app on the user's Android phone, connected to Claude Code over MCP.
            They act on that phone (its apps, files, browser, VMs, Mini OS and emulator), not on the computer Claude Code runs on.
            The guide below was written for Claude Dev's own chat; it applies here too.

        """.trimIndent()
    }
}

/** Keeps the MCP server alive while Claude Dev is in the background (e.g. while you use Termux). */
class McpService : Service() {
    private val mcp get() = ClaudeDevApp.instance.mcp

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Claude Code connection", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, McpService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        if (intent?.action == ACTION_STOP) {
            ClaudeDevApp.instance.settings.mcpEnabled = false
            stopSelf()
            return START_NOT_STICKY
        }
        val n: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(com.claudedev.app.R.drawable.ic_launcher_foreground)
            .setContentTitle("Claude Code connection is on")
            .setContentText("Claude Code can use Claude Dev's tools on port ${ClaudeDevApp.instance.settings.mcpPort}")
            .setContentIntent(open)
            .addAction(0, "Turn off", stop)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(ID, n)
        if (!mcp.server.running && !mcp.startServer()) stopSelf()
        return START_STICKY
    }

    override fun onDestroy() {
        mcp.stopServer()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "mcp"
        private const val ID = 42
        private const val ACTION_STOP = "stop"
    }
}
