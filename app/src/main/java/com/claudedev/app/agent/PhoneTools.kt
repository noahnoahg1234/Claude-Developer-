package com.claudedev.app.agent

import android.content.Context
import android.content.res.Resources
import com.claudedev.app.ClaudeDevApp
import com.claudedev.app.Tabs
import com.claudedev.app.browser.BrowserController
import com.claudedev.app.minios.MiniOs
import com.claudedev.app.phone.AppControl
import com.claudedev.app.phone.Hardware
import com.claudedev.app.phone.Workspace
import com.claudedev.app.phone.PhoneControlService
import com.claudedev.app.projects.CodeTools
import com.claudedev.app.vm.VmManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

private fun str(desc: String) = mapOf("type" to "string", "description" to desc)
private fun int(desc: String) = mapOf("type" to "integer", "description" to desc)
private fun bool(desc: String) = mapOf("type" to "boolean", "description" to desc)
private fun arr(desc: String, item: Map<String, Any>) = mapOf("type" to "array", "description" to desc, "items" to item)
private fun enumOf(desc: String, vararg v: String) = mapOf("type" to "string", "enum" to v.toList(), "description" to desc)

/** Every tool Claude Dev gives Claude, plus the code that runs each one. */
class PhoneTools(
    private val context: Context,
    private val apps: AppControl,
    private val vms: VmManager,
    private val os: MiniOs,
    private val browser: BrowserController,
    private val hw: Hardware,
    val workspace: Workspace,
) : ToolExecutor {
    private val projects get() = workspace.projects

    val specs: List<ToolSpec> = listOf(
        // --- Phone ---
        ToolSpec("phone_list_apps", "List apps installed on the phone (label and package name).",
            mapOf("filter" to str("Optional text to filter by name or package"))),
        ToolSpec("phone_open_app", "Open an installed app by name or package name.",
            mapOf("app" to str("App name (e.g. 'Chrome') or package (e.g. 'com.android.chrome')")), listOf("app"), sensitive = true),
        ToolSpec("phone_read_screen", "Read what is on the phone screen right now, as a numbered list of UI elements with their center coordinates. Call this after every action to see the result.",
            emptyMap()),
        ToolSpec("phone_tap", "Tap on the screen. Give an element number from phone_read_screen, or visible text, or x/y coordinates.",
            mapOf("element" to int("Element number from phone_read_screen"), "text" to str("Visible text to tap"),
                "x" to int("X coordinate"), "y" to int("Y coordinate"), "long_press" to bool("Long-press instead of tap")), sensitive = true),
        ToolSpec("phone_type", "Type text into a text field (the element number, or the focused field).",
            mapOf("text" to str("Text to enter"), "element" to int("Element number of the field")), listOf("text"), sensitive = true),
        ToolSpec("phone_swipe", "Swipe the screen in a direction, or between two points.",
            mapOf("direction" to enumOf("Swipe direction", "up", "down", "left", "right"),
                "x1" to int("start x"), "y1" to int("start y"), "x2" to int("end x"), "y2" to int("end y")), sensitive = true),
        ToolSpec("phone_scroll", "Scroll a scrollable list forward (down) or backward (up).",
            mapOf("direction" to enumOf("Direction", "down", "up"), "element" to int("Optional element number")), listOf("direction"), sensitive = true),
        ToolSpec("phone_button", "Press a system button.",
            mapOf("button" to enumOf("Button", "back", "home", "recents", "notifications", "quick_settings", "screenshot", "lock")), listOf("button"), sensitive = true),
        ToolSpec("phone_intent", "Send an Android intent, e.g. action 'android.intent.action.VIEW' with data 'https://…', 'tel:…', 'geo:…', or 'android.intent.action.SEND' with text.",
            mapOf("action" to str("Intent action"), "data" to str("Data URI"), "text" to str("EXTRA_TEXT"), "package" to str("Target package")), listOf("action"), sensitive = true),
        ToolSpec("device_info", "Get device model, Android version, CPU, memory and storage.", emptyMap()),
        ToolSpec("wait", "Wait a number of seconds (max 30), e.g. for an app to load.", mapOf("seconds" to int("Seconds")), listOf("seconds")),
        ToolSpec("shell", "Run a command in the phone's shell (toybox, not root). By default it runs in a private scratch folder; set 'dir' to run inside a Claude Projects folder, e.g. a project name.",
            mapOf("command" to str("Shell command"), "dir" to str("Optional folder inside Claude Projects to run in")), listOf("command"), sensitive = true),

        // --- VM Manager ---
        ToolSpec("vm_list", "List VMs with status, image and disk use.", emptyMap()),
        ToolSpec("vm_create", "Create a new sandbox VM. Images: toybox-shell, dev-sandbox, web-server, blank.",
            mapOf("name" to str("VM name"), "image" to str("Image name")), listOf("name")),
        ToolSpec("vm_control", "Control a VM: start, stop, delete, snapshot, restore, clone, snapshots.",
            mapOf("vm" to str("VM name or id"), "action" to enumOf("Action", "start", "stop", "delete", "snapshot", "restore", "clone", "snapshots"),
                "arg" to str("Snapshot label for snapshot/restore, or new name for clone")), listOf("vm", "action"), sensitive = true),
        ToolSpec("vm_exec", "Run a shell command inside a running VM. VM paths (/home, /projects, /tmp, /bin, /etc) map to the VM's own folders; cwd persists between calls via cd.",
            mapOf("vm" to str("VM name or id"), "command" to str("Command")), listOf("vm", "command")),
        ToolSpec("vm_write_file", "Write a file inside a VM (paths are VM paths like /projects/app.sh).",
            mapOf("vm" to str("VM"), "path" to str("Path"), "content" to str("File content")), listOf("vm", "path", "content")),
        ToolSpec("vm_read_file", "Read a file inside a VM.", mapOf("vm" to str("VM"), "path" to str("Path")), listOf("vm", "path")),

        // --- Mini OS ---
        ToolSpec("minios", "Run a Mini OS shell command (type 'help' for the list). Supports pipes, >, &&, js, run, open, pkg.",
            mapOf("command" to str("Command line")), listOf("command")),
        ToolSpec("minios_write_file", "Write a file in the Mini OS file system, e.g. an app at /apps/NAME/index.html or a script /home/test.js.",
            mapOf("path" to str("Path"), "content" to str("Content")), listOf("path", "content")),
        ToolSpec("minios_read_file", "Read a file from the Mini OS.", mapOf("path" to str("Path")), listOf("path")),
        ToolSpec("minios_run_js", "Evaluate JavaScript in the Mini OS engine and return console output and the result.",
            mapOf("code" to str("JavaScript code")), listOf("code")),

        // --- Browser ---
        ToolSpec("browser_open", "Open a URL (or search terms) in the Claude Dev browser and wait for it to load.",
            mapOf("url" to str("URL or search query")), listOf("url")),
        ToolSpec("browser_read", "Read the visible text of the current browser page.", emptyMap()),
        ToolSpec("browser_links", "List links on the current page.", emptyMap()),
        ToolSpec("browser_click", "Click an element by CSS selector or by its visible text.",
            mapOf("target" to str("CSS selector or button/link text")), listOf("target")),
        ToolSpec("browser_type", "Type into an input by CSS selector, optionally submitting its form.",
            mapOf("selector" to str("CSS selector"), "text" to str("Text"), "submit" to bool("Submit the form")), listOf("selector", "text")),
        ToolSpec("browser_js", "Run JavaScript on the current page and return the result.", mapOf("code" to str("JS expression")), listOf("code")),
        ToolSpec("browser_nav", "Go back, forward or reload.", mapOf("action" to enumOf("Action", "back", "forward", "reload")), listOf("action")),
        ToolSpec("browser_screenshot", "See the current browser page as an image, e.g. to check how a web project you built looks.", emptyMap()),

        // --- Seeing the phone ---
        ToolSpec("phone_screenshot", "Take a screenshot of the phone screen and look at it (Android 11+). Use it when phone_read_screen is not enough, e.g. for images, games, maps or canvas apps. The reply says how to turn image pixels into tap coordinates.",
            emptyMap()),
        ToolSpec("phone_wait_for", "Wait until some text appears on screen (up to 'seconds', default 10). Use after opening apps or pages.",
            mapOf("text" to str("Text to wait for"), "seconds" to int("Timeout in seconds")), listOf("text")),
        ToolSpec("phone_notifications", "Read the latest notifications the phone received (captured while phone control is on).", emptyMap()),

        // --- Hardware ---
        ToolSpec("phone_hardware", "Use phone hardware: battery, network, flashlight on/off, media volume (get or set 0-100), vibrate.",
            mapOf("action" to enumOf("What to do", "battery", "network", "torch_on", "torch_off", "volume", "vibrate"),
                "value" to int("Volume percent for 'volume', or milliseconds for 'vibrate'")), listOf("action"), sensitive = true),
        ToolSpec("phone_clipboard", "Read or write the clipboard.",
            mapOf("action" to enumOf("get or set", "get", "set"), "text" to str("Text to copy for 'set'")), listOf("action")),
        ToolSpec("speak", "Say text out loud with the phone's text-to-speech.", mapOf("text" to str("What to say")), listOf("text")),
        ToolSpec("set_alarm", "Set an alarm (hour + minute) or a countdown timer (seconds) in the phone's Clock app.",
            mapOf("hour" to int("Alarm hour 0-23"), "minute" to int("Alarm minute"), "timer_seconds" to int("Timer length instead of an alarm"),
                "label" to str("Label")), sensitive = true),

        // --- Projects (the Claude Projects folder on the phone) ---
        ToolSpec("project_list", "List the projects in the Claude Projects folder, with type, size and which one is active.", emptyMap()),
        ToolSpec("project_create", "Create a new project folder from a template: web (index.html, style.css, app.js), javascript (main.js), shell (main.sh) or blank.",
            mapOf("name" to str("Project name (letters, numbers, - _ .)"), "template" to enumOf("Template", "web", "javascript", "shell", "blank"),
                "description" to str("One line about the project")), listOf("name")),
        ToolSpec("project_open", "Make a project the active one and see its files and notes. Do this before working on a project.",
            mapOf("name" to str("Project name")), listOf("name")),
        ToolSpec("project_run", "Run a project or one of its files and return the output. Web pages (.html) open in the Claude Dev browser and return console logs, so you can test them further with browser_read, browser_click and browser_js. .js runs in the JavaScript engine; .sh runs in the phone shell inside the project folder.",
            mapOf("name" to str("Project name"), "file" to str("Optional file inside the project; default index.html, main.js or main.sh")), listOf("name")),
        ToolSpec("project_export", "Zip a project to Claude Projects/Exports/NAME.zip so the user can share it.",
            mapOf("name" to str("Project name")), listOf("name")),

        // --- Files in Claude Projects, memory and plan ---
        ToolSpec("file_list", "List files in the Claude Projects folder. Paths are relative to it, e.g. 'my-app' or 'my-app/src'.",
            mapOf("path" to str("Folder, default the whole Claude Projects folder"))),
        ToolSpec("file_read", "Read a text file, e.g. 'my-app/index.html'. Use start_line/end_line for big files.",
            mapOf("path" to str("Path"), "start_line" to int("First line (1-based)"), "end_line" to int("Last line")), listOf("path")),
        ToolSpec("file_write", "Create or overwrite a file (folders are created). Set append=true to add to the end.",
            mapOf("path" to str("Path"), "content" to str("Content"), "append" to bool("Append instead of overwrite")), listOf("path", "content")),
        ToolSpec("file_edit", "Replace one exact piece of text in a file (it must appear exactly once).",
            mapOf("path" to str("Path"), "old_text" to str("Exact text to replace"), "new_text" to str("Replacement")), listOf("path", "old_text", "new_text")),
        ToolSpec("file_search", "Search file contents for a regex or text. Returns path:line: text.",
            mapOf("query" to str("Regex or plain text"), "path" to str("Folder to search, default everything")), listOf("query")),
        ToolSpec("file_find", "Find files by name pattern, e.g. '*.js' or 'my-app/**/*.css'.",
            mapOf("pattern" to str("Glob pattern")), listOf("pattern")),
        ToolSpec("file_move", "Move or rename a file or folder.", mapOf("from" to str("From"), "to" to str("To")), listOf("from", "to")),
        ToolSpec("file_copy", "Copy a file or folder.", mapOf("from" to str("From"), "to" to str("To")), listOf("from", "to")),
        ToolSpec("file_delete", "Delete a file or folder.", mapOf("path" to str("Path")), listOf("path"), sensitive = true),
        ToolSpec("file_edit_lines", "Replace lines start_line..end_line (1-based, inclusive) with new_text. To insert without removing anything, set end_line = start_line - 1. Read the file with line numbers first.",
            mapOf("path" to str("Path"), "start_line" to int("First line to replace"), "end_line" to int("Last line to replace"),
                "new_text" to str("Replacement text (may be several lines, or empty to delete)")), listOf("path", "start_line", "end_line", "new_text")),
        ToolSpec("file_history", "List saved versions of a file. A version is kept before every change you or the user make, so mistakes can be undone.",
            mapOf("path" to str("Path")), listOf("path")),
        ToolSpec("file_diff", "Show what changed in a file: the current file against a saved version (default the latest), or against another file.",
            mapOf("path" to str("Path"), "version" to int("Version number from file_history (1 = latest)"), "other_path" to str("Compare with this file instead")), listOf("path")),
        ToolSpec("file_restore", "Put back a saved version of a file (the current content is kept as a version too).",
            mapOf("path" to str("Path"), "version" to int("Version number from file_history, default 1")), listOf("path")),
        ToolSpec("code_outline", "List the classes, functions, CSS rules or headings in a code file with line numbers. Fast way to find your way around big files.",
            mapOf("path" to str("Path")), listOf("path")),
        ToolSpec("code_check", "Check a file for syntax errors: JavaScript, JSON, HTML tags, CSS, shell (sh -n), and bracket balance for Kotlin/Java/C-like code. Run it after editing.",
            mapOf("path" to str("Path")), listOf("path")),
        ToolSpec("file_download", "Download a file from the internet into Claude Projects (max 25 MB), e.g. a library or an image.",
            mapOf("url" to str("URL"), "path" to str("Where to save it, e.g. my-app/lib/chart.js")), listOf("url", "path")),
        ToolSpec("file_unzip", "Extract a .zip in Claude Projects.", mapOf("path" to str("The .zip file"), "dest" to str("Folder to extract to, default next to the zip")), listOf("path")),
        ToolSpec("memory_read", "Read your long-term memory: notes you saved about the user and their projects in past conversations. Check it at the start of new tasks.",
            emptyMap()),
        ToolSpec("memory_save", "Save a note to long-term memory so you remember it in future conversations (preferences, project facts). replace=true rewrites the whole memory.",
            mapOf("note" to str("The note"), "replace" to bool("Replace all memory with this text")), listOf("note")),
        ToolSpec("todo_write", "Write your task plan for multi-step work. Send the whole list each time with each item's status. The user sees it in the chat.",
            mapOf("items" to arr("Tasks", mapOf("type" to "object", "properties" to mapOf(
                "task" to str("What to do"), "status" to enumOf("Status", "pending", "in_progress", "done")),
                "required" to listOf("task", "status")))), listOf("items")),

        // --- Showing things to the user ---
        ToolSpec("show_user", "Switch Claude Dev to a screen so the user can see your work: chat, projects, files, browser, vms, minios, dev or settings. With 'path', opens that file or folder in the code editor (and jumps to 'line').",
            mapOf("screen" to enumOf("Screen", "chat", "projects", "files", "browser", "vms", "minios", "dev", "settings"),
                "path" to str("Optional file or folder in Claude Projects to open"), "line" to int("Line to show in the file")), listOf("screen")),
        ToolSpec("notify", "Post a phone notification, e.g. when a long task is done.",
            mapOf("title" to str("Title"), "text" to str("Text")), listOf("title")),

        // --- Dev tools ---
        ToolSpec("dev_convert", "Quick conversions: base64_encode, base64_decode, url_encode, url_decode, sha256, sha1, md5, json_format, json_minify, uuid, now (current time), unix_to_date, html_escape.",
            mapOf("op" to enumOf("Operation", "base64_encode", "base64_decode", "url_encode", "url_decode", "sha256", "sha1", "md5",
                "json_format", "json_minify", "uuid", "now", "unix_to_date", "html_escape"), "text" to str("Input text")), listOf("op")),
        ToolSpec("http_request", "Make an HTTP request (API testing).",
            mapOf("method" to str("GET, POST, PUT, PATCH, DELETE"), "url" to str("URL"),
                "headers" to mapOf("type" to "object", "description" to "Header map"), "body" to str("Request body")),
            listOf("method", "url")),
    )

    private fun service(): PhoneControlService = PhoneControlService.instance
        ?: throw IllegalStateException("Phone control is off. Ask the user to enable 'Claude Dev' in Settings > Accessibility (Settings tab in the app has a shortcut).")

    private fun Map<String, Any?>.s(k: String) = this[k]?.toString()
    private fun Map<String, Any?>.i(k: String) = (this[k] as? Number)?.toInt() ?: this[k]?.toString()?.toDoubleOrNull()?.toInt()
    private fun Map<String, Any?>.b(k: String) = this[k] == true || this[k]?.toString() == "true"
    private fun vm(input: Map<String, Any?>) = vms.find(input.s("vm") ?: "") ?: throw IllegalArgumentException("No VM named ${input.s("vm")}")

    override suspend fun execute(name: String, input: Map<String, Any?>): ToolOutput = when (name) {
        "phone_screenshot" -> {
            val shot = service().screenshot() ?: throw IllegalStateException("Screenshot failed (needs Android 11+, and the screen must be on).")
            val f = shot.screenW.toFloat() / shot.imageW
            ToolOutput("Screen ${shot.screenW}x${shot.screenH} px, image ${shot.imageW}x${shot.imageH}. " +
                "To tap a point in the image, multiply its x and y by ${"%.3f".format(f)} and use phone_tap with x/y.", shot.jpegBase64)
        }
        "browser_screenshot" -> {
            val jpeg = browser.screenshot() ?: throw IllegalStateException(
                "Couldn't capture the page. Open it with show_user(screen=browser) and try again.")
            ToolOutput("Browser page: ${browser.pageTitle.value} — ${browser.pageUrl.value}", jpeg)
        }
        else -> ToolOutput(text(name, input))
    }

    private val history get() = projects.history

    /** Syntax check for a file's text (used by code_check and the editor). */
    suspend fun checkCode(name: String, text: String): String {
        CodeTools.check(name, text)?.let { return it }
        return when (name.substringAfterLast('.', "").lowercase()) {
            "js", "mjs", "cjs" -> {
                val r = os.evalJs("(function(){try{new Function(${org.json.JSONObject.quote(text)});return 'OK: no syntax errors'}" +
                    "catch(e){return 'Syntax error: '+e.message}})()")
                if (r.contains("import statement") || r.contains("'export'")) "Uses ES modules (import/export); can't check modules here." else r
            }
            "sh", "bash" -> withContext(Dispatchers.IO) {
                val tmp = File.createTempFile("check", ".sh", context.cacheDir)
                try { tmp.writeText(text); DevUtils.shell(context, "sh -n '${tmp.path}' && echo 'OK: no syntax errors'").replace(tmp.path, name) }
                finally { tmp.delete() }
            }
            else -> "Can't check .${name.substringAfterLast('.', "")} files here."
        }
    }

    private fun version(f: File, n: Int?): File {
        val vs = history.versions(f)
        require(vs.isNotEmpty()) { "No saved versions of ${projects.relative(f)}" }
        val i = (n ?: 1)
        require(i in 1..vs.size) { "Version must be 1..${vs.size}" }
        return vs[i - 1]
    }

    private suspend fun text(name: String, input: Map<String, Any?>): String = when (name) {
        "phone_wait_for" -> if (service().waitForText(input.s("text")!!, (input.i("seconds") ?: 10).coerceIn(1, 60) * 1000L))
            "\"${input.s("text")}\" is on screen." else "Timed out: \"${input.s("text")}\" did not appear."
        "phone_notifications" -> synchronized(PhoneControlService.notifications) {
            PhoneControlService.notifications.toList().takeLast(30).joinToString("\n")
        }.ifEmpty { if (PhoneControlService.isEnabled) "No notifications captured yet." else "Phone control is off, so notifications are not captured." }
        "phone_hardware" -> withContext(Dispatchers.Main) {
            when (input.s("action")) {
                "battery" -> hw.battery()
                "network" -> hw.network()
                "torch_on" -> hw.torch(true)
                "torch_off" -> hw.torch(false)
                "volume" -> hw.volume(input.i("value"))
                "vibrate" -> hw.vibrate((input.i("value") ?: 300).toLong())
                else -> throw IllegalArgumentException("Unknown action")
            }
        }
        "phone_clipboard" -> withContext(Dispatchers.Main) {
            if (input.s("action") == "set") hw.clipboardSet(input.s("text") ?: "") else hw.clipboardGet()
        }
        "speak" -> withContext(Dispatchers.Main) { hw.speak(input.s("text") ?: "") }
        "set_alarm" -> withContext(Dispatchers.Main) {
            val secs = input.i("timer_seconds")
            val intent = if (secs != null) hw.timer(secs, input.s("label"))
                else hw.alarm(input.i("hour") ?: throw IllegalArgumentException("hour is required"), input.i("minute") ?: 0, input.s("label"))
            try { context.startActivity(intent); if (secs != null) "Timer set for ${secs}s" else "Alarm set for %02d:%02d".format(input.i("hour"), input.i("minute") ?: 0) }
            catch (e: android.content.ActivityNotFoundException) { "No clock app can set alarms." }
        }
        "file_list" -> withContext(Dispatchers.IO) { workspace.list(input.s("path") ?: "") }
        "file_read" -> withContext(Dispatchers.IO) {
            val f = workspace.resolve(input.s("path")!!)
            require(f.isFile) { "No such file: ${input.s("path")}" }
            val from = input.i("start_line"); val to = input.i("end_line")
            if (from == null && to == null) f.readText()
            else f.readLines().let { l ->
                val a = (from ?: 1).coerceAtLeast(1); val b = (to ?: l.size).coerceAtMost(l.size)
                (a..b).joinToString("\n") { "$it\t${l[it - 1]}" }.ifEmpty { "(no lines in range; file has ${l.size})" }
            }
        }
        "file_write" -> withContext(Dispatchers.IO) {
            val f = workspace.resolve(input.s("path")!!); f.parentFile?.mkdirs()
            history.backup(f)
            if (input.b("append")) f.appendText(input.s("content") ?: "") else f.writeText(input.s("content") ?: "")
            "Wrote ${f.length()} bytes to ${input.s("path")}"
        }
        "file_edit" -> withContext(Dispatchers.IO) {
            val f = workspace.resolve(input.s("path")!!)
            val old = input.s("old_text")!!; val body = f.readText()
            require(old.isNotEmpty()) { "old_text is empty" }
            var n = 0; var at = body.indexOf(old)
            while (at >= 0) { n++; at = body.indexOf(old, at + old.length) }
            when (n) {
                0 -> throw IllegalArgumentException("old_text not found")
                1 -> { history.backup(f); f.writeText(body.replace(old, input.s("new_text") ?: "")); "Edited ${input.s("path")}" }
                else -> throw IllegalArgumentException("old_text appears $n times; include more context")
            }
        }
        "file_delete" -> withContext(Dispatchers.IO) {
            val f = workspace.resolve(input.s("path")!!)
            if (f == workspace.root.canonicalFile) throw IllegalArgumentException("Won't delete the Claude Projects folder")
            if (f.isFile) history.backup(f)
            if (f.deleteRecursively()) "Deleted ${input.s("path")}".also { projects.changed() } else "Nothing to delete"
        }
        "file_edit_lines" -> withContext(Dispatchers.IO) {
            val f = workspace.resolve(input.s("path")!!)
            require(f.isFile) { "No such file: ${input.s("path")}" }
            val lines = f.readText().split("\n").toMutableList()
            val a = input.i("start_line") ?: throw IllegalArgumentException("start_line is required")
            val b = input.i("end_line") ?: a
            require(a in 1..lines.size + 1) { "start_line must be 1..${lines.size + 1}" }
            require(b in (a - 1)..lines.size) { "end_line must be ${a - 1}..${lines.size}" }
            val newText = input.s("new_text") ?: ""
            history.backup(f)
            repeat(b - a + 1) { lines.removeAt(a - 1) }
            if (newText.isNotEmpty() || b < a) lines.addAll(a - 1, newText.split("\n"))
            f.writeText(lines.joinToString("\n"))
            val added = if (newText.isEmpty() && b >= a) 0 else newText.split("\n").size
            "Replaced ${b - a + 1} line(s) at $a with $added line(s). File now has ${lines.size} lines."
        }
        "file_history" -> withContext(Dispatchers.IO) {
            val f = workspace.resolve(input.s("path")!!)
            history.versions(f).mapIndexed { i, v -> "${i + 1}: ${history.label(v)} (${v.length()} B)" }
                .joinToString("\n").ifEmpty { "No saved versions yet." }
        }
        "file_diff" -> withContext(Dispatchers.IO) {
            val f = workspace.resolve(input.s("path")!!)
            val other = input.s("other_path")?.takeIf { it.isNotBlank() }
            if (other != null) CodeTools.diffText(workspace.resolve(other).readText(), f.readText())
            else CodeTools.diffText(version(f, input.i("version")).readText(), if (f.exists()) f.readText() else "")
        }
        "file_restore" -> withContext(Dispatchers.IO) {
            val f = workspace.resolve(input.s("path")!!)
            val v = version(f, input.i("version"))
            history.restore(f, v)
            "Restored ${input.s("path")} to the version from ${history.label(v)}"
        }
        "code_outline" -> withContext(Dispatchers.IO) {
            val f = workspace.resolve(input.s("path")!!)
            CodeTools.outline(f.name, f.readText())
        }
        "code_check" -> {
            val f = workspace.resolve(input.s("path")!!)
            checkCode(f.name, withContext(Dispatchers.IO) { f.readText() })
        }
        "file_download" -> withContext(Dispatchers.IO) {
            val f = workspace.resolve(input.s("path")!!)
            require(!f.isDirectory) { "path is a folder; give a file name" }
            f.parentFile?.mkdirs(); history.backup(f)
            DevUtils.download(input.s("url")!!, f, 25_000_000L).also { projects.changed() }
        }
        "file_unzip" -> withContext(Dispatchers.IO) {
            val zip = workspace.resolve(input.s("path")!!)
            require(zip.isFile) { "No such file: ${input.s("path")}" }
            val dest = input.s("dest")?.takeIf { it.isNotBlank() }?.let { workspace.resolve(it) } ?: File(zip.parentFile, zip.nameWithoutExtension)
            DevUtils.unzip(zip, dest).let { "Extracted $it files to ${projects.relative(dest)}" }.also { projects.changed() }
        }
        "dev_convert" -> DevUtils.convert(input.s("op")!!, input.s("text") ?: "")
        "file_search" -> withContext(Dispatchers.IO) { search(input.s("query")!!, input.s("path") ?: "") }
        "file_find" -> withContext(Dispatchers.IO) {
            val rx = globToRegex(input.s("pattern")!!)
            val hasSlash = input.s("pattern")!!.contains('/')
            val base = workspace.root.canonicalFile
            base.walkTopDown().onEnter { it == base || !it.name.startsWith(".") }.filter { it != base && !it.name.startsWith(".") }
                .map { projects.relative(it) to it }
                .filter { (rel, f) -> rx.matches(if (hasSlash) rel else f.name) }
                .take(300).joinToString("\n") { (rel, f) -> rel + if (f.isDirectory) "/" else "" }.ifEmpty { "No matches" }
        }
        "file_move", "file_copy" -> withContext(Dispatchers.IO) {
            val from = workspace.resolve(input.s("from")!!); var to = workspace.resolve(input.s("to")!!)
            require(from.exists()) { "No such file: ${input.s("from")}" }
            require(from != workspace.root.canonicalFile) { "Can't move the Claude Projects folder" }
            if (to.isDirectory) to = File(to, from.name)
            require(!to.path.startsWith(from.path + File.separator)) { "Can't put a folder inside itself" }
            to.parentFile?.mkdirs()
            if (to.isFile) history.backup(to)
            if (from.isFile && name == "file_move") history.backup(from)
            from.copyRecursively(to, overwrite = true)
            if (name == "file_move") from.deleteRecursively()
            projects.changed()
            "${if (name == "file_move") "Moved" else "Copied"} to ${projects.relative(to)}"
        }
        "project_list" -> withContext(Dispatchers.IO) {
            projects.list().joinToString("\n") {
                "${it.name}${if (it.name == projects.active.value) " (active)" else ""} — ${it.kind}, ${it.files} files, ${if (it.bytes < 1024) "${it.bytes} B" else "${it.bytes / 1024} KB"}" +
                    if (it.description.isNotEmpty()) " — ${it.description}" else ""
            }.ifEmpty { "No projects yet. Create one with project_create." } + "\nFolder: ${projects.root.path}"
        }
        "project_create" -> withContext(Dispatchers.IO) {
            val p = projects.create(input.s("name")!!, input.s("template") ?: "blank", input.s("description") ?: "")
            projects.setActive(p.name)
            "Created project ${p.name} (${p.kind}) and made it active.\n" + workspace.list(p.name)
        }
        "project_open" -> withContext(Dispatchers.IO) {
            val p = projects.find(input.s("name")!!) ?: throw IllegalArgumentException("No project named ${input.s("name")}. Use project_list.")
            projects.setActive(p.name)
            val notes = listOf("README.md", "notes.md", "README.txt").map { File(p.dir, it) }.firstOrNull { it.isFile }
            "Active project: ${p.name} (${p.kind})${if (p.description.isNotEmpty()) " — ${p.description}" else ""}\n" +
                "Files (paths start with ${p.name}/):\n" + workspace.list(p.name) +
                (notes?.let { "\n\n${it.name}:\n" + it.readText().take(4000) } ?: "")
        }
        "project_run" -> {
            val p = projects.find(input.s("name")!!) ?: throw IllegalArgumentException("No project named ${input.s("name")}")
            val f = input.s("file")?.let { projects.resolve("${p.name}/$it") } ?: projects.entryPoint(p.dir)
                ?: throw IllegalArgumentException("Nothing to run: add index.html, main.js or main.sh, or pass 'file'.")
            runFile(f)
        }
        "project_export" -> withContext(Dispatchers.IO) {
            val z = projects.export(input.s("name")!!)
            "Exported to ${z.path} (${z.length() / 1024} KB)"
        }
        "show_user" -> withContext(Dispatchers.Main) {
            val app = context as ClaudeDevApp
            var tab = Tabs.byName(input.s("screen") ?: "chat")
            input.s("path")?.takeIf { it.isNotBlank() }?.let { path ->
                val f = workspace.resolve(path)
                require(f.exists()) { "No such file: $path" }
                if (f.isDirectory) { app.browseDir.value = f; app.openFile.value = null }
                else { app.browseDir.value = f.parentFile; app.openFile.value = f; app.openLine.value = input.i("line") }
                tab = Tabs.FILES
            }
            app.tab.intValue = tab
            "Showing ${Tabs.names[tab]}."
        }
        "notify" -> withContext(Dispatchers.Main) { hw.notify(input.s("title") ?: "Claude Dev", input.s("text") ?: "") }
        "memory_read" -> workspace.memory()
        "memory_save" -> workspace.remember(input.s("note") ?: "", input.b("replace"))
        "todo_write" -> {
            @Suppress("UNCHECKED_CAST")
            val items = (input["items"] as? List<Map<String, Any?>>).orEmpty()
                .map { (it["status"]?.toString() ?: "pending") to (it["task"]?.toString() ?: "") }
            workspace.setTodos(items)
        }
        "phone_list_apps" -> apps.listApps(input.s("filter")).joinToString("\n") { "${it.label} — ${it.packageName}" }.ifEmpty { "No apps found" }
        "phone_open_app" -> withContext(Dispatchers.Main) { apps.launch(input.s("app")!!) }.also { delay(1500) }
        "phone_read_screen" -> service().dumpScreen()
        "phone_tap" -> {
            val svc = service()
            val ok = when {
                input.i("element") != null && !input.b("long_press") -> svc.clickNode(input.i("element")!!)
                input.s("text") != null -> svc.clickText(input.s("text")!!)
                input.i("x") != null && input.i("y") != null -> {
                    val x = input.i("x")!!.toFloat(); val y = input.i("y")!!.toFloat()
                    svc.gesture(x, y, x, y, if (input.b("long_press")) 800 else 50)
                }
                else -> throw IllegalArgumentException("Give element, text or x/y")
            }
            delay(700); if (ok) "Tapped." else "Tap failed (element not found or not clickable)."
        }
        "phone_type" -> if (service().typeText(input.i("element"), input.s("text") ?: "")) "Typed." else "Could not type (no editable field)."
        "phone_swipe" -> {
            val m = Resources.getSystem().displayMetrics
            val w = m.widthPixels.toFloat(); val h = m.heightPixels.toFloat()
            val (a, b) = when (input.s("direction")) {
                "up" -> (w / 2 to h * 0.75f) to (w / 2 to h * 0.25f)
                "down" -> (w / 2 to h * 0.25f) to (w / 2 to h * 0.75f)
                "left" -> (w * 0.85f to h / 2) to (w * 0.15f to h / 2)
                "right" -> (w * 0.15f to h / 2) to (w * 0.85f to h / 2)
                else -> (input.i("x1")!!.toFloat() to input.i("y1")!!.toFloat()) to (input.i("x2")!!.toFloat() to input.i("y2")!!.toFloat())
            }
            val ok = service().gesture(a.first, a.second, b.first, b.second, 350)
            delay(600); if (ok) "Swiped." else "Swipe failed."
        }
        "phone_scroll" -> if (service().scroll(input.i("element"), input.s("direction") != "up")) "Scrolled." else "Nothing to scroll."
        "phone_button" -> if (service().global(input.s("button")!!)) { delay(600); "Pressed ${input.s("button")}." } else "Button not supported."
        "phone_intent" -> withContext(Dispatchers.Main) { apps.sendIntent(input.s("action")!!, input.s("data"), input.s("text"), input.s("package")) }
        "device_info" -> DevUtils.deviceInfo(context) + "\nPhone control: " + (if (PhoneControlService.isEnabled) "ON" else "OFF")
        "wait" -> { delay((input.i("seconds") ?: 1).coerceIn(1, 30) * 1000L); "Waited." }
        "shell" -> DevUtils.shell(context, input.s("command")!!,
            dir = input.s("dir")?.takeIf { it.isNotBlank() }?.let { workspace.resolve(it).also { d -> require(d.isDirectory) { "No such folder: $it" } } })

        "vm_list" -> vms.vms.value.joinToString("\n") {
            "${it.name} [${it.id}] ${if (it.running) "RUNNING" else "stopped"} image=${it.image} cwd=${it.cwd} disk=${vms.sizeLabel(it)}"
        }.ifEmpty { "No VMs. Create one with vm_create." }
        "vm_create" -> vms.create(input.s("name")!!, input.s("image") ?: "dev-sandbox").let { vms.start(it); "Created and started ${it.name} (${it.id})" }
        "vm_control" -> {
            val v = vm(input)
            when (input.s("action")) {
                "start" -> vms.start(v)
                "stop" -> vms.stop(v)
                "delete" -> vms.delete(v)
                "snapshot" -> vms.snapshot(v, input.s("arg"))
                "restore" -> vms.restore(v, input.s("arg") ?: throw IllegalArgumentException("arg = snapshot label"))
                "clone" -> vms.clone(v, input.s("arg") ?: "${v.name}-clone").let { "Cloned to ${it.name}" }
                "snapshots" -> vms.snapshots(v).joinToString("\n").ifEmpty { "No snapshots" }
                else -> throw IllegalArgumentException("Unknown action")
            }
        }
        "vm_exec" -> vms.exec(vm(input), input.s("command")!!).let { "[exit ${it.exitCode}] cwd=${vm(input).cwd}\n${it.output}" }
        "vm_write_file" -> withContext(Dispatchers.IO) {
            val f = vms.resolve(vm(input), input.s("path")!!); f.parentFile?.mkdirs(); f.writeText(input.s("content") ?: "")
            "Wrote ${f.length()} bytes"
        }
        "vm_read_file" -> withContext(Dispatchers.IO) { vms.resolve(vm(input), input.s("path")!!).readText() }

        "minios" -> os.run(input.s("command")!!).ifEmpty { "(no output)" }
        "minios_write_file" -> withContext(Dispatchers.IO) {
            val f = os.resolve(input.s("path")!!); f.parentFile?.mkdirs(); f.writeText(input.s("content") ?: "")
            "Wrote ${f.length()} bytes to ${input.s("path")}"
        }
        "minios_read_file" -> withContext(Dispatchers.IO) { os.resolve(input.s("path")!!).readText() }
        "minios_run_js" -> os.evalJs(input.s("code") ?: "").ifEmpty { "undefined" }

        "browser_open" -> browser.open(input.s("url")!!)
        "browser_read" -> browser.readText()
        "browser_links" -> browser.links()
        "browser_click" -> browser.click(input.s("target")!!)
        "browser_type" -> browser.type(input.s("selector")!!, input.s("text") ?: "", input.b("submit"))
        "browser_js" -> browser.runJs(input.s("code")!!)
        "browser_nav" -> browser.navigate(input.s("action")!!)

        "http_request" -> {
            @Suppress("UNCHECKED_CAST")
            val headers = (input["headers"] as? Map<String, Any?>)?.mapValues { it.value.toString() } ?: emptyMap()
            DevUtils.http(input.s("method") ?: "GET", input.s("url")!!, headers, input.s("body"))
        }
        else -> throw IllegalArgumentException("Unknown tool $name")
    }

    /** Runs one file: .html in the browser, .js in the JS engine, .sh in the phone shell. */
    suspend fun runFile(f: File): String = when (f.extension.lowercase()) {
        "html", "htm" -> {
            val before = browser.consoleTotal
            val r = browser.open("file://" + f.absolutePath)
            delay(800)
            val logs = withContext(Dispatchers.Main) { browser.console.takeLast((browser.consoleTotal - before).coerceIn(0, browser.console.size)) }
            "$r\nConsole:\n${logs.joinToString("\n").ifEmpty { "(no messages)" }}\n" +
                "The page is open in the Claude Dev browser. Test it with browser_read / browser_click / browser_js; use show_user(screen=browser) to let the user see it."
        }
        "js", "mjs" -> os.evalJs(withContext(Dispatchers.IO) { f.readText() }).ifEmpty { "(no output)" }
        "sh" -> DevUtils.shell(context, "sh '${f.name.replace("'", "'\\''")}'", dir = f.parentFile)
        else -> throw IllegalArgumentException("Can't run .${f.extension} files. Runnable: .html, .js, .sh")
    }

    private fun search(query: String, path: String): String {
        val rx = runCatching { Regex(query, RegexOption.IGNORE_CASE) }.getOrElse { Regex(Regex.escape(query), RegexOption.IGNORE_CASE) }
        val base = workspace.resolve(path)
        val out = mutableListOf<String>()
        for (f in base.walkTopDown().onEnter { it == base || !it.name.startsWith(".") }) {
            if (!f.isFile || f.length() > 1_000_000 || f.extension.lowercase() in BINARY || f.path.contains("/.")) continue
            runCatching {
                f.useLines { lines -> lines.forEachIndexed { i, l ->
                    if (out.size < 200 && rx.containsMatchIn(l)) out += "${projects.relative(f)}:${i + 1}: ${l.trim().take(200)}"
                } }
            }
            if (out.size >= 200) { out += "… (stopped at 200 matches)"; break }
        }
        return out.joinToString("\n").ifEmpty { "No matches" }
    }

    fun systemPrompt(): String = SYSTEM_PROMPT + "\nThe Claude Projects folder on this phone is ${projects.root.path}" +
        (if (projects.isShared) " (the user can see it in Documents/Claude Projects)." else ".")

    companion object {
        private val BINARY = setOf("png", "jpg", "jpeg", "gif", "webp", "zip", "apk", "pdf", "mp3", "mp4", "ttf", "woff", "woff2", "so", "jar")

        fun globToRegex(glob: String): Regex {
            val sb = StringBuilder()
            var i = 0
            while (i < glob.length) {
                val c = glob[i]
                when {
                    c == '*' && glob.getOrNull(i + 1) == '*' -> { sb.append(".*"); i++; if (glob.getOrNull(i + 1) == '/') i++ }
                    c == '*' -> sb.append("[^/]*")
                    c == '?' -> sb.append("[^/]")
                    else -> sb.append(Regex.escape(c.toString()))
                }
                i++
            }
            return Regex(sb.toString(), RegexOption.IGNORE_CASE)
        }

        val SYSTEM_PROMPT = """
            You are Claude, running inside Claude Dev, a developer app for Android phones.
            You can operate the user's phone and a set of developer environments through tools:
            - Projects: the user's projects live in the Claude Projects folder on the phone. Use project_list,
              project_create, project_open and project_run, and the file_* tools to read and change files
              (paths are relative to Claude Projects, like my-app/index.html). Build real projects there, run
              them to check they work, and use show_user to show the result.
            - Code tools: code_outline to find your way around a file, file_read with line ranges, file_edit or
              file_edit_lines to change code, code_check after edits, file_diff/file_history/file_restore to review
              or undo changes (a version is saved before every change), browser_screenshot to see a web page.
            - Phone control: open any app, read the screen, tap, type, swipe, scroll, press system buttons, send intents.
              Always call phone_read_screen after an action to check what happened before the next step.
            - VM Manager: isolated sandbox VMs with their own files, shell, snapshots and clones. Use them to build and test code safely.
            - Mini OS: a small OS with its own file system, shell (pipes, redirects), a JavaScript engine and an app window.
              Build HTML/JS apps under /apps/NAME/index.html and launch them with `open /apps/NAME`.
            - Browser: open pages, read them, click, fill forms and run JavaScript.
            - Dev tools: HTTP requests, device info and a sandbox shell. Web search and web fetch for current information.
            - Long-term memory (memory_read / memory_save) and a task plan (todo_write). Notifications (notify).
              For multi-step tasks, write a plan with todo_write first and update it as you go.
            - Screenshots (phone_screenshot) when the accessibility tree isn't enough, notifications, clipboard, speech,
              alarms/timers and hardware (flashlight, volume, vibration, battery, network).
            Work step by step, verify results, and keep replies short and clear, like a terminal assistant.
            Before anything irreversible or that sends messages, money, or personal data (payments, purchases, sending
            messages or emails, deleting user data, changing security settings), stop and ask the user to confirm in chat.
            Never enter passwords or payment details yourself; ask the user to do that step.
        """.trimIndent()
    }
}
