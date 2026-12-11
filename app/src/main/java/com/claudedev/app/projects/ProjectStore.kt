package com.claudedev.app.projects

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The "Claude Projects" folder on the phone's shared storage
 * (Documents/Claude Projects), where every project lives as a folder.
 * You can see it in any file manager or over USB. If shared storage
 * can't be used, the folder is kept in the app's own external folder.
 */
class ProjectStore(private val context: Context) {

    data class Project(
        val name: String,
        val dir: File,
        val description: String,
        val kind: String,
        val files: Int,
        val bytes: Long,
        val modified: Long,
    )

    private val prefs = context.getSharedPreferences("claude_dev", Context.MODE_PRIVATE)

    /** Where the projects live. Changes after storage access is granted. */
    var root: File = pickRoot()
        private set
    /** True when the folder is on shared storage (Documents/Claude Projects). */
    val isShared: Boolean get() = root.path.startsWith(publicDir().path)
    /** Bumped on every change so screens re-read the folder. */
    val version = mutableIntStateOf(0)
    val active = mutableStateOf(prefs.getString("active_project", null))

    fun changed() { version.intValue++ }

    /** Saved versions of files, kept before every change. */
    val history by lazy { FileHistory(this) }

    fun contains(f: File): Boolean {
        val base = root.canonicalFile; val c = f.canonicalFile
        return c == base || c.path.startsWith(base.path + File.separator)
    }

    private fun publicDir() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), FOLDER)
    private fun privateDir() = File(context.getExternalFilesDir(null) ?: context.filesDir, FOLDER)

    /** Android 9 and older need the storage permission to write to Documents. */
    fun needsPermission(): Boolean = Build.VERSION.SDK_INT <= 29 &&
        context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED

    /** Android 11+: "All files access" lets Claude also see files other apps put in the folder. */
    fun hasFullAccess(): Boolean = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager() else !needsPermission()

    private fun pickRoot(): File {
        val pub = publicDir()
        if (!needsPermission()) {
            runCatching {
                pub.mkdirs()
                val probe = File(pub, ".probe-${System.nanoTime()}")
                if (probe.createNewFile()) { probe.delete(); return pub }
            }
        }
        return privateDir().apply { mkdirs() }
    }

    /** Creates the folder with a README and a welcome project on first run. Safe to call again. */
    fun setup(): String {
        root = pickRoot()
        root.mkdirs()
        val readme = File(root, "README.txt")
        if (!readme.exists()) runCatching {
            readme.writeText(
                "Claude Projects\n\n" +
                    "Every folder here is a project made with Claude Dev.\n" +
                    "Open the Projects tab in Claude Dev to create, run and export them,\n" +
                    "or ask Claude to build something new.\n",
            )
        }
        if (!prefs.getBoolean("welcome_created", false)) {
            runCatching { if (!File(root, "welcome").exists()) create("welcome", "web", "A starter web app. Ask Claude to change it.") }
            prefs.edit().putBoolean("welcome_created", true).apply()
        }
        changed()
        return root.path
    }

    fun list(): List<Project> = (root.listFiles() ?: emptyArray())
        .filter { it.isDirectory && !it.name.startsWith(".") && it.name != EXPORTS }
        .map { load(it) }
        .sortedByDescending { it.modified }

    fun find(name: String): Project? = File(root, safeName(name)).takeIf { it.isDirectory }?.let { load(it) }

    private fun load(dir: File): Project {
        val meta = File(dir, META)
        val lines = if (meta.exists()) runCatching { meta.readLines() }.getOrDefault(emptyList()) else emptyList()
        val kind = lines.firstOrNull { it.startsWith("type:") }?.substringAfter(':')?.trim() ?: guessKind(dir)
        val desc = lines.firstOrNull { it.startsWith("description:") }?.substringAfter(':')?.trim() ?: ""
        val files = dir.walkTopDown().filter { it.isFile }.toList()
        val modified = (files.maxOfOrNull { it.lastModified() } ?: 0L).coerceAtLeast(dir.lastModified())
        return Project(dir.name, dir, desc, kind, files.count { it.name != META }, files.sumOf { it.length() }, modified)
    }

    private fun guessKind(dir: File) = when {
        File(dir, "index.html").exists() -> "web"
        File(dir, "main.js").exists() -> "javascript"
        File(dir, "main.sh").exists() -> "shell"
        else -> "blank"
    }

    fun create(name: String, template: String = "blank", description: String = ""): Project {
        val clean = safeName(name)
        val dir = File(root, clean)
        require(!dir.exists()) { "A project named $clean already exists" }
        require(dir.mkdirs()) { "Could not create ${dir.path}" }
        val kind = if (template in TEMPLATES) template else "blank"
        File(dir, META).writeText("type: $kind\ndescription: ${description.replace('\n', ' ')}\n")
        when (kind) {
            "web" -> {
                File(dir, "index.html").writeText(webIndex(clean))
                File(dir, "style.css").writeText(WEB_CSS)
                File(dir, "app.js").writeText(WEB_JS)
            }
            "javascript" -> File(dir, "main.js").writeText(
                "// Run with the Run button or ask Claude to run it.\nconst items = [3, 1, 2];\nconsole.log('Sorted:', items.sort());\n'done';\n")
            "shell" -> File(dir, "main.sh").writeText(
                "# Runs in the phone's shell (toybox). Run it from Projects or ask Claude.\necho \"Hello from $clean\"\ndate\nls -la\n")
            else -> File(dir, "notes.md").writeText("# $clean\n\n$description\n")
        }
        runCatching { AppConfig.save(dir, AppConfig(clean, description = description.replace('\n', ' '), icon = ICONS[kind] ?: "📦")) }
        changed()
        return load(dir)
    }

    fun delete(name: String) {
        val dir = File(root, safeName(name))
        require(dir.isDirectory) { "No project named $name" }
        dir.deleteRecursively()
        if (active.value == dir.name) setActive(null)
        changed()
    }

    fun setActive(name: String?) {
        active.value = name
        prefs.edit().putString("active_project", name).apply()
    }

    /** Zips a project into Claude Projects/Exports/NAME.zip. */
    fun export(name: String): File {
        val dir = File(root, safeName(name))
        require(dir.isDirectory) { "No project named $name" }
        val out = File(root, "$EXPORTS/${dir.name}.zip").apply { parentFile?.mkdirs() }
        ZipOutputStream(out.outputStream().buffered()).use { zip ->
            dir.walkTopDown().filter { it.isFile }.forEach { f ->
                zip.putNextEntry(ZipEntry("${dir.name}/${f.relativeTo(dir).path}"))
                f.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
        changed()
        return out
    }

    /** A path inside the Claude Projects folder ("my-app/index.html"). */
    fun resolve(path: String): File {
        val base = root.canonicalFile
        val f = File(base, path.trim().trimStart('/')).canonicalFile
        require(f == base || f.path.startsWith(base.path + File.separator)) { "Path is outside Claude Projects: $path" }
        return f
    }

    fun relative(f: File): String = f.canonicalFile.relativeTo(root.canonicalFile).path

    /** The file to run for a project: app.json's entry, or index.html, main.js or main.sh. */
    fun entryPoint(dir: File): File? = AppConfig.entry(dir, config(dir))

    /** The project's app config (defaults if app.json is missing or broken). */
    fun config(dir: File): AppConfig = runCatching { AppConfig.load(dir) }.getOrElse { AppConfig(dir.name) }

    /** The project folder a file belongs to (the top folder under Claude Projects), or null. */
    fun projectOf(f: File): File? {
        val base = root.canonicalFile
        var c: File? = f.canonicalFile
        while (c != null && c.parentFile != null && c.parentFile!!.canonicalFile != base) c = c.parentFile
        return c?.takeIf { it.parentFile?.canonicalFile == base && it.isDirectory && !it.name.startsWith(".") && it.name != EXPORTS }
    }

    companion object {
        const val FOLDER = "Claude Projects"
        const val META = ".project"
        const val EXPORTS = "Exports"
        val TEMPLATES = listOf("web", "javascript", "shell", "blank")
        private val ICONS = mapOf("web" to "🌐", "javascript" to "📜", "shell" to "🐚", "blank" to "📁")

        fun safeName(name: String): String {
            val n = name.trim().replace(Regex("[^A-Za-z0-9._ -]"), "-").trim('.', ' ')
            require(n.isNotEmpty() && n != "." && n != "..") { "Invalid name: $name" }
            return n.take(64)
        }

        private fun webIndex(name: String) = """
            <!DOCTYPE html>
            <html>
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width, initial-scale=1">
              <title>$name</title>
              <link rel="stylesheet" href="style.css">
            </head>
            <body>
              <main>
                <h1>$name</h1>
                <p>Made with Claude Dev.</p>
                <button id="btn">Tap me</button>
                <p id="out"></p>
              </main>
              <script src="app.config.js"></script>
              <script src="app.js"></script>
            </body>
            </html>
        """.trimIndent() + "\n"

        private const val WEB_CSS = """body { font-family: sans-serif; background: #1f1e1d; color: #f5f4ef; margin: 0; }
main { padding: 24px; }
h1 { color: #d97757; }
button { background: #d97757; color: white; border: 0; border-radius: 8px; padding: 10px 18px; font-size: 16px; }
"""

        private const val WEB_JS = """let taps = 0;
document.getElementById('btn').addEventListener('click', () => {
  taps++;
  document.getElementById('out').textContent = 'Tapped ' + taps + ' time' + (taps === 1 ? '' : 's');
  console.log('tap', taps);
});
"""
    }
}
