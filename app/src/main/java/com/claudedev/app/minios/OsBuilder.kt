package com.claudedev.app.minios

import android.content.res.AssetManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * OS Creator: Claude (or the user) designs their own operating systems that run
 * inside the Mini OS. Each one lives in /os/NAME of the Mini OS file system:
 *
 *   os.json        the manifest (name, theme, layout, apps, commands, prompt, motd…)
 *   apps/ID/       HTML/JS apps shown on the OS's desktop
 *   bin/NAME.js    commands written in JavaScript (also usable in the OS's own terminal)
 *   bin/NAME.sh    commands written as Mini OS shell scripts
 *   boot.sh        Mini OS shell commands run when the OS boots
 *   home.html      the generated desktop: icons, windows, taskbar, terminal, splash
 *
 * Booting one (osctl boot NAME, or Claude's os_boot) changes the Mini OS prompt,
 * motd and commands, and opens the desktop in the app window.
 */
class OsBuilder(miniOsRoot: File, private val assets: AssetManager, private val reserved: Set<String>) {
    val dir = File(miniOsRoot, "os").apply { mkdirs() }

    fun list(): List<String> = dir.listFiles()?.filter { File(it, MANIFEST).isFile }?.map { it.name }?.sorted() ?: emptyList()

    fun exists(name: String) = File(dir, name).let { it.isDirectory && File(it, MANIFEST).isFile }

    fun osDir(name: String): File {
        val n = safeName(name)
        val d = File(dir, n)
        require(File(d, MANIFEST).isFile) { "No OS named $name. Make one with os_create (or: osctl create NAME)." }
        return d
    }

    fun manifest(name: String): JSONObject = JSONObject(File(osDir(name), MANIFEST).readText())

    fun home(name: String): File = File(osDir(name), "home.html")

    fun bootScript(name: String): File = File(osDir(name), "boot.sh")

    /** Creates a new OS. [starter] adds a few apps and example commands to build from. */
    fun create(name: String, description: String = "", layout: String = "desktop", icon: String = "💠",
               accent: String? = null, starter: Boolean = true): String {
        val n = safeName(name)
        val d = File(dir, n)
        require(!d.exists()) { "An OS named $n already exists. Change it with os_configure, or delete it first." }
        File(d, "apps").mkdirs(); File(d, "bin").mkdirs()
        val m = JSONObject()
            .put("name", n).put("version", "1.0").put("description", description)
            .put("icon", icon.ifBlank { "💠" }).put("layout", checkLayout(layout)).put("splash", true)
            .put("theme", JSONObject().apply { accent?.let { put("accent", cssValue(it)) } })
            .put("prompt", "{user}@{os}:{cwd}$ ")
            .put("motd", "Welcome to $n${if (description.isNotBlank()) " — $description" else ""}.\nType 'help' for commands.")
            .put("apps", JSONArray()).put("commands", JSONArray()).put("autostart", JSONArray())
            .put("created", System.currentTimeMillis())
        File(d, "boot.sh").writeText("# Mini OS commands run when $n boots\necho Starting $n...\n")
        write(n, m)
        if (starter) {
            for ((id, info) in STARTER) addApp(n, id, info.first, info.second, StarterApps.all.getValue(id))
            addCommand(n, "hello", "js", "Say hello", "return 'Hello from ' + OS.name + '!' + (args.length ? ' You said: ' + args.join(' ') : '');")
            addCommand(n, "sysinfo", "js", "Show info about this OS",
                "return OS.name + ' ' + OS.version + '\\nApps: ' + OS.apps.join(', ') + '\\nTime: ' + new Date().toLocaleString();")
            addCommand(n, "greet", "sh", "Example shell command", "echo Hi \$USER, this is \$OS_NAME\necho Arguments: \$@")
        }
        return "Created OS $n at /os/$n (${if (starter) "with starter apps and commands" else "empty"}).\n" + info(n)
    }

    /** Changes manifest fields. Theme fields: background, surface, text, accent, font, wallpaper. */
    fun configure(name: String, changes: Map<String, Any?>): String {
        val n = safeName(name)
        val m = manifest(n)
        val theme = m.optJSONObject("theme") ?: JSONObject()
        val done = mutableListOf<String>()
        for ((k, v) in changes) {
            if (v == null) continue
            val s = v.toString()
            when (k) {
                "description", "version", "author" -> m.put(k, s.take(300))
                "icon" -> m.put(k, s.take(8).ifBlank { "💠" })
                "layout" -> m.put(k, checkLayout(s))
                "splash" -> m.put(k, v == true || s == "true")
                "prompt" -> m.put(k, s.take(80))
                "motd" -> m.put(k, s.take(2000))
                "user" -> m.put(k, safeName(s))
                "boot" -> File(osDir(n), "boot.sh").writeText(s)
                "autostart" -> m.put(k, JSONArray(s.split(',', ' ').map { it.trim() }.filter { it.isNotEmpty() }))
                in THEME_KEYS -> theme.put(k, cssValue(s))
                else -> continue
            }
            done += k
        }
        m.put("theme", theme)
        write(n, m)
        return if (done.isEmpty()) "Nothing changed. Fields: description version author icon layout splash prompt motd user boot autostart ${THEME_KEYS.joinToString(" ")}"
        else "Updated ${done.joinToString(", ")} of $n and rebuilt its desktop."
    }

    fun addApp(name: String, id: String, title: String?, icon: String?, html: String): String {
        val n = safeName(name)
        val appId = safeName(id).lowercase()
        val d = File(osDir(n), "apps/$appId").apply { mkdirs() }
        File(d, "index.html").writeText(html)
        val m = manifest(n)
        val apps = m.optJSONArray("apps") ?: JSONArray()
        val entry = JSONObject().put("id", appId).put("title", title?.takeIf { it.isNotBlank() } ?: appId).put("icon", icon?.takeIf { it.isNotBlank() }?.take(8) ?: "📦")
        val at = (0 until apps.length()).firstOrNull { apps.getJSONObject(it).optString("id") == appId }
        if (at != null) apps.put(at, entry) else apps.put(entry)
        m.put("apps", apps)
        write(n, m)
        return "${if (at != null) "Updated" else "Added"} app $appId to $n (/os/$n/apps/$appId/index.html). Add more files to that folder if the app needs them."
    }

    /**
     * Installs a whole folder (e.g. a Claude Projects web app) as an app: copies its files to
     * apps/ID, makes sure there's an index.html that opens [entry], and registers it.
     */
    fun installDir(name: String, id: String, title: String, icon: String, src: File, entry: String, width: Int = 0, height: Int = 0): String {
        val n = safeName(name)
        val appId = safeName(id).lowercase()
        val d = File(osDir(n), "apps/$appId")
        d.deleteRecursively(); d.mkdirs()
        copyApp(src, d, entry)
        val m = manifest(n)
        val apps = m.optJSONArray("apps") ?: JSONArray()
        val e = JSONObject().put("id", appId).put("title", title.ifBlank { appId }).put("icon", icon.ifBlank { "📦" }.take(8))
        if (width > 0) e.put("width", width)
        if (height > 0) e.put("height", height)
        val at = (0 until apps.length()).firstOrNull { apps.getJSONObject(it).optString("id") == appId }
        if (at != null) apps.put(at, e) else apps.put(e)
        m.put("apps", apps)
        write(n, m)
        return "Installed ${src.name} as app $appId in $n (${d.walkTopDown().count { it.isFile }} files)."
    }

    fun addCommand(name: String, cmd: String, lang: String, help: String?, code: String): String {
        val n = safeName(name)
        require(Regex("[A-Za-z][A-Za-z0-9_-]{0,31}").matches(cmd)) { "Command names use letters, numbers, - and _ and start with a letter." }
        require(cmd !in reserved) { "'$cmd' is a built-in Mini OS command; pick another name." }
        val l = lang.lowercase().let { if (it == "javascript") "js" else if (it == "shell") "sh" else it }
        require(l == "js" || l == "sh") { "lang must be js or sh" }
        val bin = File(osDir(n), "bin").apply { mkdirs() }
        File(bin, "$cmd.js").delete(); File(bin, "$cmd.sh").delete()
        File(bin, "$cmd.$l").writeText(code)
        val m = manifest(n)
        val cmds = m.optJSONArray("commands") ?: JSONArray()
        val entry = JSONObject().put("name", cmd).put("lang", l).put("help", help ?: "")
        val at = (0 until cmds.length()).firstOrNull { cmds.getJSONObject(it).optString("name") == cmd }
        if (at != null) cmds.put(at, entry) else cmds.put(entry)
        m.put("commands", cmds)
        write(n, m)
        return "${if (at != null) "Updated" else "Added"} $l command '$cmd' to $n." +
            if (l == "js") " It runs in the Mini OS shell and in the OS's own Terminal app." else " It runs in the Mini OS shell when $n is booted."
    }

    /** Removes an app or command. */
    fun remove(name: String, kind: String, id: String): String {
        val n = safeName(name)
        val m = manifest(n)
        when (kind) {
            "app" -> {
                val appId = safeName(id).lowercase()
                File(osDir(n), "apps/$appId").deleteRecursively()
                m.put("apps", filter(m.optJSONArray("apps"), "id", appId))
            }
            "command" -> {
                File(osDir(n), "bin/$id.js").delete(); File(osDir(n), "bin/$id.sh").delete()
                m.put("commands", filter(m.optJSONArray("commands"), "name", id))
            }
            else -> throw IllegalArgumentException("kind must be app or command")
        }
        write(n, m)
        return "Removed $kind $id from $n."
    }

    fun delete(name: String): String {
        val d = osDir(name)
        d.deleteRecursively()
        return "Deleted OS ${d.name}."
    }

    /** A command the OS defines: its file and language, or null. */
    fun command(osName: String, cmd: String): Pair<File, String>? {
        if (!Regex("[A-Za-z][A-Za-z0-9_-]{0,31}").matches(cmd)) return null
        val bin = File(dir, "$osName/bin")
        File(bin, "$cmd.js").takeIf { it.isFile }?.let { return it to "js" }
        File(bin, "$cmd.sh").takeIf { it.isFile }?.let { return it to "sh" }
        return null
    }

    fun commandHelp(osName: String): List<Pair<String, String>> = runCatching {
        val cmds = manifest(osName).optJSONArray("commands") ?: JSONArray()
        (0 until cmds.length()).map { cmds.getJSONObject(it).let { c -> c.optString("name") to c.optString("help") } }
    }.getOrDefault(emptyList())

    fun info(name: String): String {
        val n = safeName(name)
        val m = manifest(n)
        val apps = m.optJSONArray("apps") ?: JSONArray()
        val cmds = m.optJSONArray("commands") ?: JSONArray()
        val theme = m.optJSONObject("theme") ?: JSONObject()
        return buildString {
            append("${m.optString("icon")} ${m.optString("name")} ${m.optString("version")} — ${m.optString("layout")} layout\n")
            if (m.optString("description").isNotEmpty()) append(m.optString("description")).append('\n')
            append("Theme: ").append(THEME_KEYS.filter { theme.has(it) }.joinToString(", ") { "$it=${theme.optString(it)}" }.ifEmpty { "default" }).append('\n')
            append("Apps (${apps.length()}): ").append((0 until apps.length()).joinToString(", ") { apps.getJSONObject(it).let { a -> "${a.optString("icon")} ${a.optString("id")}" } }.ifEmpty { "none" })
            append("  + built-in terminal, about\n")
            append("Commands (${cmds.length()}): ").append((0 until cmds.length()).joinToString(", ") { cmds.getJSONObject(it).let { c -> "${c.optString("name")} (${c.optString("lang")})" } }.ifEmpty { "none" }).append('\n')
            append("Prompt: ${m.optString("prompt")}\n")
            append("Files: /os/$n (os.json, boot.sh, apps/, bin/, home.html)")
        }
    }

    /** Copies the OS into [dest] as a self-contained web project (index.html + apps/). */
    fun exportTo(name: String, dest: File): File {
        val d = osDir(name)
        dest.mkdirs()
        File(d, "apps").copyRecursively(File(dest, "apps"), overwrite = true)
        File(d, "bin").copyRecursively(File(dest, "bin"), overwrite = true)
        File(d, MANIFEST).copyTo(File(dest, MANIFEST), overwrite = true)
        File(d, "boot.sh").takeIf { it.isFile }?.copyTo(File(dest, "boot.sh"), overwrite = true)
        File(d, "home.html").copyTo(File(dest, "index.html"), overwrite = true)
        return dest
    }

    /** Problems with an OS: missing app files, broken manifest entries, command files that don't parse. */
    fun lint(name: String): List<String> {
        val n = safeName(name)
        val d = osDir(n)
        val m = manifest(n)
        val out = mutableListOf<String>()
        val apps = m.optJSONArray("apps") ?: JSONArray()
        for (i in 0 until apps.length()) {
            val id = apps.getJSONObject(i).optString("id")
            val f = File(d, "apps/$id/index.html")
            if (!f.isFile) out += "App $id has no apps/$id/index.html"
            else if (f.length() == 0L) out += "App $id: index.html is empty"
        }
        val cmds = m.optJSONArray("commands") ?: JSONArray()
        for (i in 0 until cmds.length()) {
            val c = cmds.getJSONObject(i)
            if (command(n, c.optString("name")) == null) out += "Command ${c.optString("name")} has no bin/ file"
        }
        if (!File(d, "home.html").isFile) out += "home.html is missing (run os_configure to rebuild)"
        return out
    }

    /** Writes the manifest and rebuilds the desktop page. */
    private fun write(name: String, m: JSONObject) {
        val d = File(dir, name).apply { mkdirs() }
        File(d, MANIFEST).writeText(m.toString(2))
        build(name, m)
    }

    private fun build(name: String, m: JSONObject) {
        val d = File(dir, name)
        val data = JSONObject(m.toString())
        // Inline the JS commands so the OS's own Terminal can run them (fetch() of file:// is blocked).
        val cmds = JSONObject()
        val list = m.optJSONArray("commands") ?: JSONArray()
        for (i in 0 until list.length()) {
            val c = list.getJSONObject(i)
            val (f, lang) = command(name, c.optString("name")) ?: continue
            cmds.put(c.optString("name"), JSONObject().put("lang", lang).put("help", c.optString("help"))
                .put("code", if (lang == "js") f.readText() else ""))
        }
        data.put("commands", cmds)
        val json = data.toString().replace("</", "<\\/")
        val template = assets.open("oscreator/home.html").bufferedReader().use { it.readText() }
        val marker = "/*__OS_DATA__*/"
        val start = template.indexOf(marker)
        val end = template.indexOf(";\n", start)
        require(start >= 0 && end > start) { "OS home template is damaged" }
        File(d, "home.html").writeText(template.substring(0, start) + json + template.substring(end))
    }

    private fun filter(arr: JSONArray?, key: String, value: String): JSONArray {
        val out = JSONArray()
        if (arr != null) for (i in 0 until arr.length()) if (arr.getJSONObject(i).optString(key) != value) out.put(arr.getJSONObject(i))
        return out
    }

    private fun checkLayout(s: String): String {
        val l = s.lowercase().trim()
        require(l == "desktop" || l == "phone") { "layout must be desktop or phone" }
        return l
    }

    companion object {
        /** Copies an app folder (skipping hidden files) and adds an index.html that opens [entry] if needed. */
        fun copyApp(src: File, dest: File, entry: String) {
            src.walkTopDown().onEnter { it == src || !it.name.startsWith(".") }.filter { it.isFile && !it.name.startsWith(".") }.forEach { f ->
                val t = File(dest, f.relativeTo(src).path)
                t.parentFile?.mkdirs(); f.copyTo(t, overwrite = true)
            }
            if (entry != "index.html" || !File(dest, "index.html").isFile) {
                val href = entry.split('/').joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
                File(dest, "index.html").writeText("<!DOCTYPE html><meta http-equiv=\"refresh\" content=\"0; url=$href\"><a href=\"$href\">Open</a>\n")
            }
        }

        const val MANIFEST = "os.json"
        val THEME_KEYS = listOf("background", "surface", "text", "accent", "font", "wallpaper")
        private val STARTER = linkedMapOf(
            "notes" to ("Notes" to "📝"), "calculator" to ("Calculator" to "🧮"),
            "todo" to ("Todo" to "✅"), "clock" to ("Clock" to "🕒"), "paint" to ("Paint" to "🎨"),
        )

        fun safeName(name: String): String {
            val n = name.trim()
            require(Regex("[A-Za-z0-9._-]{1,40}").matches(n) && n.trim('.').isNotEmpty()) {
                "Names use letters, numbers, . _ and - (max 40): $name"
            }
            return n
        }

        /** A CSS value for a theme field: colors, gradients, font lists. No markup or rule breaks. */
        fun cssValue(s: String): String {
            val v = s.trim()
            require(v.length <= 300 && v.none { it in "<>{};\\" }) { "Invalid theme value: $s" }
            return v
        }
    }
}
