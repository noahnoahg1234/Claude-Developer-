package com.claudedev.app.ui

import android.annotation.SuppressLint
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.claudedev.app.ClaudeDevApp
import kotlinx.coroutines.launch

object MiniOsTerminal {
    val lines = mutableStateListOf<String>()
    val appConsole = mutableStateListOf<String>()
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun MiniOsScreen() {
    val app = ClaudeDevApp.instance
    val os = app.miniOs
    val lines = MiniOsTerminal.lines
    var cmd by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    LaunchedEffect(Unit) {
        if (lines.isEmpty()) lines.add(os.motd())
        app.onClearTerminal = { lines.clear() }
    }
    LaunchedEffect(lines.size) { if (lines.isNotEmpty()) list.scrollToItem(lines.size - 1) }
    val openApp = app.openApp.value

    Column(Modifier.fillMaxSize().background(C.Bg)) {
        // OS Creator: which OS is running, and a switcher.
        var osMenu by remember { mutableStateOf(false) }
        val current = os.current
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (current != null) "● $current" else "○ Stock Mini OS", style = Mono.copy(color = if (current != null) C.Green else C.Muted),
                modifier = Modifier.weight(1f))
            if (current != null) TextButton(onClick = { scope.launch { lines.add(os.run("osctl home")) } }) { Text("Desktop") }
            Box {
                TextButton(onClick = { osMenu = true }) { Text("OS ▾") }
                DropdownMenu(osMenu, { osMenu = false }) {
                    val all = remember(osMenu) { os.builder.list() }
                    if (all.isEmpty()) DropdownMenuItem({ Text("No OSes yet — ask Claude to make one") }, onClick = { osMenu = false })
                    all.forEach { name ->
                        DropdownMenuItem({ Text((if (name == current) "● " else "") + "Boot $name") }, onClick = {
                            osMenu = false
                            lines.add(os.prompt + "osctl boot $name")
                            scope.launch { lines.add(runCatching { os.boot(name) }.getOrElse { "osctl: ${it.message}" }) }
                        })
                    }
                    if (current != null) DropdownMenuItem({ Text("Shut down $current") }, onClick = {
                        osMenu = false; app.openApp.value = null; lines.add(os.shutdown())
                    })
                }
            }
        }
        if (openApp != null) {
            // App window
            Column(Modifier.fillMaxWidth().weight(1.3f).padding(6.dp).background(C.Surface, RoundedCornerShape(10.dp))) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 10.dp)) {
                    Text("▣ ${openApp.title}", style = Mono.copy(color = C.Orange), modifier = Modifier.weight(1f))
                    IconButton(onClick = { app.openApp.value = openApp.copy(nonce = System.nanoTime()) }) { Icon(Icons.Default.Refresh, "Reload") }
                    IconButton(onClick = { app.openApp.value = null }) { Icon(Icons.Default.Close, "Close app") }
                }
                key(openApp.nonce) {
                    AndroidView(
                        factory = { ctx ->
                            WebView(ctx).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                @Suppress("DEPRECATION")
                                settings.allowFileAccess = true
                                webViewClient = WebViewClient()
                                webChromeClient = object : WebChromeClient() {
                                    override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                                        MiniOsTerminal.appConsole.add("[${openApp.title}] ${m.message()}")
                                        lines.add("[${openApp.title}:${m.lineNumber()}] ${m.message()}")
                                        return true
                                    }
                                }
                                loadUrl("file://" + openApp.file.absolutePath)
                            }
                        },
                        modifier = Modifier.fillMaxSize().padding(4.dp),
                    )
                }
            }
        }
        // Terminal
        LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 10.dp), state = list) {
            items(lines) { Text(it, style = Mono) }
        }
        Row(Modifier.padding(8.dp).fillMaxWidth().background(C.Surface, RoundedCornerShape(8.dp)).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(os.prompt, style = Mono.copy(color = C.Green))
            BasicTextField(
                cmd, { cmd = it }, Modifier.weight(1f), textStyle = Mono, singleLine = true,
                cursorBrush = SolidColor(C.Orange),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = {
                    val c = cmd; cmd = ""
                    lines.add(os.prompt + c)
                    scope.launch { val out = os.run(c); if (out.isNotEmpty()) lines.add(out) }
                }),
            )
        }
    }
}
