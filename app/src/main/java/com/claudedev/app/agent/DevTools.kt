package com.claudedev.app.agent

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.StatFs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

/** Shared helpers used both by Claude's tools and by the Dev Tools screen. */
object DevUtils {

    suspend fun http(method: String, url: String, headers: Map<String, String>, body: String?): String =
        withContext(Dispatchers.IO) {
            val start = System.currentTimeMillis()
            require(url.startsWith("http://") || url.startsWith("https://")) { "URL must start with http:// or https://" }
            val conn = URL(url).openConnection() as HttpURLConnection
            try {
                conn.requestMethod = method.uppercase()
                conn.connectTimeout = 15_000; conn.readTimeout = 30_000
                headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
                if (!body.isNullOrEmpty() && method.uppercase() !in setOf("GET", "HEAD")) {
                    conn.doOutput = true
                    conn.outputStream.use { it.write(body.toByteArray()) }
                }
                val code = conn.responseCode
                val stream = if (code >= 400) conn.errorStream else conn.inputStream
                // Read at most 1 MB so a huge response can't run the phone out of memory.
                val text = stream?.use { readLimited(it, 1_000_000) } ?: ""
                val hdrs = conn.headerFields.filterKeys { it != null }
                    .entries.joinToString("\n") { "${it.key}: ${it.value.joinToString(", ")}" }
                "HTTP $code ${conn.responseMessage} (${System.currentTimeMillis() - start} ms)\n$hdrs\n\n${text.take(50_000)}"
            } finally { conn.disconnect() }
        }

    private fun readLimited(input: java.io.InputStream, max: Int): String {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16_384)
        while (out.size() < max) {
            val n = input.read(buf, 0, minOf(buf.size, max - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        val more = out.size() >= max && input.read() >= 0
        return out.toString("UTF-8") + if (more) "\n…[response cut at ${max / 1000} KB]" else ""
    }

    /** Downloads [url] to [dest], refusing anything larger than [maxBytes]. */
    fun download(url: String, dest: File, maxBytes: Long): String {
        require(url.startsWith("http://") || url.startsWith("https://")) { "Only http:// and https:// URLs can be downloaded" }
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15_000; conn.readTimeout = 60_000
            conn.instanceFollowRedirects = true
            val code = conn.responseCode
            require(code in 200..299) { "HTTP $code ${conn.responseMessage}" }
            require(conn.contentLengthLong <= maxBytes) { "File is too big (${conn.contentLengthLong / 1_048_576} MB)" }
            val tmp = File(dest.path + ".part")
            var total = 0L
            conn.inputStream.use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(65_536)
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        total += n
                        if (total > maxBytes) { out.close(); tmp.delete(); throw IllegalArgumentException("File is bigger than ${maxBytes / 1_000_000} MB") }
                        out.write(buf, 0, n)
                    }
                }
            }
            if (dest.exists()) dest.delete()
            require(tmp.renameTo(dest)) { "Could not save ${dest.name}" }
            return "Downloaded $total bytes (${conn.contentType ?: "unknown type"}) to ${dest.name}"
        } finally { conn.disconnect() }
    }

    /** Extracts a zip, refusing entries that would land outside [dest]. Returns the file count. */
    fun unzip(zip: File, dest: File): Int {
        val base = dest.canonicalFile.apply { mkdirs() }
        var count = 0
        java.util.zip.ZipInputStream(zip.inputStream().buffered()).use { zin ->
            while (true) {
                val e = zin.nextEntry ?: break
                val out = File(base, e.name).canonicalFile
                require(out.path.startsWith(base.path + File.separator)) { "Unsafe path in zip: ${e.name}" }
                if (e.isDirectory) out.mkdirs()
                else { out.parentFile?.mkdirs(); out.outputStream().use { zin.copyTo(it) }; count++ }
                require(count <= 5000) { "Zip has too many files" }
            }
        }
        return count
    }

    fun convert(op: String, text: String): String = when (op) {
        "base64_encode" -> android.util.Base64.encodeToString(text.toByteArray(), android.util.Base64.NO_WRAP)
        "base64_decode" -> String(android.util.Base64.decode(text.trim(), android.util.Base64.DEFAULT))
        "url_encode" -> java.net.URLEncoder.encode(text, "UTF-8")
        "url_decode" -> java.net.URLDecoder.decode(text, "UTF-8")
        "sha256", "sha1", "md5" -> java.security.MessageDigest.getInstance(mapOf("sha256" to "SHA-256", "sha1" to "SHA-1", "md5" to "MD5").getValue(op))
            .digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
        "json_format" -> text.trim().let { if (it.startsWith("[")) org.json.JSONArray(it).toString(2) else org.json.JSONObject(it).toString(2) }
        "json_minify" -> text.trim().let { if (it.startsWith("[")) org.json.JSONArray(it).toString() else org.json.JSONObject(it).toString() }
        "uuid" -> java.util.UUID.randomUUID().toString()
        "now" -> "${java.util.Date()} (unix ${System.currentTimeMillis() / 1000})"
        "unix_to_date" -> text.trim().toLong().let { java.util.Date(if (it < 100_000_000_000L) it * 1000 else it).toString() }
        "html_escape" -> text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        else -> throw IllegalArgumentException("Unknown op $op")
    }

    /** Runs a command in the app's own sandbox shell. */
    suspend fun shell(context: Context, command: String, timeoutSec: Long = 60, dir: File? = null,
                      env: Map<String, String> = emptyMap()): String = withContext(Dispatchers.IO) {
        val home = File(context.filesDir, "shell").apply { mkdirs() }
        val p = try {
            ProcessBuilder("/system/bin/sh", "-c", command)
                .directory(dir ?: home).redirectErrorStream(true)
                .apply { environment()["HOME"] = home.path; environment().putAll(env) }
                .start()
        } catch (e: Exception) { return@withContext "Could not start the shell: ${e.message}" }
        val out = StringBuilder()
        // The reader thread and this one both touch [out], so lock it.
        val t = Thread { runCatching { p.inputStream.bufferedReader().forEachLine { synchronized(out) { if (out.length < 100_000) out.append(it).append('\n') } } } }
        t.start()
        val done = p.waitFor(timeoutSec, TimeUnit.SECONDS)
        if (!done) p.destroyForcibly()
        t.join(2000)
        synchronized(out) { out.toString() } + if (done) "[exit ${p.exitValue()}]" else "[timed out after ${timeoutSec}s]"
    }

    fun deviceInfo(context: Context): String {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mem = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val stat = StatFs(Environment.getDataDirectory().path)
        return """
            Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})
            Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})
            ABIs: ${Build.SUPPORTED_ABIS.joinToString()}
            CPU cores: ${Runtime.getRuntime().availableProcessors()}
            RAM: ${mem.availMem / 1_048_576} MB free of ${mem.totalMem / 1_048_576} MB
            Storage: ${stat.availableBytes / 1_048_576} MB free of ${stat.totalBytes / 1_048_576} MB
            App heap max: ${Runtime.getRuntime().maxMemory() / 1_048_576} MB
        """.trimIndent()
    }

    fun logcat(lines: Int = 300): String = runCatching {
        val p = ProcessBuilder("logcat", "-d", "-t", lines.toString()).redirectErrorStream(true).start()
        p.inputStream.bufferedReader().readText()
    }.getOrElse { "logcat unavailable: ${it.message}" }
}
