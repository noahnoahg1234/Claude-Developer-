package com.claudedev.app.projects

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Saved versions of files in Claude Projects. A copy is kept before every change
 * Claude makes (and every save in the editor), in Claude Projects/.claude-history,
 * so any change can be compared or undone.
 */
class FileHistory(private val projects: ProjectStore) {
    private val dir get() = File(projects.root, HISTORY)
    private val stamp = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US)

    private fun folderFor(f: File) = File(dir, projects.relative(f))

    /** Saves the current content of [f] (if it is a file) as a new version. */
    fun backup(f: File) {
        if (!f.isFile || f.length() > MAX_BYTES || !projects.contains(f) || isHistory(f)) return
        runCatching {
            val folder = folderFor(f).apply { mkdirs() }
            val last = folder.listFiles()?.maxByOrNull { it.name }
            if (last != null && last.length() == f.length() && last.readBytes().contentEquals(f.readBytes())) return
            f.copyTo(File(folder, stamp.format(Date()) + ".bak"), overwrite = true)
            folder.listFiles()?.sortedByDescending { it.name }?.drop(KEEP)?.forEach { it.delete() }
        }
    }

    fun isHistory(f: File) = f.canonicalPath.startsWith(dir.canonicalPath)

    /** Versions of [f], newest first. */
    fun versions(f: File): List<File> = if (!projects.contains(f)) emptyList() else folderFor(f).listFiles()?.filter { it.name.endsWith(".bak") }?.sortedByDescending { it.name } ?: emptyList()

    fun label(v: File): String = runCatching {
        SimpleDateFormat("MMM d, HH:mm:ss", Locale.getDefault()).format(stamp.parse(v.name.removeSuffix(".bak"))!!)
    }.getOrDefault(v.name)

    /** Puts version [v] back (the current content is saved as a version first). */
    fun restore(f: File, v: File) {
        backup(f)
        f.parentFile?.mkdirs()
        v.copyTo(f, overwrite = true)
        projects.changed()
    }

    companion object {
        const val HISTORY = ".claude-history"
        private const val KEEP = 20
        private const val MAX_BYTES = 2_000_000L
    }
}

/** Line diffs, outlines and syntax checks for code files. */
object CodeTools {

    enum class Op { SAME, ADD, DEL }
    data class Line(val op: Op, val text: String, val oldNo: Int, val newNo: Int)

    /** Line-by-line diff (longest common subsequence). */
    fun diff(old: String, new: String): List<Line> {
        val a = old.lines(); val b = new.lines()
        // Trim the common start and end so big files with small changes stay fast.
        var pre = 0
        while (pre < a.size && pre < b.size && a[pre] == b[pre]) pre++
        var suf = 0
        while (suf < a.size - pre && suf < b.size - pre && a[a.size - 1 - suf] == b[b.size - 1 - suf]) suf++
        val am = a.subList(pre, a.size - suf); val bm = b.subList(pre, b.size - suf)
        val out = ArrayList<Line>()
        for (i in 0 until pre) out += Line(Op.SAME, a[i], i + 1, i + 1)
        if (am.size.toLong() * bm.size > 4_000_000L) {
            am.forEachIndexed { i, l -> out += Line(Op.DEL, l, pre + i + 1, 0) }
            bm.forEachIndexed { j, l -> out += Line(Op.ADD, l, 0, pre + j + 1) }
        } else {
            val n = am.size; val m = bm.size
            val dp = Array(n + 1) { IntArray(m + 1) }
            for (i in n - 1 downTo 0) for (j in m - 1 downTo 0)
                dp[i][j] = if (am[i] == bm[j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
            var i = 0; var j = 0
            while (i < n || j < m) {
                when {
                    i < n && j < m && am[i] == bm[j] -> { out += Line(Op.SAME, am[i], pre + i + 1, pre + j + 1); i++; j++ }
                    i < n && (j >= m || dp[i + 1][j] >= dp[i][j + 1]) -> { out += Line(Op.DEL, am[i], pre + i + 1, 0); i++ }
                    else -> { out += Line(Op.ADD, bm[j], 0, pre + j + 1); j++ }
                }
            }
        }
        for (k in 0 until suf) out += Line(Op.SAME, a[a.size - suf + k], a.size - suf + k + 1, b.size - suf + k + 1)
        return out
    }

    /** A unified-style diff with [context] lines around each change, for Claude. */
    fun diffText(old: String, new: String, context: Int = 3): String {
        val d = diff(old, new)
        if (d.none { it.op != Op.SAME }) return "No differences."
        val keep = BooleanArray(d.size)
        d.forEachIndexed { i, l -> if (l.op != Op.SAME) for (k in (i - context)..(i + context)) if (k in d.indices) keep[k] = true }
        val sb = StringBuilder()
        var skipped = false
        d.forEachIndexed { i, l ->
            if (!keep[i]) { skipped = true; return@forEachIndexed }
            if (skipped) { sb.append("@@ line ${if (l.newNo > 0) l.newNo else l.oldNo} @@\n"); skipped = false }
            sb.append(when (l.op) { Op.SAME -> "  "; Op.ADD -> "+ "; Op.DEL -> "- " }).append(l.text).append('\n')
        }
        val adds = d.count { it.op == Op.ADD }; val dels = d.count { it.op == Op.DEL }
        return "+$adds -$dels lines\n" + sb.toString().trimEnd()
    }

    private val OUTLINE: Map<String, List<Pair<String, Regex>>> = run {
        val js = listOf(
            "class" to Regex("""^\s*(?:export\s+)?(?:default\s+)?class\s+(\w+)"""),
            "function" to Regex("""^\s*(?:export\s+)?(?:async\s+)?function\s*\*?\s*(\w+)"""),
            "function" to Regex("""^\s*(?:export\s+)?(?:const|let|var)\s+(\w+)\s*=\s*(?:async\s*)?(?:function\b|\([^)]*\)\s*=>|\w+\s*=>)"""),
            "method" to Regex("""^\s+(?:async\s+|static\s+|get\s+|set\s+)*(?!if\b|for\b|while\b|switch\b|catch\b|return\b|function\b)(\w+)\s*\([^)]*\)\s*\{"""),
        )
        mapOf(
            "js" to js, "mjs" to js, "ts" to js, "jsx" to js, "tsx" to js,
            "kt" to listOf(
                "class" to Regex("""^\s*(?:[a-z]+\s+)*(?:class|object|interface)\s+(\w+)"""),
                "fun" to Regex("""^\s*(?:[a-z]+\s+)*fun\s+(?:<[^>]+>\s*)?((?:[\w<>,?* ]+\.)?\w+)\s*\("""),
            ),
            "java" to listOf(
                "class" to Regex("""^\s*(?:\w+\s+)*(?:class|interface|enum|record)\s+(\w+)"""),
                "method" to Regex("""^\s*(?:public|private|protected|static|final|\s)+[\w<>\[\],\s]+\s+(\w+)\s*\([^)]*\)\s*(?:throws [\w.,\s]+)?\{"""),
            ),
            "py" to listOf("class" to Regex("""^\s*class\s+(\w+)"""), "def" to Regex("""^\s*(?:async\s+)?def\s+(\w+)""")),
            "sh" to listOf("function" to Regex("""^\s*(?:function\s+)?(\w+)\s*\(\)\s*\{?""")),
            "css" to listOf("rule" to Regex("""^\s*([^{}/@\n][^{}\n]*?)\s*\{"""), "at-rule" to Regex("""^\s*(@[\w-]+[^{\n]*)\{""")),
            "html" to listOf(
                "heading" to Regex("""<h[1-6][^>]*>([^<]+)"""),
                "id" to Regex("""\bid\s*=\s*["']([^"']+)"""),
                "block" to Regex("""<(script|style|form|canvas|template)\b"""),
            ),
            "md" to listOf("heading" to Regex("""^(#{1,6}\s+.*)""")),
        ).let { it + ("htm" to it.getValue("html")) }
    }

    /** Classes, functions and other landmarks in a code file, with line numbers. */
    fun outline(name: String, text: String): String {
        val rules = OUTLINE[name.substringAfterLast('.', "").lowercase()]
            ?: return "No outline for this file type. Supported: js, ts, kt, java, py, sh, css, html, md."
        val out = mutableListOf<String>()
        text.lines().forEachIndexed { i, l ->
            for ((kind, rx) in rules) rx.findAll(l).forEach { out += "${i + 1}: $kind ${it.groupValues[1].trim()}" }
        }
        return out.distinct().take(400).joinToString("\n").ifEmpty { "(nothing found)" }
    }

    private val OPTIONAL_CLOSE = setOf("p", "li", "td", "tr", "th", "option", "dt", "dd", "tbody", "thead")
    private val VOID = setOf("area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "source", "track", "wbr", "!doctype")

    /** Checks syntax we can check without a compiler. Returns null if the type isn't supported here. */
    fun check(name: String, text: String): String? = when (name.substringAfterLast('.', "").lowercase()) {
        "json" -> runCatching { if (text.trim().startsWith("[")) JSONArray(text) else JSONObject(text); "OK: valid JSON" }
            .getOrElse { "JSON error: ${it.message}" }
        "html", "htm" -> checkHtml(text)
        "css" -> checkBrackets(text, "{}")
        "kt", "java", "c", "cpp", "go", "rs", "swift", "cs" -> checkBrackets(text, "{}()[]")
        else -> null
    }

    private fun checkHtml(text: String): String {
        val stack = ArrayDeque<Pair<String, Int>>()
        val rx = Regex("""<!--[\s\S]*?-->|<(/?)([A-Za-z!][\w-]*)([^>]*?)(/?)>""")
        val lineAt = { idx: Int -> text.substring(0, idx).count { it == '\n' } + 1 }
        var raw: String? = null   // inside <script> or <style>
        for (m in rx.findAll(text)) {
            if (m.value.startsWith("<!--")) continue
            val closing = m.groupValues[1] == "/"; val tag = m.groupValues[2].lowercase()
            if (raw != null) { if (closing && tag == raw) { raw = null; stack.removeLastOrNull() }; continue }
            if (tag in VOID || m.groupValues[4] == "/") continue
            if (!closing) { stack.addLast(tag to lineAt(m.range.first)); if (tag == "script" || tag == "style") raw = tag; continue }
            // Tags like <p> and <li> may be left open; close them when their parent closes.
            while (stack.size > 1 && stack.last().first != tag && stack.last().first in OPTIONAL_CLOSE) stack.removeLast()
            val open = stack.removeLastOrNull() ?: return "Line ${lineAt(m.range.first)}: </$tag> has no opening tag."
            if (open.first != tag) return "Line ${lineAt(m.range.first)}: </$tag> closes <${open.first}> from line ${open.second}."
        }
        val left = stack.filter { it.first !in OPTIONAL_CLOSE && it.first !in setOf("html", "head", "body") }
        return if (left.isEmpty()) "OK: tags are balanced" else "Not closed: " + left.joinToString { "<${it.first}> (line ${it.second})" }
    }

    private fun checkBrackets(text: String, pairs: String): String {
        val opens = pairs.filterIndexed { i, _ -> i % 2 == 0 }; val closes = pairs.filterIndexed { i, _ -> i % 2 == 1 }
        val stack = ArrayDeque<Pair<Char, Int>>()
        var line = 1; var i = 0
        var quote: Char? = null
        while (i < text.length) {
            val c = text[i]
            when {
                c == '\n' -> { line++; if (quote == '/') quote = null }
                quote == '*' -> if (c == '*' && text.getOrNull(i + 1) == '/') { quote = null; i++ }
                quote == '/' -> {}
                quote != null -> if (c == '\\') i++ else if (c == quote) quote = null
                c == '/' && text.getOrNull(i + 1) == '/' -> quote = '/'
                c == '/' && text.getOrNull(i + 1) == '*' -> { quote = '*'; i++ }
                c == '"' || c == '\'' -> quote = c
                c in opens -> stack.addLast(c to line)
                c in closes -> {
                    val want = opens[closes.indexOf(c)]
                    val top = stack.removeLastOrNull() ?: return "Line $line: unexpected '$c'."
                    if (top.first != want) return "Line $line: '$c' doesn't match '${top.first}' from line ${top.second}."
                }
            }
            i++
        }
        return stack.lastOrNull()?.let { "Line ${it.second}: '${it.first}' is never closed." } ?: "OK: brackets are balanced"
    }

    /**
     * Humanize coding: things in code that read as machine-written rather than hand-written.
     * Returns one line per finding (empty = looks natural).
     */
    fun styleReport(name: String, text: String): List<String> {
        val ext = name.substringAfterLast('.', "").lowercase()
        val marker = when (ext) {
            "py", "sh", "bash", "rb", "yaml", "yml", "toml" -> "#"
            "html", "htm", "xml", "md", "json", "txt", "" -> return emptyList()
            "css" -> "/*"
            else -> "//"
        }
        val lines = text.lines()
        val out = mutableListOf<String>()
        val comments = lines.withIndex().filter { (_, l) -> l.trimStart().let { it.startsWith(marker) || (marker == "//" && (it.startsWith("/*") || it.startsWith("* "))) } }
        val code = lines.count { it.isNotBlank() }
        if (code >= 15 && comments.size * 100 / code > 30)
            out += "${comments.size} of $code lines are comments — keep only the ones that explain why"
        fun at(i: Int) = "line ${i + 1}"
        comments.firstOrNull { (_, l) -> Regex("""[=\-*#~_]{8,}""").containsMatchIn(l) }?.let { out += "${at(it.index)}: decorative banner comment" }
        comments.firstOrNull { (_, l) -> Regex("""(?i)\bstep\s*\d+\s*[:.)]""").containsMatchIn(l) }?.let { out += "${at(it.index)}: 'Step N' narration comment" }
        comments.firstOrNull { (_, l) -> Regex("""(?i)^\W*(this (function|method|class|code|block|line)|here we|now we|we (now|then)|the following)\b""").containsMatchIn(l.trimStart('/', '#', '*', ' ')) }
            ?.let { out += "${at(it.index)}: comment narrates the code (\"${it.value.trim().take(50)}\")" }
        lines.withIndex().firstOrNull { (_, l) -> l.any { c -> c.code in 0x2600..0x27BF } || l.codePoints().anyMatch { it in 0x1F300..0x1FAFF } }
            ?.takeIf { ext !in setOf("html", "htm") }?.let { out += "${at(it.index)}: emoji in code" }
        val buzz = Regex("""(?i)\b(robust|comprehensive|enhanced|seamless(ly)?|leverag(e|ing)|utiliz(e|ing))\b""")
        comments.firstOrNull { (_, l) -> buzz.containsMatchIn(l) }
            ?.let { out += "${at(it.index)}: buzzword in a comment (\"${buzz.find(it.value)!!.value}\")" }
        val longNames = Regex("""\b[a-z]+(?:[A-Z][a-z0-9]+){4,}\b""").findAll(text).map { it.value }.distinct().take(3).toList()
        if (longNames.isNotEmpty()) out += "very long names: ${longNames.joinToString()}"
        return out
    }
}
