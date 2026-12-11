package com.claudedev.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.claudedev.app.ClaudeDevApp
import com.claudedev.app.agent.AgentListener
import com.claudedev.app.agent.ClaudeAgent
import com.claudedev.app.agent.DevUtils
import com.claudedev.app.agent.Effort
import com.claudedev.app.Tabs
import com.claudedev.app.phone.PhoneControlService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Kind { USER, CLAUDE, TOOL, RESULT, ERROR, SYSTEM, DIFF }
data class ChatItem(val kind: Kind, val text: String)
data class Approval(val tool: String, val input: Map<String, Any?>, val answer: CompletableDeferred<Boolean>)

class ChatViewModel : ViewModel() {
    private val app = ClaudeDevApp.instance
    val items = mutableStateListOf(ChatItem(Kind.SYSTEM, WELCOME))
    val status = mutableStateOf("")
    val busy = mutableStateOf(false)
    val approval = mutableStateOf<Approval?>(null)
    var openTab: (Int) -> Unit = {}
    private var agent: ClaudeAgent? = null
    private var agentKey = ""
    private var job: Job? = null

    private fun agent(): ClaudeAgent? {
        val s = app.settings
        if (!s.hasApiKey) return null
        if (agent == null || agentKey != s.connectCode) {
            agent = ClaudeAgent(s.connectCode, app.tools.specs, app.tools)
            agentKey = s.connectCode
        }
        return agent!!.apply {
            model = s.model; effort = s.effort; askBeforeSensitive = s.askBeforeActions
            app.tools.humanize = s.humanize
            reviewPrompt = if (s.doubleCheck) ({ app.tools.takeChanges().takeIf { it.isNotEmpty() }?.let { reviewMessage(it, s.humanize) } }) else null
        }
    }

    private fun add(kind: Kind, text: String) { items.add(ChatItem(kind, text)) }

    private val queue = ArrayDeque<String>()

    /** Runs the next message typed while Claude was busy. */
    private fun drain() { if (!busy.value) queue.removeFirstOrNull()?.let { submit(it) } }

    fun submit(raw: String) {
        val text = raw.trim()
        if (text.isEmpty()) return
        if (busy.value) { queue.addLast(text); add(Kind.SYSTEM, "Queued: $text"); return }
        add(Kind.USER, text)
        // Quick commands finish right away, so start the next queued message here.
        if (text.startsWith("/")) { command(text); drain(); return }
        val a = agent() ?: run {
            add(Kind.ERROR, if (app.settings.mcpEnabled)
                "Chatting here needs an API key. You're set up for Claude Code: talk to Claude in Claude Code and it uses these tools. Type /mcp for the connection details."
            else "Not connected. Connect Claude Code or add an API key in Settings (/connect).")
            return
        }
        busy.value = true
        app.tools.beginTurn()
        job = viewModelScope.launch {
            try { a.send(text, app.tools.systemPrompt(), listener) }
            finally { busy.value = false; status.value = ""; drain() }
        }
    }

    fun stop() {
        agent?.cancel(); job?.cancel(); queue.clear()
        approval.value?.answer?.complete(false); approval.value = null
        busy.value = false; status.value = ""; add(Kind.SYSTEM, "Stopped.")
    }

    private val listener = object : AgentListener {
        override fun onAssistantText(text: String) = ui { add(Kind.CLAUDE, text) }
        override fun onToolCall(name: String, input: Map<String, Any?>) = ui {
            val path = input["path"]?.toString() ?: ""
            when (name) {
                // Show code changes as a diff instead of a wall of arguments.
                "file_edit" -> {
                    add(Kind.TOOL, "file_edit($path)")
                    add(Kind.DIFF, diffPreview(input["old_text"]?.toString() ?: "", input["new_text"]?.toString() ?: ""))
                }
                "file_edit_lines" -> {
                    add(Kind.TOOL, "file_edit_lines($path, lines ${input["start_line"]}-${input["end_line"]})")
                    add(Kind.DIFF, diffPreview("", input["new_text"]?.toString() ?: ""))
                }
                "file_write" -> add(Kind.TOOL, "file_write($path, ${(input["content"]?.toString() ?: "").lines().size} lines${if (input["append"] == true) ", append" else ""})")
                else -> add(Kind.TOOL, "$name(${input.entries.joinToString(", ") { "${it.key}=${it.value.toString().take(80)}" }})")
            }
        }
        override fun onToolResult(name: String, result: String, isError: Boolean) = ui {
            add(if (isError) Kind.ERROR else Kind.RESULT, result.lines().take(12).joinToString("\n") +
                if (result.lines().size > 12) "\n… (${result.lines().size} lines)" else "")
        }
        override fun onStatus(status: String) = ui { this@ChatViewModel.status.value = status }
        override fun onNotice(text: String) = ui { add(Kind.SYSTEM, text) }
        override suspend fun requestApproval(name: String, input: Map<String, Any?>): Boolean {
            val d = CompletableDeferred<Boolean>()
            withContext(Dispatchers.Main) { approval.value = Approval(name, input, d) }
            return d.await()
        }
    }

    private fun diffPreview(old: String, new: String): String {
        val lines = (if (old.isEmpty()) emptyList() else old.lines().map { "- $it" }) + new.lines().map { "+ $it" }
        return lines.take(30).joinToString("\n") + if (lines.size > 30) "\n… ${lines.size - 30} more lines" else ""
    }

    private fun ui(block: () -> Unit) { viewModelScope.launch(Dispatchers.Main) { block() } }

    fun answer(allow: Boolean, always: Boolean = false) {
        if (always) app.settings.askBeforeActions = false.also { agent?.askBeforeSensitive = false }
        approval.value?.answer?.complete(allow)
        approval.value = null
    }

    /** Slash commands that run on the phone without asking Claude. */
    private fun command(line: String) {
        val parts = line.split(" ", limit = 2)
        val arg = parts.getOrNull(1)?.trim().orEmpty()
        val s = app.settings
        fun run(block: suspend () -> String) {
            busy.value = true
            viewModelScope.launch {
                val out = try { block() } catch (e: Exception) { "Error: ${e.message}" }
                add(Kind.RESULT, out.ifEmpty { "(no output)" }); busy.value = false; drain()
            }
        }
        when (parts[0]) {
            "/help" -> add(Kind.SYSTEM, HELP)
            "/todo" -> add(Kind.SYSTEM, app.tools.workspace.todos.joinToString("\n") { (st, t) -> "${if (st == "done") "☑" else if (st == "in_progress") "◐" else "☐"} $t" }.ifEmpty { "No plan yet." })
            "/memory" -> add(Kind.SYSTEM, app.tools.workspace.memory())
            "/files" -> run { withContext(Dispatchers.IO) { app.tools.workspace.list(arg) } }
            "/projects" -> run { app.tools.execute("project_list", emptyMap()).text }
            "/project" -> if (arg.isEmpty()) add(Kind.SYSTEM, "Active project: ${app.projects.active.value ?: "none"}. Use /project NAME")
                else run { app.tools.execute("project_open", mapOf("name" to arg)).text.lines().first() }
            "/new" -> run {
                val (n, t) = arg.split(" ", limit = 2).let { it[0] to (it.getOrNull(1)?.trim() ?: "web") }
                if (n.isEmpty()) "usage: /new NAME [web|javascript|shell|blank]"
                else withContext(Dispatchers.IO) { app.projects.create(n, t).also { app.projects.setActive(it.name) }.let { "Created ${it.name} (${it.kind}) in ${app.projects.root.path}" } }
            }
            "/run" -> run {
                val name = arg.ifEmpty { app.projects.active.value ?: "" }
                if (name.isEmpty()) "usage: /run PROJECT" else app.tools.execute("project_run", mapOf("name" to name)).text
            }
            "/clear" -> { agent?.clear(); items.clear(); add(Kind.SYSTEM, "Conversation cleared.") }
            "/model" -> if (arg.isEmpty()) add(Kind.SYSTEM, "Model: ${s.model}\nAvailable: ${ClaudeAgent.MODELS.joinToString()}")
                else { s.model = arg; add(Kind.SYSTEM, "Model set to $arg") }
            "/effort" -> runCatching { Effort.valueOf(arg.uppercase()) }.onSuccess { s.effort = it; add(Kind.SYSTEM, "Effort: $it") }
                .onFailure { add(Kind.SYSTEM, "Effort: ${s.effort}. Use /effort low|medium|high|xhigh|max") }
            "/config" -> run {
                // /config PROJECT [key=value ...]
                val words = arg.split(Regex("\\s+")).filter { it.isNotEmpty() }
                val project = words.firstOrNull() ?: app.projects.active.value ?: ""
                if (project.isEmpty()) "usage: /config PROJECT [key=value ...]"
                else {
                    val changes = words.drop(1).filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') as Any? }
                    app.tools.execute("app_config", mapOf<String, Any?>("project" to project) + changes).text
                }
            }
            "/emu" -> run {
                // /emu devices|apps|status|start DEVICE|open APP|tap TEXT|type TEXT|js CODE|back|home|rotate|logs
                val act = arg.substringBefore(' ').ifEmpty { "status" }
                val rest = arg.substringAfter(' ', "").trim()
                val input = mutableMapOf<String, Any?>("action" to act)
                when (act) {
                    "start" -> if (rest.isNotEmpty()) input["device"] = rest
                    "open" -> input["target"] = rest
                    "tap", "type" -> input["text"] = rest
                    "js" -> input["code"] = rest
                }
                app.tools.execute("emulator", input).text
            }
            "/humanize" -> when (arg) {
                "on" -> { s.humanize = true; add(Kind.SYSTEM, "Humanize coding on: Claude writes code in a natural, hand-written style that matches your project.") }
                "off" -> { s.humanize = false; add(Kind.SYSTEM, "Humanize coding off.") }
                else -> add(Kind.SYSTEM, "Humanize coding: ${if (s.humanize) "on" else "off"}. Use /humanize on|off")
            }
            "/check" -> when (arg) {
                "on" -> { s.doubleCheck = true; add(Kind.SYSTEM, "Double-check on: Claude reviews and tests its changes for bugs before finishing.") }
                "off" -> { s.doubleCheck = false; add(Kind.SYSTEM, "Double-check off.") }
                else -> add(Kind.SYSTEM, "Double-check: ${if (s.doubleCheck) "on" else "off"}. Use /check on|off")
            }
            "/osc" -> run { app.miniOs.run("osctl $arg") }
            "/mode" -> when (arg) {
                "ask" -> { s.askBeforeActions = true; add(Kind.SYSTEM, "Ask mode: Claude asks before phone actions.") }
                "auto" -> { s.askBeforeActions = false; add(Kind.SYSTEM, "Auto mode: Claude acts without asking.") }
                else -> add(Kind.SYSTEM, "Mode: ${if (s.askBeforeActions) "ask" else "auto"}. Use /mode ask|auto")
            }
            "/tools" -> add(Kind.SYSTEM, app.tools.specs.joinToString("\n") { "• ${it.name}${if (it.sensitive) " *" else ""}" } + "\n(* asks first in ask mode)")
            "/status" -> add(Kind.SYSTEM, "API key: ${if (s.hasApiKey) "saved" else "none"}\nClaude Code connection: ${if (app.mcp.running.value) "on" else "off"}\nModel: ${s.model}\nEffort: ${s.effort}\nMode: ${if (s.askBeforeActions) "ask" else "auto"}\nPhone control: ${if (PhoneControlService.isEnabled) "on" else "off"}\nVMs: ${app.vms.vms.value.size}\nDouble-check: ${if (s.doubleCheck) "on" else "off"}\nHumanize coding: ${if (s.humanize) "on" else "off"}\nTurns: ${agent?.turnCount ?: 0}")
            "/apps" -> run { app.appControl.listApps(arg).joinToString("\n") { "${it.label} — ${it.packageName}" } }
            "/open" -> run { withContext(Dispatchers.Main) { app.appControl.launch(arg) } }
            "/screen" -> run { PhoneControlService.instance?.dumpScreen() ?: "Phone control is off (Settings > Accessibility > Claude Dev)." }
            "/back", "/home" -> run { if (PhoneControlService.instance?.global(parts[0].drop(1)) == true) "ok" else "Phone control is off." }
            "/os" -> run { app.miniOs.run(arg) }
            "/js" -> run { app.miniOs.run("js $arg") }
            "/vm" -> run { vmCommand(arg) }
            "/browse" -> { openTab(Tabs.BROWSER); run { app.browser.open(arg.ifEmpty { "https://www.google.com" }) } }
            "/read" -> run { app.browser.readText() }
            "/shell", "/sh" -> run { DevUtils.shell(app, arg) }
            "/http" -> run { val (m, u) = arg.split(" ", limit = 2).let { (it.getOrNull(0) ?: "GET") to (it.getOrNull(1) ?: "") }; DevUtils.http(m, u, emptyMap(), null) }
            "/device" -> add(Kind.RESULT, DevUtils.deviceInfo(app))
            "/logcat" -> run { DevUtils.logcat(80) }
            "/connect", "/settings" -> openTab(Tabs.SETTINGS)
            "/mcp" -> when (arg.lowercase()) {
                "on" -> { app.mcp.setEnabled(true); add(Kind.SYSTEM, "Turning the Claude Code connection on. Type /mcp for the setup command.") }
                "off" -> { app.mcp.setEnabled(false); add(Kind.SYSTEM, "Claude Code connection off.") }
                "installer" -> run { withContext(Dispatchers.IO) { app.mcp.installer.make() }.fold(
                    { "Made ${it.path}: ${it.list()?.sorted()?.joinToString(", ")}\nCopy it to your computer (USB File transfer recommended) and run the installer." },
                    { "Couldn't make the installer: ${it.message}" }) }
                else -> add(Kind.SYSTEM, app.mcp.status())
            }
            "/stop" -> stop()
            else -> add(Kind.ERROR, "Unknown command ${parts[0]}. Type /help")
        }
    }

    private suspend fun vmCommand(arg: String): String {
        val p = arg.split(" ", limit = 3)
        val vms = app.vms
        return when (p.getOrNull(0)) {
            null, "", "list" -> vms.vms.value.joinToString("\n") { "${it.name} ${if (it.running) "RUNNING" else "stopped"} (${it.image})" }.ifEmpty { "No VMs" }
            "create" -> vms.create(p.getOrNull(1) ?: "vm${vms.vms.value.size + 1}", p.getOrNull(2) ?: "dev-sandbox").let { vms.start(it); "Created ${it.name}" }
            "start" -> vms.find(p[1])?.let { vms.start(it) } ?: "No such VM"
            "stop" -> vms.find(p[1])?.let { vms.stop(it) } ?: "No such VM"
            "delete" -> vms.find(p[1])?.let { vms.delete(it) } ?: "No such VM"
            "snapshot" -> vms.find(p[1])?.let { vms.snapshot(it, p.getOrNull(2)) } ?: "No such VM"
            "exec" -> vms.find(p[1])?.let { vms.exec(it, p.getOrNull(2) ?: "ls").output } ?: "No such VM"
            else -> "usage: /vm [list|create NAME [IMAGE]|start|stop|delete|snapshot NAME [LABEL]|exec NAME CMD]"
        }
    }

    companion object {
        /** The automatic double-check request sent to Claude when a turn changed files. */
        fun reviewMessage(changes: List<String>, humanize: Boolean = false): String = """
            [Automatic double-check from Claude Dev, not typed by the user]
            You changed: ${changes.take(30).joinToString(", ")}${if (changes.size > 30) " and ${changes.size - 30} more" else ""}.
            Before you finish, double-check your work for bugs:
            1. Re-read what you changed and look for logic errors, typos, wrong names or paths, missing pieces and unhandled edge cases.
            2. Run code_check on changed code, and actually run or test what you built (project_run, browser_read, browser_screenshot,
               os_test, minios, vm_exec) instead of assuming it works.
            3. Fix anything you find and test it again.${if (humanize) "\n            4. Humanize coding is on: make sure the code reads as hand-written and matches the project's style (see the rules)." else ""}
            Then give the user a short final summary: what you checked, and what you fixed (if everything was already right, say so in one line).
        """.trimIndent()

        val WELCOME = """
            ✻ Welcome to Claude Dev
            Ask Claude to build, test and run code, browse the web, or use apps on your phone.
            Your projects are saved in Documents/Claude Projects.
            Type /help for commands.
        """.trimIndent()
        val HELP = """
            Chat
              /help /clear /status /stop /tools /todo /memory
              /model [id]    /effort low|medium|high|xhigh|max
              /mode ask|auto (ask before phone actions)
              /check on|off  double-check changes for bugs
              /humanize on|off  code that reads as hand-written
              /connect       Claude Code connection, API key & settings
              /mcp [on|off|installer]  Claude Code connection; installer = folder for a computer
            Projects (Documents/Claude Projects)
              /projects   /project NAME (set active)   /files [PATH]
              /new NAME [web|javascript|shell|blank]   /run [NAME]
              /config NAME [key=value ...]   app config (app.json)
            Phone
              /apps [filter]  /open APP  /screen  /back  /home
            Dev
              /vm list|create|start|stop|delete|snapshot|exec
              /os CMD   /js CODE   /shell CMD   /http METHOD URL
              /osc list|boot NAME|shutdown|info   (OS Creator)
              /emu devices|start DEVICE|open APP|tap TEXT|rotate|back|home|logs
              /browse URL   /read   /device   /logcat
        """.trimIndent()
    }
}

@Composable
fun ChatScreen(openTab: (Int) -> Unit, vm: ChatViewModel = viewModel()) {
    vm.openTab = openTab
    val startup = ClaudeDevApp.instance.startupCommands
    LaunchedEffect(startup.size) {
        while (startup.isNotEmpty()) vm.submit(startup.removeAt(0))
    }
    var input by remember { mutableStateOf(TextFieldValue("")) }
    val draft = ClaudeDevApp.instance.chatDraft
    LaunchedEffect(draft.value) {
        if (draft.value.isNotEmpty()) { input = TextFieldValue(draft.value, TextRange(draft.value.length)); draft.value = "" }
    }
    val list = rememberLazyListState()
    LaunchedEffect(vm.items.size) { if (vm.items.isNotEmpty()) list.animateScrollToItem(vm.items.size - 1) }

    Column(Modifier.fillMaxSize().background(C.Bg)) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp), state = list) {
            item { Spacer(Modifier.height(8.dp)) }
            items(vm.items) { ChatRow(it) }
        }
        if (vm.status.value.isNotEmpty()) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 2.dp, color = C.Orange)
                Spacer(Modifier.width(8.dp))
                Text(vm.status.value, style = Mono.copy(color = C.Orange))
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(8.dp).background(C.Surface, RoundedCornerShape(12.dp)).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(">", style = Mono.copy(color = C.Orange, fontWeight = FontWeight.Bold))
            TextField(
                value = input, onValueChange = { input = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("Ask Claude or type /help", style = Mono.copy(color = C.Muted)) },
                textStyle = Mono,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = C.Surface, unfocusedContainerColor = C.Surface,
                    focusedIndicatorColor = C.Surface, unfocusedIndicatorColor = C.Surface,
                ),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { vm.submit(input.text); input = TextFieldValue("") }),
                maxLines = 6,
            )
            if (vm.busy.value) IconButton(onClick = { vm.stop() }) { Icon(Icons.Default.Stop, "Stop", tint = C.Red) }
            else IconButton(onClick = { vm.submit(input.text); input = TextFieldValue("") }) { Icon(Icons.AutoMirrored.Filled.Send, "Send", tint = C.Orange) }
        }
    }

    vm.approval.value?.let { a ->
        AlertDialog(
            onDismissRequest = { vm.answer(false) },
            title = { Text("Allow ${a.tool}?") },
            text = { Text(a.input.entries.joinToString("\n") { "${it.key}: ${it.value}" }.ifEmpty { "(no arguments)" }, style = Mono) },
            confirmButton = { TextButton(onClick = { vm.answer(true) }) { Text("Allow") } },
            dismissButton = {
                Row {
                    TextButton(onClick = { vm.answer(true, always = true) }) { Text("Always") }
                    TextButton(onClick = { vm.answer(false) }) { Text("Deny") }
                }
            },
        )
    }
}

@Composable
private fun ChatRow(item: ChatItem) {
    if (item.kind == Kind.DIFF) {
        Column(Modifier.fillMaxWidth().padding(start = 24.dp, top = 2.dp, bottom = 2.dp).background(C.Surface, RoundedCornerShape(6.dp)).padding(4.dp)) {
            item.text.lines().forEach { l ->
                val (bg, fg) = when {
                    l.startsWith("+") -> androidx.compose.ui.graphics.Color(0x3332A852) to C.Green
                    l.startsWith("-") -> androidx.compose.ui.graphics.Color(0x33E5675C) to C.Red
                    else -> androidx.compose.ui.graphics.Color.Transparent to C.Muted
                }
                Text(l, style = Mono.copy(color = fg, fontSize = 12.sp), maxLines = 1, softWrap = false,
                    modifier = Modifier.fillMaxWidth().background(bg).padding(horizontal = 4.dp))
            }
        }
        return
    }
    val (prefix, color) = when (item.kind) {
        Kind.USER -> "> " to C.Text
        Kind.CLAUDE -> "⏺ " to C.Text
        Kind.TOOL -> "⏺ " to C.Green
        Kind.RESULT -> "  ⎿ " to C.Muted
        Kind.ERROR -> "  ⎿ " to C.Red
        Kind.SYSTEM -> "" to C.Orange
        Kind.DIFF -> "" to C.Muted
    }
    val bg = if (item.kind == Kind.USER) C.Surface else C.Bg
    SelectionContainer {
        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp).background(bg, RoundedCornerShape(6.dp)).padding(6.dp)) {
            Text(prefix, style = Mono.copy(color = if (item.kind == Kind.CLAUDE) C.Orange else color))
            Text(item.text, style = Mono.copy(color = color))
        }
    }
}
