package com.claudedev.app.ui

import android.util.Base64
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.claudedev.app.ClaudeDevApp
import com.claudedev.app.agent.DevUtils
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val TOOLS = listOf("HTTP", "JSON", "Base64", "URL", "Hash", "Regex", "Time", "Shell", "Device", "Logcat")

@Composable
fun DevToolsScreen() {
    var tool by remember { mutableStateOf("HTTP") }
    Column(Modifier.fillMaxSize().background(C.Bg)) {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(6.dp)) {
            TOOLS.forEach { t -> FilterChip(selected = tool == t, onClick = { tool = t }, label = { Text(t) }, modifier = Modifier.padding(end = 4.dp)) }
        }
        Box(Modifier.weight(1f).padding(10.dp)) {
            when (tool) {
                "HTTP" -> HttpTool()
                "JSON" -> TransformTool("Paste JSON", listOf(
                    "Format" to { s: String -> pretty(s) },
                    "Minify" to { s: String -> if (s.trim().startsWith("[")) JSONArray(s).toString() else JSONObject(s).toString() },
                ))
                "Base64" -> TransformTool("Text or Base64", listOf(
                    "Encode" to { s: String -> Base64.encodeToString(s.toByteArray(), Base64.NO_WRAP) },
                    "Decode" to { s: String -> String(Base64.decode(s.trim(), Base64.DEFAULT)) },
                ))
                "URL" -> TransformTool("Text or URL", listOf(
                    "Encode" to { s: String -> URLEncoder.encode(s, "UTF-8") },
                    "Decode" to { s: String -> URLDecoder.decode(s, "UTF-8") },
                ))
                "Hash" -> TransformTool("Text to hash", listOf("MD5", "SHA-1", "SHA-256", "SHA-512").map { alg ->
                    alg to { s: String -> MessageDigest.getInstance(alg).digest(s.toByteArray()).joinToString("") { "%02x".format(it) } }
                })
                "Regex" -> RegexTool()
                "Time" -> TransformTool("Unix timestamp or empty for now", listOf(
                    "To date" to { s: String -> val t = s.trim().toLongOrNull() ?: (System.currentTimeMillis() / 1000)
                        val ms = if (t > 99_999_999_999) t else t * 1000
                        SimpleDateFormat("yyyy-MM-dd HH:mm:ss zzz", Locale.US).format(Date(ms)) },
                    "Now" to { _: String -> "${System.currentTimeMillis() / 1000}\n${System.currentTimeMillis()} ms" },
                ))
                "Shell" -> ShellTool()
                "Device" -> Output(DevUtils.deviceInfo(ClaudeDevApp.instance))
                "Logcat" -> LogcatTool()
            }
        }
    }
}

private fun pretty(s: String) = if (s.trim().startsWith("[")) JSONArray(s).toString(2) else JSONObject(s).toString(2)

@Composable
private fun Output(text: String) {
    SelectionContainer {
        Text(text, style = Mono, modifier = Modifier.fillMaxWidth().background(C.Surface).padding(8.dp)
            .verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()))
    }
}

@Composable
private fun TransformTool(hint: String, actions: List<Pair<String, (String) -> String>>) {
    var input by remember(hint) { mutableStateOf("") }
    var out by remember(hint) { mutableStateOf("") }
    Column {
        OutlinedTextField(input, { input = it }, Modifier.fillMaxWidth().height(160.dp), textStyle = Mono, label = { Text(hint) })
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            actions.forEach { (name, f) ->
                Button(onClick = { out = try { f(input) } catch (e: Exception) { "Error: ${e.message}" } }, Modifier.padding(4.dp)) { Text(name) }
            }
        }
        Output(out)
    }
}

@Composable
private fun HttpTool() {
    var method by remember { mutableStateOf("GET") }
    var url by remember { mutableStateOf("https://api.github.com") }
    var headers by remember { mutableStateOf("Accept: application/json") }
    var body by remember { mutableStateOf("") }
    var out by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            listOf("GET", "POST", "PUT", "PATCH", "DELETE").forEach { m ->
                FilterChip(selected = method == m, onClick = { method = m }, label = { Text(m) }, modifier = Modifier.padding(end = 4.dp))
            }
        }
        OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), textStyle = Mono, label = { Text("URL") }, singleLine = true)
        OutlinedTextField(headers, { headers = it }, Modifier.fillMaxWidth(), textStyle = Mono, label = { Text("Headers (Name: value per line)") })
        if (method != "GET") OutlinedTextField(body, { body = it }, Modifier.fillMaxWidth().height(120.dp), textStyle = Mono, label = { Text("Body") })
        Button(onClick = {
            out = "Sending…"
            scope.launch {
                val h = headers.lines().mapNotNull { l -> l.split(":", limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }.toMap()
                out = try { DevUtils.http(method, url, h, body) } catch (e: Exception) { "Error: ${e.message}" }
            }
        }, Modifier.padding(vertical = 6.dp)) { Text("Send") }
        SelectionContainer { Text(out, style = Mono, modifier = Modifier.fillMaxWidth().background(C.Surface).padding(8.dp)) }
    }
}

@Composable
private fun RegexTool() {
    var pattern by remember { mutableStateOf("\\w+@\\w+\\.com") }
    var text by remember { mutableStateOf("mail me at claude@example.com or dev@test.com") }
    val result = remember(pattern, text) {
        try {
            val m = Regex(pattern).findAll(text).toList()
            "${m.size} match(es)\n" + m.joinToString("\n") { r ->
                "• \"${r.value}\" @${r.range.first}" + r.groupValues.drop(1).mapIndexed { i, g -> "\n    group ${i + 1}: $g" }.joinToString("")
            }
        } catch (e: Exception) { "Invalid pattern: ${e.message}" }
    }
    Column {
        OutlinedTextField(pattern, { pattern = it }, Modifier.fillMaxWidth(), textStyle = Mono, label = { Text("Pattern") }, singleLine = true)
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().height(140.dp), textStyle = Mono, label = { Text("Test text") })
        Spacer(Modifier.height(6.dp))
        Output(result)
    }
}

@Composable
private fun ShellTool() {
    var cmd by remember { mutableStateOf("ls -la; uname -a") }
    var out by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    Column {
        OutlinedTextField(cmd, { cmd = it }, Modifier.fillMaxWidth(), textStyle = Mono, label = { Text("Sandbox shell command") })
        Button(onClick = { scope.launch { out = DevUtils.shell(ClaudeDevApp.instance, cmd) } }, Modifier.padding(vertical = 6.dp)) { Text("Run") }
        Output(out)
    }
}

@Composable
private fun LogcatTool() {
    var out by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    Column {
        Row {
            Button(onClick = { scope.launch { out = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { DevUtils.logcat(400) } } }) { Text("Refresh") }
            Spacer(Modifier.width(8.dp))
            OutlinedButton(onClick = { out = ClaudeDevApp.instance.browser.console.joinToString("\n") + "\n" + MiniOsTerminal.appConsole.joinToString("\n") }) { Text("JS consoles") }
        }
        Spacer(Modifier.height(6.dp))
        Output(out)
    }
}
