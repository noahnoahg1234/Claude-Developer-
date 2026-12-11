package com.claudedev.app.minios

import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Mini OS: a small self-contained operating environment for testing code and
 * coded apps. It has its own file system (/home, /apps, /bin, /tmp), a shell
 * with pipes and redirection, environment variables, a process list, a package
 * installer with starter apps, and an app window that runs HTML/JS apps.
 */
class MiniOs(context: Context) {

    /** Hooks the UI provides: run JS and open an app window. */
    interface Host {
        suspend fun evalJs(code: String): String
        fun openApp(file: File, title: String)
        fun clearScreen()
    }

    var host: Host? = null
    private val root = File(context.filesDir, "minios").apply { mkdirs() }
    private val assets = context.assets

    /** Bigger packages shipped as app assets under assets/minios/NAME/. */
    private fun assetPackages(): List<String> = assets.list("minios")?.toList() ?: emptyList()

    private fun installAsset(name: String, dest: File) {
        for (entry in assets.list("minios/$name") ?: emptyArray()) {
            assets.open("minios/$name/$entry").use { input -> File(dest, entry).outputStream().use { input.copyTo(it) } }
        }
    }
    var cwd = "/home"
        private set
    private val env = linkedMapOf("USER" to "claude", "HOSTNAME" to "claude-dev", "SHELL" to "msh", "PATH" to "/bin")
    private val history = mutableListOf<String>()
    private val processes = linkedMapOf<Int, String>()
    private var nextPid = 100
    private val bootTime = System.currentTimeMillis()

    init {
        listOf("home", "apps", "bin", "tmp", "etc", "var/log").forEach { File(root, it).mkdirs() }
        val motd = File(root, "etc/motd")
        if (!motd.exists()) {
            motd.writeText("Claude Dev Mini OS 1.0 — type 'help' for commands.\n")
            File(root, "home/readme.txt").writeText("Put your code in /home and apps in /apps.\nTry: pkg install calculator && open /apps/calculator/index.html\n")
        }
    }

    val prompt: String get() = "${env["USER"]}@${env["HOSTNAME"]}:$cwd$ "
    fun motd(): String = File(root, "etc/motd").readText()

    fun resolve(path: String): File {
        val virtual = when {
            path.startsWith("/") -> path
            path == "~" || path.startsWith("~/") -> "/home" + path.removePrefix("~")
            else -> "$cwd/$path"
        }
        val base = root.canonicalFile
        val f = File(base, virtual.trimStart('/')).canonicalFile
        require(f == base || f.path.startsWith(base.path + File.separator)) { "Permission denied: $path" }
        return f
    }

    private fun virtualPath(f: File): String =
        "/" + f.canonicalFile.relativeTo(root.canonicalFile).path

    /** Runs a command line (supports `;`, `&&`, `|`, `>` and `>>`). */
    suspend fun run(line: String): String {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return ""
        history += trimmed
        File(root, "var/log/shell.log").appendText("${Date()} $trimmed\n")
        // JavaScript is passed through whole, so code with ; && | or > isn't split up.
        val first = trimmed.substringBefore(' ')
        if (first in setOf("js", "node", "calc") && trimmed.contains(' ') && !Regex("""^\S+\s+\S+\.js$""").matches(trimmed))
            return evalJsOrError(trimmed.substringAfter(' ').trim())
        val out = StringBuilder()
        for (seq in splitTop(trimmed, ";")) {
            for (part in splitTop(seq, "&&")) {
                val r = runPipeline(part.trim())
                if (r.output.isNotEmpty()) out.append(r.output).append(if (r.output.endsWith("\n")) "" else "\n")
                if (!r.ok) break
            }
        }
        return out.toString().trimEnd('\n')
    }

    private data class R(val output: String, val ok: Boolean = true)

    private suspend fun runPipeline(line: String): R {
        if (line.isEmpty()) return R("")
        var redirect: String? = null
        var append = false
        var cmdLine = line
        Regex("""\s(>>|>)\s*(\S+)\s*$""").find(line)?.let {
            append = it.groupValues[1] == ">>"
            redirect = it.groupValues[2]
            cmdLine = line.substring(0, it.range.first)
        }
        var input: String? = null
        var result = R("")
        for (stage in splitTop(cmdLine, "|")) {
            result = try { exec(stage.trim(), input) } catch (e: Exception) {
                R("msh: ${(e.message ?: e.javaClass.simpleName).replace(root.canonicalPath, "")}", false)
            }
            input = result.output
            if (!result.ok) break
        }
        redirect?.let { target ->
            val f = try { resolve(target) } catch (e: Exception) { return R("msh: ${e.message}", false) }
            f.parentFile?.mkdirs()
            if (append) f.appendText(result.output + "\n") else f.writeText(result.output + "\n")
            return R("", result.ok)
        }
        return result
    }

    /** Splits on [sep] where it is not inside quotes ("||" is never split on "|"). */
    private fun splitTop(s: String, sep: String): List<String> {
        val parts = mutableListOf<String>()
        var quote: Char? = null
        var start = 0
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                quote != null -> if (c == quote) quote = null
                c == '"' || c == '\'' -> quote = c
                s.startsWith(sep, i) && !(sep == "|" && (s.getOrNull(i + 1) == '|' || s.getOrNull(i - 1) == '|')) -> {
                    parts += s.substring(start, i); i += sep.length; start = i; continue
                }
            }
            i++
        }
        parts += s.substring(start)
        return parts
    }

    private fun tokenize(s: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var quote: Char? = null
        for (c in s) {
            when {
                quote != null && c == quote -> quote = null
                quote == null && (c == '"' || c == '\'') -> quote = c
                quote == null && c.isWhitespace() -> if (cur.isNotEmpty()) { out += cur.toString(); cur.clear() }
                else -> cur.append(c)
            }
        }
        if (cur.isNotEmpty()) out += cur.toString()
        return out.map { tok -> Regex("""\$(\w+)""").replace(tok) { env[it.groupValues[1]] ?: "" } }
    }

    private suspend fun exec(line: String, stdin: String?): R {
        val t = tokenize(line)
        if (t.isEmpty()) return R("")
        val a = t.drop(1)
        fun text(): String = stdin ?: a.lastOrNull()?.let { runCatching { resolve(it).readText() }.getOrNull() } ?: ""
        return when (t[0]) {
            "help" -> R(HELP)
            "pwd" -> R(cwd)
            "cd" -> {
                val d = resolve(a.firstOrNull() ?: "/home")
                if (!d.isDirectory) R("cd: not a directory: ${a.firstOrNull()}", false)
                else { cwd = virtualPath(d).let { if (it == "/.") "/" else it }; R("") }
            }
            "ls" -> {
                val long = a.contains("-l")
                val d = resolve(a.firstOrNull { !it.startsWith("-") } ?: ".")
                if (!d.exists()) R("ls: no such file or directory: ${a.firstOrNull { !it.startsWith("-") }}", false)
                else if (d.isFile) R(d.name)
                else R(d.listFiles()?.sortedBy { it.name }?.joinToString("\n") { f ->
                    if (long) "%s %8d %s %s".format(if (f.isDirectory) "d" else "-", f.length(),
                        SimpleDateFormat("MMM dd HH:mm", Locale.US).format(Date(f.lastModified())),
                        f.name + if (f.isDirectory) "/" else "")
                    else f.name + if (f.isDirectory) "/" else ""
                } ?: "")
            }
            "tree" -> R(resolve(a.firstOrNull() ?: ".").let { d ->
                d.walkTopDown().maxDepth(6).joinToString("\n") { f ->
                    "  ".repeat(f.relativeTo(d).path.count { it == '/' } + if (f == d) 0 else 1) +
                        (if (f == d) virtualPath(d) else f.name) + if (f.isDirectory && f != d) "/" else ""
                }
            })
            "cat" -> R(a.joinToString("") { resolve(it).readText() }.ifEmpty { stdin ?: "" })
            "echo" -> R(a.joinToString(" "))
            "touch" -> { a.forEach { resolve(it).apply { parentFile?.mkdirs(); if (!exists()) createNewFile() else setLastModified(System.currentTimeMillis()) } }; R("") }
            "mkdir" -> { a.filter { it != "-p" }.forEach { resolve(it).mkdirs() }; R("") }
            "rm" -> {
                a.filter { !it.startsWith("-") }.forEach { p ->
                    val f = resolve(p)
                    if (f == root.canonicalFile) return R("rm: refusing to remove /", false)
                    f.deleteRecursively()
                }; R("")
            }
            "cp", "mv" -> if (a.size < 2) R("usage: ${t[0]} FROM TO", false) else if (!resolve(a[0]).exists()) R("${t[0]}: no such file: ${a[0]}", false) else when (t[0]) {
              "cp" -> { resolve(a[0]).copyRecursively(resolve(a[1]).let { if (it.isDirectory) File(it, resolve(a[0]).name) else it }, true); R("") }
              else -> { val s = resolve(a[0]); var d = resolve(a[1]); if (d.isDirectory) d = File(d, s.name); if (s.renameTo(d)) R("") else R("mv: failed", false) }
            }
            "write" -> { val f = resolve(a[0]); f.parentFile?.mkdirs(); f.writeText(a.drop(1).joinToString(" ").replace("\\n", "\n")); R("") }
            "head" -> R(text().lines().take(a.firstOrNull { it.startsWith("-") }?.drop(1)?.toIntOrNull() ?: 10).joinToString("\n"))
            "tail" -> R(text().lines().takeLast(a.firstOrNull { it.startsWith("-") }?.drop(1)?.toIntOrNull() ?: 10).joinToString("\n"))
            "wc" -> text().let { s -> R("${s.lines().size} ${s.split(Regex("\\s+")).count { it.isNotEmpty() }} ${s.length}") }
            "sort" -> R(text().lines().sorted().joinToString("\n"))
            "uniq" -> R(text().lines().fold(mutableListOf<String>()) { acc, l -> if (acc.lastOrNull() != l) acc += l; acc }.joinToString("\n"))
            "grep" -> {
                val pat = a.firstOrNull() ?: return R("usage: grep PATTERN [FILE]", false)
                val src = stdin ?: a.getOrNull(1)?.let { resolve(it).readText() } ?: ""
                val rx = Regex(pat, RegexOption.IGNORE_CASE)
                R(src.lines().filter { rx.containsMatchIn(it) }.joinToString("\n"))
            }
            "find" -> {
                val d = resolve(a.firstOrNull() ?: ".")
                val name = a.indexOf("-name").takeIf { it >= 0 }?.let { a.getOrNull(it + 1) }
                val rx = name?.let { Regex(it.replace(".", "\\.").replace("*", ".*")) }
                R(d.walkTopDown().filter { rx == null || rx.matches(it.name) }.joinToString("\n") { virtualPath(it) })
            }
            "date" -> R(Date().toString())
            "uptime" -> R("up ${(System.currentTimeMillis() - bootTime) / 1000}s")
            "whoami" -> R(env["USER"] ?: "claude")
            "uname" -> R("MiniOS 1.0 claude-dev ${Build.MODEL} Android ${Build.VERSION.RELEASE} ${Build.SUPPORTED_ABIS.firstOrNull()}")
            "env" -> R(env.entries.joinToString("\n") { "${it.key}=${it.value}" })
            "export" -> { a.forEach { kv -> kv.split("=", limit = 2).let { if (it.size == 2) env[it[0]] = it[1] } }; R("") }
            "history" -> R(history.mapIndexed { i, h -> "%4d  %s".format(i + 1, h) }.joinToString("\n"))
            "clear" -> { host?.clearScreen(); R("") }
            "df" -> R("Filesystem  Used\nminios      ${root.walkTopDown().filter { it.isFile }.sumOf { it.length() } / 1024} KB")
            "ps" -> R("  PID CMD\n    1 init\n   2 msh\n" + processes.entries.joinToString("\n") { "%5d %s".format(it.key, it.value) })
            "kill" -> R(if (processes.remove(a.firstOrNull()?.toIntOrNull()) != null) "" else "kill: no such process")
            "calc" -> R(evalJsOrError(a.joinToString(" ")))
            "js", "node" -> {
                val code = if (a.firstOrNull()?.endsWith(".js") == true) resolve(a[0]).readText() else a.joinToString(" ")
                R(evalJsOrError(code))
            }
            "sh", "run" -> {
                val f = resolve(a.firstOrNull() ?: return R("usage: run SCRIPT", false))
                when {
                    f.name.endsWith(".js") -> R(evalJsOrError(f.readText()))
                    f.name.endsWith(".html") -> exec("open ${a[0]}", null)
                    else -> {
                        val sb = StringBuilder()
                        for (l in f.readLines()) {
                            if (l.isBlank() || l.trimStart().startsWith("#")) continue
                            val o = run(l)
                            if (o.isNotEmpty()) sb.append(o).append('\n')
                        }
                        R(sb.toString().trimEnd('\n'))
                    }
                }
            }
            "open" -> {
                val f = resolve(a.firstOrNull() ?: return R("usage: open FILE.html", false))
                val target = if (f.isDirectory) File(f, "index.html") else f
                if (!target.exists()) return R("open: no such file", false)
                val pid = nextPid++
                processes[pid] = "app ${virtualPath(target)}"
                host?.openApp(target, target.parentFile?.name ?: target.name)
                R("[$pid] launched ${virtualPath(target)}")
            }
            "apps" -> R(File(root, "apps").listFiles()?.filter { it.isDirectory }?.joinToString("\n") { it.name }?.ifEmpty { "(no apps — try: pkg list)" } ?: "")
            "pkg" -> when (a.firstOrNull()) {
                "list" -> R("Available packages:\n" + (StarterApps.all.keys + assetPackages()).sorted().joinToString("\n") { "  $it" })
                "install" -> {
                    val name = safe(a.getOrNull(1) ?: return R("usage: pkg install NAME", false))
                    val dir = File(root, "apps/$name")
                    when {
                        name in assetPackages() -> { dir.mkdirs(); installAsset(name, dir) }
                        StarterApps.all[name] != null -> { dir.mkdirs(); File(dir, "index.html").writeText(StarterApps.all.getValue(name)) }
                        else -> return R("pkg: unknown package $name", false)
                    }
                    R("Installed $name -> /apps/$name/index.html")
                }
                "remove" -> {
                    val dir = File(root, "apps/" + safe(a.getOrNull(1) ?: return R("usage: pkg remove NAME", false)))
                    if (!dir.exists()) R("pkg: not installed", false) else { dir.deleteRecursively(); R("Removed") }
                }
                else -> R("usage: pkg list|install NAME|remove NAME", false)
            }
            "newapp" -> {
                val name = safe(a.firstOrNull() ?: return R("usage: newapp NAME", false))
                val dir = File(root, "apps/$name").apply { mkdirs() }
                File(dir, "index.html").writeText(StarterApps.blank(name))
                R("Created /apps/$name/index.html — edit it, then: open /apps/$name")
            }
            else -> R("msh: command not found: ${t[0]} (type 'help')", false)
        }
    }

    private fun safe(name: String): String {
        require(Regex("[A-Za-z0-9._-]+").matches(name) && name.trim('.').isNotEmpty()) { "invalid name: $name" }
        return name
    }

    /** Runs JavaScript in the Mini OS engine. */
    suspend fun evalJs(code: String): String = evalJsOrError(code)

    private suspend fun evalJsOrError(code: String): String =
        host?.evalJs(code) ?: "JS engine not ready (open the Mini OS tab once)."

    companion object {
        val HELP = """
            Mini OS shell commands
              Files:   ls [-l] cd pwd tree cat touch mkdir rm cp mv write find
              Text:    echo grep head tail wc sort uniq   (pipes: a | b, redirect: > >>)
              System:  date uptime whoami uname env export history ps kill df clear
              Code:    js CODE | js file.js | run script.sh|app.js|app.html | calc EXPR
              Apps:    apps | open /apps/NAME | newapp NAME | pkg list|install|remove
            Chain commands with ; or &&
        """.trimIndent()
    }
}
