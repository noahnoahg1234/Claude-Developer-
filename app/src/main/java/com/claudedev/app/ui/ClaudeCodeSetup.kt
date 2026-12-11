package com.claudedev.app.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.claudedev.app.ClaudeDevApp
import com.claudedev.app.mcp.ComputerInstaller
import com.claudedev.app.mcp.McpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun copy(ctx: Context, text: String, what: String) {
    ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(what, text))
    Toast.makeText(ctx, "Copied $what", Toast.LENGTH_SHORT).show()
}

private fun openTermux(ctx: Context) {
    val launch = ctx.packageManager.getLaunchIntentForPackage("com.termux")
    val i = launch ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://f-droid.org/packages/com.termux/"))
    ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** A command in a box with a Copy button. */
@Composable
private fun CommandBox(label: String, command: String) {
    val ctx = LocalContext.current
    Column(Modifier.padding(vertical = 4.dp)) {
        Text(label, color = C.Muted, fontSize = 12.sp)
        Row(
            Modifier.fillMaxWidth().background(C.Bg, RoundedCornerShape(6.dp)).padding(start = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(command, style = Mono, modifier = Modifier.weight(1f).padding(vertical = 6.dp))
            TextButton(onClick = { copy(ctx, command, "command") }) { Text("Copy") }
        }
    }
}

/**
 * Claude Code connection: Claude Code signs in with the user's Claude account
 * (its own login code, no API key) and uses Claude Dev's tools over MCP.
 */
@Composable
fun ClaudeCodeSetup() {
    val app = ClaudeDevApp.instance
    val s = app.settings
    val mcp = app.mcp
    val ctx = LocalContext.current
    val running by mcp.running
    val client by mcp.client
    val error by mcp.error
    var lan by remember { mutableStateOf(s.mcpLan) }
    var token by remember { mutableStateOf(s.mcpToken) }
    var showToken by remember { mutableStateOf(false) }
    var port by remember { mutableStateOf(s.mcpPort.toString()) }
    var showLog by remember { mutableStateOf(false) }
    var showSteps by remember { mutableStateOf(false) }
    val notifyPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    Text("Use Claude Code with your Claude account: it logs in with its own code, so no API key or billing setup. " +
        "Claude Code then gets all of Claude Dev's tools: phone apps, projects and files, Browser, VMs, Mini OS, OS Creator and the Emulator.",
        color = C.Muted, fontSize = 13.sp)
    Spacer(Modifier.height(8.dp))

    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(if (running) "● On" else "○ Off", color = if (running) C.Green else C.Muted, fontWeight = FontWeight.Bold)
            Text(when {
                !running -> "Turn on to let Claude Code connect."
                client != null -> "Connected: $client"
                else -> "Waiting for Claude Code…"
            }, color = C.Muted, fontSize = 12.sp)
        }
        Switch(running, { on ->
            if (on && Build.VERSION.SDK_INT >= 33) notifyPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            runCatching { mcp.setEnabled(on) }.onFailure { mcp.error.value = "Couldn't start: ${it.message}" }
        })
    }
    error?.let { Text(it, color = C.Red, fontSize = 13.sp) }

    Spacer(Modifier.height(8.dp))
    Text("Set up on this phone (one time)", fontWeight = FontWeight.SemiBold)
    val termux = remember(running) { ctx.packageManager.getLaunchIntentForPackage("com.termux") != null }
    Text("1. Install Termux, a free terminal app, from F-Droid (the Play Store version is out of date).", fontSize = 13.sp)
    TextButton(onClick = { openTermux(ctx) }) { Text(if (termux) "✓ Termux is installed — open it" else "Get Termux") }
    Text("2. Tap Copy, open Termux, then long-press in Termux, tap Paste and press Enter. " +
        "Claude Code has no Android version, so it sets up a small Debian Linux inside Termux, installs Claude Code there, connects it to Claude Dev and starts it. " +
        "It downloads a few hundred MB and takes several minutes; answer Y if it asks.", fontSize = 13.sp)
    Row {
        Button(onClick = { copy(ctx, McpServer.termuxSetup(s.mcpPort, token), "setup command") }) { Text("Copy setup command") }
        Spacer(Modifier.width(8.dp))
        OutlinedButton(onClick = { openTermux(ctx) }) { Text("Open Termux") }
    }
    Text("3. Claude Code shows a link to log in. Tap it, sign in with your Claude account, copy the code it gives you, and paste it back into Termux.",
        fontSize = 13.sp)
    Text("4. Ask, e.g. \"use claude-dev to make a todo app in my projects and test it\". Next time, open Termux and run the start command below.", fontSize = 13.sp)
    CommandBox("Start Claude Code again later (in Termux)", McpServer.TERMUX_START)
    Text("Keep this switch on while you use Claude Code. Claude Code asks before each Claude Dev action unless you allow it.",
        color = C.Muted, fontSize = 12.sp)
    TextButton(onClick = { showSteps = !showSteps }) { Text(if (showSteps) "Hide separate commands" else "Show separate commands") }
    if (showSteps) {
        CommandBox("1. In Termux: install Debian and open it", "pkg install -y proot-distro && proot-distro install debian && proot-distro login debian")
        CommandBox("2. In Debian: install Claude Code", "apt-get update && apt-get install -y curl && curl -fsSL https://claude.ai/install.sh | bash && export PATH=\$HOME/.local/bin:\$PATH")
        CommandBox("3. In Debian: add Claude Dev", McpServer.addCommand("127.0.0.1", s.mcpPort, token))
        CommandBox("4. In Debian: start Claude Code", "claude")
    }
    Text("If it still won't run on your phone, run Claude Code on a computer and connect over Wi-Fi (below).",
        color = C.Muted, fontSize = 12.sp)

    Spacer(Modifier.height(10.dp))
    Text("Connection code", fontWeight = FontWeight.SemiBold)
    Text("Claude Code must send this to use the tools. Anyone with it can control this phone while the connection is on, so keep it private.",
        color = C.Muted, fontSize = 12.sp)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(if (showToken) token else "•".repeat(12) + token.takeLast(4), style = Mono, modifier = Modifier.weight(1f))
        TextButton(onClick = { showToken = !showToken }) { Text(if (showToken) "Hide" else "Show") }
        TextButton(onClick = { copy(ctx, token, "connection code") }) { Text("Copy") }
    }
    TextButton(onClick = {
        token = McpServer.newToken(); s.mcpToken = token; mcp.restart()
        Toast.makeText(ctx, "New code. Copy the setup command and run it in Termux again.", Toast.LENGTH_LONG).show()
    }) { Text("Make a new code", color = C.Red) }
    CommandBox("Remove the old connection from Claude Code", "claude mcp remove --scope user claude-dev")

    Spacer(Modifier.height(10.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Allow Claude Code on my computer (Wi-Fi)")
            Text("Lets Claude Code on a computer on the same Wi-Fi connect. Use only on networks you trust.", color = C.Muted, fontSize = 12.sp)
        }
        Switch(lan, { lan = it; s.mcpLan = it; mcp.restart() })
    }
    if (lan) {
        val ip = mcp.wifiAddress()
        if (ip == null) Text("This phone has no Wi-Fi address right now.", color = C.Red, fontSize = 13.sp)
        else CommandBox("Run on your computer (Claude Code installed and logged in)", McpServer.addCommand(ip, s.mcpPort, token))
    }
    Spacer(Modifier.height(10.dp))
    Text("Install on a computer (like Roblox Studio MCP)", fontWeight = FontWeight.SemiBold)
    Text("Makes an installer folder on this phone. Copy it to your computer and run it: it adds Claude Dev to Claude Desktop " +
        "and Claude Code there, the same way Roblox Studio's MCP installer does. Works on Windows, Mac and Linux, and turns on Wi-Fi access.",
        color = C.Muted, fontSize = 13.sp)
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).background(C.Bg, RoundedCornerShape(6.dp)).padding(10.dp)) {
        Text("📁 File transfer recommended", fontWeight = FontWeight.Bold, color = C.Orange)
        Text("Plug the phone into the computer with a USB cable, swipe down, tap the USB notification and choose File transfer. " +
            "On the computer, open the phone › Internal storage › Documents › ${ComputerInstaller.FOLDER}, copy the whole folder onto the computer, " +
            "then run the installer from the copy (on Windows, double-click the .exe). Don't drop files at the top level of the phone: open Internal storage first.",
            fontSize = 13.sp)
    }
    var making by remember { mutableStateOf(false) }
    var made by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    Button(enabled = !making, onClick = {
        making = true; made = null
        if (Build.VERSION.SDK_INT >= 33) notifyPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        scope.launch {
            val r = withContext(Dispatchers.IO) { mcp.installer.make() }
            lan = s.mcpLan
            made = r.fold({ "✓ Made ${it.path}\nCopy that folder to your computer and run the installer. Keep this connection and Wi-Fi access on." },
                { "✗ ${it.message}" })
            making = false
        }
    }) { Text(if (making) "Making installer…" else "Make installer") }
    made?.let { Text(it, color = if (it.startsWith("✓")) C.Green else C.Red, fontSize = 13.sp) }

    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(port, { port = it.filter(Char::isDigit).take(5) }, Modifier.width(120.dp), singleLine = true,
            label = { Text("Port") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        TextButton(onClick = {
            val p = port.toIntOrNull()
            if (p == null || p !in 1024..65535) Toast.makeText(ctx, "Use a port from 1024 to 65535", Toast.LENGTH_SHORT).show()
            else { s.mcpPort = p; mcp.restart(); Toast.makeText(ctx, "Port saved. Update the command in Claude Code.", Toast.LENGTH_SHORT).show() }
        }) { Text("Save port") }
    }

    TextButton(onClick = { showLog = !showLog }) { Text(if (showLog) "Hide activity" else "Show activity (${mcp.log.size})") }
    if (showLog) {
        Column(Modifier.fillMaxWidth().background(C.Bg, RoundedCornerShape(6.dp)).padding(8.dp)) {
            if (mcp.log.isEmpty()) Text("Nothing yet.", color = C.Muted, fontSize = 12.sp)
            mcp.log.takeLast(30).forEach { Text(it, style = Mono, fontSize = 11.sp) }
        }
    }
}
