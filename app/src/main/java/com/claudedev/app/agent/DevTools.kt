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
                val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
                val hdrs = conn.headerFields.filterKeys { it != null }
                    .entries.joinToString("\n") { "${it.key}: ${it.value.joinToString(", ")}" }
                "HTTP $code ${conn.responseMessage} (${System.currentTimeMillis() - start} ms)\n$hdrs\n\n${text.take(50_000)}"
            } finally { conn.disconnect() }
        }

    /** Runs a command in the app's own sandbox shell. */
    suspend fun shell(context: Context, command: String, timeoutSec: Long = 60, dir: File? = null): String = withContext(Dispatchers.IO) {
        val home = File(context.filesDir, "shell").apply { mkdirs() }
        val p = ProcessBuilder("/system/bin/sh", "-c", command)
            .directory(dir ?: home).redirectErrorStream(true)
            .apply { environment()["HOME"] = home.path }
            .start()
        val out = StringBuilder()
        val t = Thread { p.inputStream.bufferedReader().forEachLine { if (out.length < 100_000) out.append(it).append('\n') } }
        t.start()
        val done = p.waitFor(timeoutSec, TimeUnit.SECONDS)
        if (!done) p.destroyForcibly()
        t.join(2000)
        out.append(if (done) "[exit ${p.exitValue()}]" else "[timed out]")
        out.toString()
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
