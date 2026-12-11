package com.claudedev.app.agent

import android.content.Context
import android.content.res.Resources
import com.claudedev.app.browser.BrowserController
import com.claudedev.app.minios.MiniOs
import com.claudedev.app.phone.AppControl
import com.claudedev.app.phone.PhoneControlService
import com.claudedev.app.vm.VmManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private fun str(desc: String) = mapOf("type" to "string", "description" to desc)
private fun int(desc: String) = mapOf("type" to "integer", "description" to desc)
private fun bool(desc: String) = mapOf("type" to "boolean", "description" to desc)
private fun enumOf(desc: String, vararg v: String) = mapOf("type" to "string", "enum" to v.toList(), "description" to desc)

/** Every tool Claude Dev gives Claude, plus the code that runs each one. */
class PhoneTools(
    private val context: Context,
    private val apps: AppControl,
    private val vms: VmManager,
    private val os: MiniOs,
    private val browser: BrowserController,
) : ToolExecutor {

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
        ToolSpec("shell", "Run a command in Claude Dev's own Android sandbox shell (toybox). Not root.",
            mapOf("command" to str("Shell command")), listOf("command"), sensitive = true),

        // --- VM Manager ---
        ToolSpec("vm_list", "List VMs with status, image and disk use.", emptyMap()),
        ToolSpec("vm_create", "Create a new sandbox VM. Images: toybox-shell, dev-sandbox, web-server, blank.",
            mapOf("name" to str("VM name"), "image" to str("Image name")), listOf("name")),
        ToolSpec("vm_control", "Control a VM: start, stop, delete, snapshot, restore, clone, snapshots.",
            mapOf("vm" to str("VM name or id"), "action" to enumOf("Action", "start", "stop", "delete", "snapshot", "restore", "clone", "snapshots"),
                "arg" to str("Snapshot label for snapshot/restore, or new name for clone")), listOf("vm", "action"), sensitive = true),
        ToolSpec("vm_exec", "Run a shell command inside a running VM (cwd persists between calls via cd).",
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

        // --- Dev tools ---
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

    override suspend fun execute(name: String, input: Map<String, Any?>): String = when (name) {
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
        "shell" -> DevUtils.shell(context, input.s("command")!!)

        "vm_list" -> vms.vms.value.joinToString("\n") {
            "${it.name} [${it.id}] ${if (it.running) "RUNNING" else "stopped"} image=${it.image} cwd=${it.cwd} disk=${vms.diskUsage(it) / 1024}KB"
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
        "minios_run_js" -> os.run("js " + (input.s("code") ?: "")).ifEmpty { "undefined" }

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

    companion object {
        val SYSTEM_PROMPT = """
            You are Claude, running inside Claude Dev, an Android app that works like Claude Code on a phone.
            You can operate the user's phone and a set of developer environments through tools:
            - Phone control: open any app, read the screen, tap, type, swipe, scroll, press system buttons, send intents.
              Always call phone_read_screen after an action to check what happened before the next step.
            - VM Manager: isolated sandbox VMs with their own files, shell, snapshots and clones. Use them to build and test code safely.
            - Mini OS: a small OS with its own file system, shell (pipes, redirects), a JavaScript engine and an app window.
              Build HTML/JS apps under /apps/NAME/index.html and launch them with `open /apps/NAME`.
            - Browser: open pages, read them, click, fill forms and run JavaScript.
            - Dev tools: HTTP requests, device info and a sandbox shell.
            Work step by step, verify results, and keep replies short and clear, like a terminal assistant.
            Before anything irreversible or that sends messages, money, or personal data (payments, purchases, sending
            messages or emails, deleting user data, changing security settings), stop and ask the user to confirm in chat.
            Never enter passwords or payment details yourself; ask the user to do that step.
        """.trimIndent()
    }
}
