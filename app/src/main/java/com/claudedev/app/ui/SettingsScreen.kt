package com.claudedev.app.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings as AndroidSettings
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.claudedev.app.ClaudeDevApp
import com.claudedev.app.agent.ClaudeAgent
import com.claudedev.app.agent.Effort
import com.claudedev.app.data.Settings
import com.claudedev.app.phone.PhoneControlService

/** First-run screen: connect Claude Code (no API key), or enter an API key for the in-app chat. */
@Composable
fun ConnectScreen(onConnected: () -> Unit) {
    val app = ClaudeDevApp.instance
    val settings = app.settings
    var code by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    val ctx = LocalContext.current
    Column(
        Modifier.fillMaxSize().background(C.Bg).padding(24.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.Center,
    ) {
        Text("✻", color = C.Orange, fontSize = 56.sp)
        Text("Claude Dev", fontSize = 32.sp, fontWeight = FontWeight.Bold)
        Text("Build, run and test code with Claude, right on your phone", color = C.Muted)
        Spacer(Modifier.height(24.dp))
        Text("How do you want to connect Claude?", fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))

        Section("Claude Code (no API key)") {
            Text("Claude Code logs in with your Claude account, using its login code, and uses Claude Dev's tools. " +
                "Needs a Claude plan that includes Claude Code. No API key, no billing setup.", color = C.Muted, fontSize = 13.sp)
            Spacer(Modifier.height(6.dp))
            Button(onClick = {
                runCatching { app.mcp.setEnabled(true) }
                app.tab.intValue = com.claudedev.app.Tabs.SETTINGS
                onConnected()
            }, Modifier.fillMaxWidth()) { Text("Connect Claude Code") }
        }

        Section("API key") {
            Text("Chat with Claude inside this app. Uses a Claude API key from the Claude Console (starts with sk-ant-), billed by usage. It stays on this phone.",
                color = C.Muted, fontSize = 13.sp)
            OutlinedTextField(
                code, { code = it; error = "" }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("API key") }, textStyle = Mono,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                isError = error.isNotEmpty(),
            )
            if (error.isNotEmpty()) Text(error, color = C.Red, fontSize = 13.sp)
            Row {
                Button(onClick = {
                    if (Settings.looksValid(code)) { settings.connectCode = code; onConnected() }
                    else error = "That doesn't look like an API key (it should start with sk-ant-)."
                }) { Text("Use API key") }
                TextButton(onClick = {
                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://platform.claude.com/settings/keys")))
                }) { Text("Get an API key") }
            }
        }
    }
}

@Composable
fun SettingsScreen(onDisconnected: () -> Unit) {
    val app = ClaudeDevApp.instance
    val s = app.settings
    val ctx = LocalContext.current
    var model by remember { mutableStateOf(s.model) }
    var effort by remember { mutableStateOf(s.effort) }
    var ask by remember { mutableStateOf(s.askBeforeActions) }
    var doubleCheck by remember { mutableStateOf(s.doubleCheck) }
    var humanize by remember { mutableStateOf(s.humanize) }
    var newCode by remember { mutableStateOf("") }
    var showCode by remember { mutableStateOf(false) }
    var codeNote by remember { mutableStateOf("") }
    var phoneOn by remember { mutableStateOf(PhoneControlService.isEnabled) }

    // Refresh the accessibility status when returning from Android settings.
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) phoneOn = PhoneControlService.isEnabled }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }

    Column(Modifier.fillMaxSize().background(C.Bg).padding(16.dp).verticalScroll(rememberScrollState())) {
        Text("Settings", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(12.dp))

        Section("Claude Code connection") { ClaudeCodeSetup() }

        Section("API key (in-app chat)") {
            Text(if (s.hasApiKey) "Saved: ${s.connectCode.take(10)}…${s.connectCode.takeLast(4)}" else "None. The Chat tab needs an API key; Claude Code doesn't.",
                style = Mono)
            OutlinedTextField(newCode, { newCode = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(if (s.hasApiKey) "Replace API key" else "API key") },
                visualTransformation = if (showCode) VisualTransformation.None else PasswordVisualTransformation(), textStyle = Mono)
            Row {
                TextButton(onClick = { showCode = !showCode }) { Text(if (showCode) "Hide" else "Show") }
                TextButton(onClick = {
                    if (Settings.looksValid(newCode)) { s.connectCode = newCode; newCode = ""; codeNote = "Saved." }
                    else codeNote = "That doesn't look like an API key (it should start with sk-ant-)."
                }) { Text("Save") }
                if (s.hasApiKey) TextButton(onClick = {
                    s.connectCode = ""; codeNote = "Removed."
                    if (!s.isConnected) onDisconnected()
                }) { Text("Remove", color = C.Red) }
            }
            if (codeNote.isNotEmpty()) Text(codeNote, color = if (codeNote == "Saved." || codeNote == "Removed.") C.Green else C.Red, fontSize = 13.sp)
        }

        Section("Model") {
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                ClaudeAgent.MODELS.forEach { m ->
                    FilterChip(selected = model == m, onClick = { model = m; s.model = m }, label = { Text(m) }, modifier = Modifier.padding(end = 4.dp))
                }
            }
            Text("Effort", color = C.Muted)
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                Effort.entries.forEach { e ->
                    FilterChip(selected = effort == e, onClick = { effort = e; s.effort = e }, label = { Text(e.name.lowercase()) }, modifier = Modifier.padding(end = 4.dp))
                }
            }
        }

        Section("Phone control") {
            Text(if (phoneOn) "● On — Claude can see and use apps on this phone." else "○ Off — turn on 'Claude Dev' in Accessibility settings to let Claude use other apps.",
                color = if (phoneOn) C.Green else C.Muted)
            Button(onClick = { ctx.startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }) {
                Text("Open Accessibility settings")
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Ask before actions")
                    Text("Claude asks before tapping, typing, opening apps or running commands.", color = C.Muted, fontSize = 12.sp)
                }
                Switch(ask, { ask = it; s.askBeforeActions = it })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Double-check for bugs")
                    Text("Before finishing, Claude re-reads and tests everything it changed, and fixes what it finds.", color = C.Muted, fontSize = 12.sp)
                }
                Switch(doubleCheck, { doubleCheck = it; s.doubleCheck = it })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Humanize coding")
                    Text("Claude writes code that reads like a person wrote it: your project's style, few but useful comments, plain names, no emoji or filler.",
                        color = C.Muted, fontSize = 12.sp)
                }
                Switch(humanize, { humanize = it; s.humanize = it; app.tools.humanize = it })
            }
        }

        Section("Claude Projects folder") {
            Text(app.projects.root.path, style = Mono)
            Text(if (app.projects.isShared) "Your projects are in Documents/Claude Projects. Open them with any file manager or over USB."
                else "Shared storage isn't available, so projects are kept in the app's own folder (removed if you uninstall).",
                color = C.Muted, fontSize = 12.sp)
        }

        Section("About") {
            Text("Claude Dev ${com.claudedev.app.BuildConfig.VERSION_NAME} — Projects, Files, VM Manager, Browser, Mini OS, Emulator, Dev Tools and phone control, for Claude in this app or in Claude Code.", color = C.Muted)
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth().padding(vertical = 6.dp), colors = CardDefaults.cardColors(containerColor = C.Surface)) {
        Column(Modifier.padding(14.dp)) {
            Text(title, fontWeight = FontWeight.Bold, color = C.Orange)
            Spacer(Modifier.height(6.dp))
            content()
        }
    }
}
