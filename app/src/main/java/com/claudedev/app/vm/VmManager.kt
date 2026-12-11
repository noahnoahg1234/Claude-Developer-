package com.claudedev.app.vm

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * VM Manager: isolated sandbox machines. Each VM has its own root folder,
 * working directory, environment variables and snapshots. Commands run in
 * the phone's real shell (/system/bin/sh, toybox) jailed to the VM folder
 * by working directory and HOME, so code can be tested without touching
 * the rest of the phone.
 */
class VmManager(context: Context) {

    data class Vm(
        val id: String,
        val name: String,
        val image: String,
        val createdAt: Long,
        var running: Boolean = false,
        var cwd: String = "/",
        val env: MutableMap<String, String> = mutableMapOf(),
    )

    data class ExecResult(val exitCode: Int, val output: String)

    private val base = File(context.filesDir, "vms").apply { mkdirs() }
    private val snapshotsDir = File(context.filesDir, "vm_snapshots").apply { mkdirs() }
    private val registry = File(base, "vms.json")
    private val _vms = MutableStateFlow<List<Vm>>(emptyList())
    val vms: StateFlow<List<Vm>> = _vms

    init { load() }

    companion object {
        private val VM_PATH = Regex("""(^|[\s=:'"(<>|;&])/(home|tmp|projects|bin|etc)(?=/|\s|$|['")|;&<>:])""")
    }

    val images = listOf("toybox-shell", "dev-sandbox", "web-server", "blank")

    fun rootOf(vm: Vm) = File(base, vm.id)

    /** The current instance of a VM (UI lists hold copies). */
    private fun live(vm: Vm): Vm = _vms.value.firstOrNull { it.id == vm.id } ?: vm

    fun find(idOrName: String): Vm? =
        _vms.value.firstOrNull { it.id == idOrName || it.name.equals(idOrName, true) }

    fun create(name: String, image: String = "dev-sandbox"): Vm {
        require(name.isNotBlank()) { "VM name is required" }
        require(find(name) == null) { "A VM named $name already exists" }
        val vm = Vm(UUID.randomUUID().toString().take(8), name.trim(), image, System.currentTimeMillis())
        val root = rootOf(vm).apply { mkdirs() }
        listOf("home", "tmp", "projects", "bin", "etc").forEach { File(root, it).mkdirs() }
        File(root, "etc/motd").writeText("Welcome to ${vm.name} ($image) — Claude Dev VM\n")
        when (image) {
            "web-server" -> File(root, "projects/site").apply { mkdirs() }
                .resolve("index.html").writeText("<h1>Hello from ${vm.name}</h1>\n")
            "dev-sandbox" -> File(root, "projects/hello.sh")
                .writeText("#!/system/bin/sh\necho \"Hello from \$VM_NAME\"\n")
        }
        vm.env["VM_NAME"] = vm.name
        vm.env["VM_IMAGE"] = image
        _vms.value = _vms.value + vm
        save()
        return vm
    }

    fun start(v: Vm): String { val vm = live(v); vm.running = true; save(); refresh(); return "${vm.name} started" }
    fun stop(v: Vm): String { val vm = live(v); vm.running = false; save(); refresh(); return "${vm.name} stopped" }

    fun delete(vm: Vm): String {
        rootOf(vm).deleteRecursively()
        File(snapshotsDir, vm.id).deleteRecursively()
        _vms.value = _vms.value.filter { it.id != vm.id }
        save()
        return "${vm.name} deleted"
    }

    fun clone(vm: Vm, newName: String): Vm {
        // "demo-clone", then "demo-clone-2", … so cloning twice doesn't fail.
        var unique = newName.trim(); var n = 2
        while (find(unique) != null) unique = "${newName.trim()}-${n++}"
        val copy = create(unique, vm.image)
        rootOf(vm).copyRecursively(rootOf(copy), overwrite = true)
        copy.env.putAll(vm.env); copy.env["VM_NAME"] = unique
        save()
        return copy
    }

    /** Snapshot labels become folder names, so keep them to safe characters. */
    private fun safeLabel(label: String): String {
        val l = label.trim().replace(Regex("[^A-Za-z0-9._-]"), "_").trim('.')
        require(l.isNotEmpty()) { "Invalid snapshot label: $label" }
        return l
    }

    fun snapshot(vm: Vm, label: String? = null): String {
        val name = label?.takeIf { it.isNotBlank() }?.let { safeLabel(it) }
            ?: SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val dest = File(snapshotsDir, "${vm.id}/$name")
        dest.deleteRecursively()
        rootOf(vm).copyRecursively(dest, overwrite = true)
        return "Snapshot '$name' saved"
    }

    fun snapshots(vm: Vm): List<String> =
        File(snapshotsDir, vm.id).listFiles()?.map { it.name }?.sorted() ?: emptyList()

    fun restore(v: Vm, label: String): String {
        val vm = live(v)
        val src = File(snapshotsDir, "${vm.id}/${safeLabel(label)}")
        if (!src.exists()) return "No snapshot named $label"
        rootOf(vm).deleteRecursively()
        src.copyRecursively(rootOf(vm), overwrite = true)
        vm.cwd = "/"
        save()
        return "Restored ${vm.name} to '$label'"
    }

    fun diskUsage(vm: Vm): Long = rootOf(vm).walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /** Maps a VM path ("/projects/a.txt") to a real file inside the VM root. */
    fun resolve(vm: Vm, path: String): File {
        val root = rootOf(vm).canonicalFile
        val virtual = if (path.startsWith("/")) path else "${vm.cwd.trimEnd('/')}/$path"
        val f = File(root, virtual.trimStart('/')).canonicalFile
        require(f == root || f.path.startsWith(root.path + File.separator)) { "Path escapes the VM: $path" }
        return f
    }

    suspend fun exec(v: Vm, command: String, timeoutSec: Long = 60): ExecResult = withContext(Dispatchers.IO) {
        val vm = live(v)
        if (!vm.running) return@withContext ExecResult(1, "VM ${vm.name} is stopped. Start it first.")
        val trimmed = command.trim()
        // A plain `cd DIR` changes the VM's saved working directory. (In compound commands like
        // `cd src && ls`, cd only applies to that command, as in a real shell.)
        if ((trimmed == "cd" || trimmed.startsWith("cd ")) && !Regex("""[;&|<>`$(]""").containsMatchIn(trimmed)) {
            val target = trimmed.removePrefix("cd").trim().ifEmpty { "/home" }
            return@withContext try {
                val dir = resolve(vm, target)
                if (!dir.isDirectory) ExecResult(1, "cd: no such directory: $target")
                else {
                    vm.cwd = "/" + dir.relativeTo(rootOf(vm).canonicalFile).path
                    save(); refresh(); ExecResult(0, "")
                }
            } catch (e: IllegalArgumentException) { ExecResult(1, e.message ?: "cd failed") }
        }
        val root = rootOf(vm).canonicalFile
        val workDir = runCatching { resolve(vm, vm.cwd) }.getOrDefault(root)
        val pb = ProcessBuilder("/system/bin/sh", "-c", toRealPaths(command, root))
            .directory(workDir)
            .redirectErrorStream(true)
        pb.environment().apply {
            putAll(vm.env)
            put("HOME", File(root, "home").path)
            put("TMPDIR", File(root, "tmp").path)
            put("VM_ROOT", root.path)
            put("PATH", "${File(root, "bin").path}:/system/bin:/system/xbin")
        }
        try {
            val p = pb.start()
            val out = StringBuilder()
            val reader = Thread {
                // A killed process closes the stream; an exception here would crash the app.
                runCatching {
                    p.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { synchronized(out) { if (out.length < 200_000) out.append(it).append('\n') } }
                    }
                }
            }.apply { start() }
            val finished = p.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!finished) p.destroyForcibly()
            reader.join(2000)
            val text = synchronized(out) { out.toString() } + if (finished) "" else "\n[killed after ${timeoutSec}s timeout]"
            // Show VM paths instead of real ones.
            ExecResult(if (finished) p.exitValue() else 124, text.replace(root.path, ""))
        } catch (e: Exception) {
            ExecResult(127, "exec failed: ${e.message}")
        }
    }

    /**
     * Rewrites VM paths in a command (e.g. "/projects/a.sh") to the VM's real folder, so
     * commands see the VM's file system instead of the phone's root. System paths such as
     * /system/bin are left alone.
     */
    internal fun toRealPaths(command: String, root: File): String =
        VM_PATH.replace(command) { m -> m.groupValues[1] + root.path + "/" + m.groupValues[2] }

    fun sizeLabel(vm: Vm): String = diskUsage(vm).let { if (it < 1024) "$it B" else "${it / 1024} KB" }

    /** Emits fresh copies so the UI sees in-place changes (running, cwd). */
    private fun refresh() { _vms.value = _vms.value.map { it.copy() } }

    private fun save() {
        val arr = JSONArray()
        _vms.value.forEach { vm ->
            arr.put(JSONObject().apply {
                put("id", vm.id); put("name", vm.name); put("image", vm.image)
                put("createdAt", vm.createdAt); put("running", vm.running); put("cwd", vm.cwd)
                put("env", JSONObject(vm.env as Map<*, *>))
            })
        }
        registry.writeText(arr.toString(2))
        refresh()
    }

    private fun load() {
        if (!registry.exists()) return
        runCatching {
            val arr = JSONArray(registry.readText())
            _vms.value = (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val env = mutableMapOf<String, String>()
                o.optJSONObject("env")?.let { e -> e.keys().forEach { k -> env[k] = e.getString(k) } }
                Vm(o.getString("id"), o.getString("name"), o.getString("image"), o.getLong("createdAt"),
                    o.optBoolean("running"), o.optString("cwd", "/"), env)
            }
        }
    }
}
