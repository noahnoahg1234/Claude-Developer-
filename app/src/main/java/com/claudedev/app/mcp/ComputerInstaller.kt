package com.claudedev.app.mcp

import android.media.MediaScannerConnection
import com.claudedev.app.ClaudeDevApp
import org.json.JSONObject
import java.io.File

/**
 * Makes the "Claude Dev Installer" folder: installer programs for Windows, Mac and Linux plus
 * claude-dev.json (this phone's Wi-Fi address, port and connection code). Copied to a computer
 * and run, it adds Claude Dev to Claude Desktop and Claude Code, the way the Roblox Studio MCP
 * installer adds Studio. The programs come from installer/ in the repository (built in CI).
 */
class ComputerInstaller(private val app: ClaudeDevApp) {

    /** The installer folder, next to Claude Projects in Documents so it shows up over USB. */
    fun folder(): File {
        val projects = app.projects
        val base = if (projects.isShared) projects.root.parentFile!! else (app.getExternalFilesDir(null) ?: app.filesDir)
        return File(base, FOLDER)
    }

    fun bundled(): List<String> = runCatching { app.assets.list(ASSETS)?.toList() }.getOrNull().orEmpty()

    /** Builds the folder. Turns on Wi-Fi access, which the computer needs to reach the phone. */
    fun make(): Result<File> = runCatching {
        val programs = bundled()
        check(programs.isNotEmpty()) { "This build of Claude Dev doesn't include the installer programs. Install the APK from the download link." }
        val s = app.settings
        if (!s.mcpLan) { s.mcpLan = true; app.mcp.restart() }
        if (!app.mcp.server.running) app.mcp.setEnabled(true)
        val host = app.mcp.wifiAddress() ?: error("Connect the phone to Wi-Fi first: the computer reaches it over Wi-Fi.")

        var dir = folder()
        if (!writable(dir)) dir = File(dir.parentFile, "$FOLDER ${System.currentTimeMillis() / 1000}")
        dir.mkdirs()
        val written = mutableListOf<File>()
        for (name in programs) {
            val out = File(dir, name)
            app.assets.open("$ASSETS/$name").use { input -> out.outputStream().use { input.copyTo(it) } }
            written += out
        }
        File(dir, CONFIG).apply {
            writeText(JSONObject().put("host", host).put("port", s.mcpPort).put("token", s.mcpToken).toString(2))
            written += this
        }
        File(dir, "READ ME FIRST.txt").apply { writeText(readme(host, s.mcpPort)); written += this }
        // Without a scan, new files can be missing when the phone is opened over USB.
        MediaScannerConnection.scanFile(app, written.map { it.path }.toTypedArray(), null, null)
        dir
    }

    /** A folder left by an earlier install of the app may belong to it, so check we can write. */
    private fun writable(dir: File): Boolean {
        if (!dir.exists()) return true
        return runCatching {
            val probe = File(dir, ".probe-${System.nanoTime()}")
            probe.createNewFile().also { probe.delete() } &&
                dir.listFiles().orEmpty().all { !it.exists() || it.canWrite() }
        }.getOrDefault(false)
    }

    private fun readme(host: String, port: Int) = """
        Claude Dev installer
        ====================
        Adds Claude Dev (on your phone) to Claude Desktop and Claude Code on this computer,
        the same way the Roblox Studio MCP installer adds Studio.

        Copy this whole folder onto the computer first (USB File transfer is recommended),
        then run the installer from the copy, not from the phone.

        Windows: double-click claude-dev-installer-windows-x64.exe.
          If Windows says "Windows protected your PC", click More info, then Run anyway.
        Mac: open Terminal, type cd and a space, drag this folder onto the Terminal window, press Enter, then run
          chmod +x claude-dev-installer-macos-* && ./claude-dev-installer-macos-arm64
          (use claude-dev-installer-macos-intel on an Intel Mac). If macOS blocks it, allow it in
          System Settings > Privacy & Security, then run it again.
        Linux: chmod +x claude-dev-installer-linux-x64 && ./claude-dev-installer-linux-x64

        Then restart Claude Desktop and ask Claude to "use claude-dev to list my projects".

        Before you use it, check that on the phone:
          - Claude Dev > Settings > Claude Code connection is on,
          - "Allow Claude Code on my computer (Wi-Fi)" is on,
          - the phone and this computer are on the same Wi-Fi.
        The phone's address is $host, port $port. If it changes, make a new installer in Claude Dev
        and run it again. To remove Claude Dev, run the installer with --uninstall.

        claude-dev.json holds your connection code: anyone with it can control your phone while the
        connection is on. Don't share this folder. "Make a new code" in Claude Dev cancels the old one.
    """.trimIndent() + "\n"

    companion object {
        const val FOLDER = "Claude Dev Installer"
        const val CONFIG = "claude-dev.json"
        private const val ASSETS = "installer"
    }
}
