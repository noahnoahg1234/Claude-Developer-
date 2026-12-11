package com.claudedev.app.ui

import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.claudedev.app.ClaudeDevApp
import kotlinx.coroutines.launch

@Composable
fun BrowserScreen() {
    val b = ClaudeDevApp.instance.browser
    val scope = rememberCoroutineScope()
    var address by remember(b.pageUrl.value) { mutableStateOf(b.pageUrl.value) }
    var showConsole by remember { mutableStateOf(false) }
    var jsInput by remember { mutableStateOf("") }

    Column(Modifier.fillMaxSize().background(C.Bg)) {
        // Tabs
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            b.tabs.forEach { t ->
                val active = t.id == b.activeTab.value
                Row(
                    Modifier.padding(2.dp).background(if (active) C.Surface2 else C.Surface, RoundedCornerShape(8.dp))
                        .clickable { b.switchTab(t.id) }.padding(start = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(t.title.take(18), style = Mono.copy(color = if (active) C.Text else C.Muted))
                    IconButton(onClick = { b.closeTab(t.id) }, Modifier.size(28.dp)) { Icon(Icons.Default.Close, "Close", Modifier.size(14.dp)) }
                }
            }
            IconButton(onClick = { b.newTab() }) { Icon(Icons.Default.Add, "New tab", tint = C.Orange) }
        }
        // Address bar
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { scope.launch { b.navigate("back") } }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            IconButton(onClick = { scope.launch { b.navigate("forward") } }) { Icon(Icons.AutoMirrored.Filled.ArrowForward, "Forward") }
            OutlinedTextField(
                value = address, onValueChange = { address = it }, singleLine = true, textStyle = Mono,
                modifier = Modifier.weight(1f),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { scope.launch { b.open(address) } }),
            )
            IconButton(onClick = { scope.launch { b.navigate("reload") } }) { Icon(Icons.Default.Refresh, "Reload") }
            IconButton(onClick = { showConsole = !showConsole }) { Icon(Icons.Default.Code, "Console", tint = if (showConsole) C.Orange else C.Muted) }
        }
        if (b.loading.value) LinearProgressIndicator(progress = { b.loadProgress.value / 100f }, Modifier.fillMaxWidth(), color = C.Orange)

        AndroidView(
            factory = { ctx -> FrameLayout(ctx).apply { b.detach(); addView(b.webView) } },
            modifier = Modifier.weight(1f).fillMaxWidth(),
        )
        DisposableEffect(Unit) { onDispose { b.detach() } }

        if (showConsole) {
            Column(Modifier.fillMaxWidth().height(220.dp).background(C.Surface)) {
                Text(" Console", style = Mono.copy(color = C.Orange))
                LazyColumn(Modifier.weight(1f).padding(horizontal = 6.dp)) { items(b.console) { Text(it, style = Mono) } }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(jsInput, { jsInput = it }, Modifier.weight(1f), textStyle = Mono, singleLine = true,
                        placeholder = { Text("JavaScript…", style = Mono) },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = {
                            val code = jsInput; jsInput = ""
                            scope.launch { b.console.add("> $code"); b.console.add(b.runJs(code)) }
                        }))
                }
            }
        }
    }
}
