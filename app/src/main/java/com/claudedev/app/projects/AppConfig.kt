package com.claudedev.app.projects

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * A project's app config: app.json in the project folder. It says what the app is
 * called, what to run and how, and holds the environment variables and settings the
 * app gets when it runs:
 *
 *   web pages  -> app.config.js (window.APP_CONFIG), written next to app.json on every save
 *   JavaScript -> APP_CONFIG and args variables
 *   shell      -> the env vars, plus APP_NAME, APP_VERSION and APP_CONFIG (path to app.json); args after the script
 */
data class AppConfig(
    val name: String,
    val version: String = "1.0.0",
    val icon: String = "📦",
    val description: String = "",
    /** File to run, relative to the project. Empty = index.html, main.js or main.sh. */
    val entry: String = "",
    /** auto (by file type), browser, js or shell. */
    val runner: String = "auto",
    /** Arguments: after the script for shell, as an `args` array for JavaScript. */
    val args: String = "",
    val env: Map<String, String> = emptyMap(),
    /** Free-form settings the app reads (any JSON object). */
    val settings: JSONObject = JSONObject(),
    /** Syntax-check the entry file before every run. */
    val checkBeforeRun: Boolean = true,
    /** Window size when installed as a Mini OS / OS Creator app (0 = default). */
    val width: Int = 0,
    val height: Int = 0,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("name", name).put("version", version).put("icon", icon).put("description", description)
        .put("entry", entry).put("runner", runner).put("args", args)
        .put("env", JSONObject(env)).put("settings", settings).put("check_before_run", checkBeforeRun)
        .put("window", JSONObject().put("width", width).put("height", height))

    /** What the app itself sees as APP_CONFIG. */
    fun forApp(): JSONObject = JSONObject()
        .put("name", name).put("version", version).put("icon", icon).put("description", description)
        .put("env", JSONObject(env)).put("settings", settings).put("args", JSONArray(argList()))

    fun argList(): List<String> = Regex("""\"([^\"]*)\"|'([^']*)'|(\S+)""").findAll(args)
        .map { m -> m.groupValues[1].ifEmpty { m.groupValues[2].ifEmpty { m.groupValues[3] } } }.toList()

    companion object {
        const val FILE = "app.json"
        const val JS_FILE = "app.config.js"
        val RUNNERS = listOf("auto", "browser", "js", "shell")
        val FIELDS = listOf("name", "version", "icon", "description", "entry", "runner", "args", "env", "settings",
            "check_before_run", "width", "height")

        fun exists(dir: File) = File(dir, FILE).isFile

        /** Reads app.json; a project without one gets defaults from its folder. */
        fun load(dir: File): AppConfig {
            val f = File(dir, FILE)
            if (!f.isFile) return AppConfig(dir.name)
            val o = try { JSONObject(f.readText()) } catch (e: Exception) {
                throw IllegalArgumentException("${dir.name}/$FILE is not valid JSON: ${e.message}")
            }
            return fromJson(o, dir.name)
        }

        fun fromJson(o: JSONObject, fallbackName: String): AppConfig {
            val env = o.optJSONObject("env")?.let { e -> e.keys().asSequence().associateWith { e.optString(it) } } ?: emptyMap()
            val win = o.optJSONObject("window")
            return AppConfig(
                name = o.optString("name").ifBlank { fallbackName },
                version = o.optString("version").ifBlank { "1.0.0" },
                icon = o.optString("icon").ifBlank { "📦" },
                description = o.optString("description"),
                entry = o.optString("entry"),
                runner = o.optString("runner").ifBlank { "auto" },
                args = o.optString("args"),
                env = env,
                settings = o.optJSONObject("settings") ?: JSONObject(),
                checkBeforeRun = o.optBoolean("check_before_run", true),
                width = win?.optInt("width") ?: o.optInt("width"),
                height = win?.optInt("height") ?: o.optInt("height"),
            )
        }

        /** Writes app.json and app.config.js. */
        fun save(dir: File, c: AppConfig) {
            validate(dir, c).firstOrNull { it.startsWith("Error") }?.let { throw IllegalArgumentException(it) }
            File(dir, FILE).writeText(c.toJson().toString(2) + "\n")
            writeJs(dir, c)
        }

        fun writeJs(dir: File, c: AppConfig) {
            File(dir, JS_FILE).writeText(
                "// Made by Claude Dev from app.json. Edit app.json (or the App config screen), not this file.\n" +
                    "window.APP_CONFIG = " + c.forApp().toString(2).replace("</", "<\\/") + ";\n")
        }

        /**
         * Applies changed fields. env and settings take a JSON object (or KEY=VALUE lines for env);
         * a null JSON value removes a key from env or settings.
         */
        fun update(base: AppConfig, changes: Map<String, Any?>): AppConfig {
            var c = base
            for ((k, v) in changes) {
                if (v == null) continue
                val s = v.toString()
                c = when (k) {
                    "name" -> c.copy(name = s.trim().take(80).ifBlank { c.name })
                    "version" -> c.copy(version = s.trim().take(30))
                    "icon" -> c.copy(icon = s.trim().take(8).ifBlank { "📦" })
                    "description" -> c.copy(description = s.take(300))
                    "entry" -> c.copy(entry = s.trim().trimStart('/'))
                    "runner" -> c.copy(runner = s.trim().lowercase().also { require(it in RUNNERS) { "runner must be one of ${RUNNERS.joinToString()}" } })
                    "args" -> c.copy(args = s)
                    "env" -> c.copy(env = mergeEnv(c.env, v))
                    "settings" -> c.copy(settings = mergeSettings(c.settings, v))
                    "check_before_run" -> c.copy(checkBeforeRun = v == true || s == "true")
                    "width" -> c.copy(width = (s.toDoubleOrNull()?.toInt() ?: 0).coerceIn(0, 4000))
                    "height" -> c.copy(height = (s.toDoubleOrNull()?.toInt() ?: 0).coerceIn(0, 4000))
                    else -> c
                }
            }
            return c
        }

        private fun mergeEnv(old: Map<String, String>, v: Any): Map<String, String> {
            val out = old.toMutableMap()
            val obj: Map<*, *> = when (v) {
                is Map<*, *> -> v
                else -> {
                    val s = v.toString().trim()
                    if (s.startsWith("{")) JSONObject(s).let { o -> o.keys().asSequence().associateWith { k -> if (o.isNull(k)) null else o.get(k) } }
                    else s.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
                        .associate { l -> l.substringBefore('=').trim() to l.substringAfter('=', "").trim() }
                }
            }
            for ((k, value) in obj) {
                val key = k.toString()
                require(Regex("[A-Za-z_][A-Za-z0-9_]*").matches(key)) { "Bad env var name: $key" }
                if (value == null || value == JSONObject.NULL) out.remove(key) else out[key] = value.toString()
            }
            return out
        }

        private fun mergeSettings(old: JSONObject, v: Any): JSONObject {
            val add = when (v) {
                is Map<*, *> -> JSONObject(v)
                is JSONObject -> v
                else -> try { JSONObject(v.toString()) } catch (e: Exception) { throw IllegalArgumentException("settings must be a JSON object") }
            }
            val out = JSONObject(old.toString())
            for (k in add.keys()) if (add.isNull(k)) out.remove(k) else out.put(k, add.get(k))
            return out
        }

        /** The file to run: the configured entry, or index.html / main.js / main.sh. */
        fun entry(dir: File, c: AppConfig): File? {
            if (c.entry.isNotBlank()) return File(dir, c.entry).takeIf { it.isFile }
            return listOf("index.html", "main.js", "main.sh").map { File(dir, it) }.firstOrNull { it.isFile }
        }

        /** How to run [f]: browser, js or shell. */
        fun runnerFor(f: File, c: AppConfig): String = when {
            c.runner != "auto" && c.entry.isNotBlank() && f.name == File(c.entry).name -> c.runner
            else -> when (f.extension.lowercase()) {
                "html", "htm" -> "browser"
                "js", "mjs" -> "js"
                "sh" -> "shell"
                else -> if (c.runner != "auto") c.runner else "unknown"
            }
        }

        /** Problems with a config. Lines that start with "Error" stop a save. */
        fun validate(dir: File, c: AppConfig): List<String> {
            val out = mutableListOf<String>()
            if (c.entry.isNotBlank()) {
                val f = File(dir, c.entry).canonicalFile
                if (!f.path.startsWith(dir.canonicalPath + File.separator)) out += "Error: entry must be a file inside the project"
                else if (!f.isFile) out += "Warning: entry ${c.entry} doesn't exist yet"
            } else if (entry(dir, c) == null) out += "Warning: nothing to run (add index.html, main.js or main.sh, or set entry)"
            if (c.runner !in RUNNERS) out += "Error: runner must be one of ${RUNNERS.joinToString()}"
            entry(dir, c)?.let { f ->
                val r = runnerFor(f, c)
                if (r == "unknown") out += "Warning: don't know how to run .${f.extension}; set runner"
                if (r == "browser" && f.extension.lowercase() in setOf("html", "htm") && !f.readText().contains(JS_FILE) && (c.env.isNotEmpty() || c.settings.length() > 0))
                    out += "Tip: add <script src=\"$JS_FILE\"></script> to ${f.name} so the page can read APP_CONFIG"
            }
            return out
        }

        /** A short, readable description of a config. */
        fun describe(dir: File, c: AppConfig): String = buildString {
            append("${c.icon} ${c.name} ${c.version}${if (exists(dir)) "" else "  (no app.json yet — defaults)"}\n")
            if (c.description.isNotEmpty()) append(c.description).append('\n')
            val e = entry(dir, c)
            append("Entry: ${c.entry.ifBlank { "(auto)" }} → ${e?.name ?: "nothing to run"}; runner: ${c.runner}${e?.let { " (${runnerFor(it, c)})" } ?: ""}\n")
            if (c.args.isNotBlank()) append("Args: ${c.args}\n")
            append("Env: ${c.env.entries.joinToString(", ") { "${it.key}=${it.value}" }.ifEmpty { "none" }}\n")
            append("Settings: ${if (c.settings.length() == 0) "none" else c.settings.toString()}\n")
            append("Check before run: ${if (c.checkBeforeRun) "on" else "off"}")
            if (c.width > 0 || c.height > 0) append("\nWindow: ${if (c.width > 0) c.width else "auto"} x ${if (c.height > 0) c.height else "auto"}")
            validate(dir, c).takeIf { it.isNotEmpty() }?.let { append("\n" + it.joinToString("\n")) }
        }
    }
}
