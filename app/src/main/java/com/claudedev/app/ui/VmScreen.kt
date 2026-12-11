package com.claudedev.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.claudedev.app.ClaudeDevApp
import com.claudedev.app.vm.VmManager
import kotlinx.coroutines.launch

@Composable
fun VmScreen() {
    val mgr = ClaudeDevApp.instance.vms
    val vms by mgr.vms.collectAsState()
    var openId by remember { mutableStateOf<String?>(null) }
    var showCreate by remember { mutableStateOf(false) }
    val open = openId?.let { id -> vms.firstOrNull { it.id == id } }

    if (open != null) { VmConsole(mgr, open) { openId = null }; return }

    Column(Modifier.fillMaxSize().background(C.Bg).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("VM Manager", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            Button(onClick = { showCreate = true }) { Icon(Icons.Default.Add, null); Text("New VM") }
        }
        Spacer(Modifier.height(8.dp))
        if (vms.isEmpty()) Text("No VMs yet. Create one to get an isolated sandbox for building and testing code.", color = C.Muted)
        LazyColumn {
            items(vms, key = { it.id }) { vm ->
                Card(Modifier.fillMaxWidth().padding(vertical = 4.dp), colors = CardDefaults.cardColors(containerColor = C.Surface)) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Dns, null, tint = if (vm.running) C.Green else C.Muted)
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(vm.name, fontWeight = FontWeight.Bold)
                                Text("${vm.image} • ${if (vm.running) "running" else "stopped"} • ${mgr.sizeLabel(vm)} • ${mgr.snapshots(vm).size} snapshots",
                                    style = Mono.copy(color = C.Muted))
                            }
                        }
                        Row {
                            if (vm.running) TextButton(onClick = { mgr.stop(vm) }) { Text("Stop") }
                            else TextButton(onClick = { mgr.start(vm) }) { Text("Start") }
                            TextButton(onClick = { if (!vm.running) mgr.start(vm); openId = vm.id }) { Text("Console") }
                            TextButton(onClick = { mgr.snapshot(vm) }) { Text("Snapshot") }
                            TextButton(onClick = { mgr.clone(vm, vm.name + "-clone") }) { Text("Clone") }
                            TextButton(onClick = { mgr.delete(vm) }) { Text("Delete", color = C.Red) }
                        }
                    }
                }
            }
        }
    }

    if (showCreate) {
        var name by remember { mutableStateOf("vm${vms.size + 1}") }
        var image by remember { mutableStateOf("dev-sandbox") }
        var createError by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showCreate = false },
            title = { Text("New VM") },
            text = {
                Column {
                    OutlinedTextField(name, { name = it; createError = "" }, label = { Text("Name") }, singleLine = true, isError = createError.isNotEmpty())
                    if (createError.isNotEmpty()) Text(createError, color = C.Red)
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        mgr.images.forEach { img ->
                            FilterChip(selected = image == img, onClick = { image = img }, label = { Text(img) }, modifier = Modifier.padding(end = 4.dp))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    runCatching { mgr.create(name, image).also { mgr.start(it) } }
                        .onSuccess { showCreate = false }
                        .onFailure { createError = it.message ?: "Could not create the VM" }
                }) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { showCreate = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun VmConsole(mgr: VmManager, vm: VmManager.Vm, onBack: () -> Unit) {
    val lines = remember(vm.id) { mutableStateListOf(runCatching { mgr.resolve(vm, "/etc/motd").readText() }.getOrDefault("")) }
    var cmd by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    LaunchedEffect(lines.size) { if (lines.isNotEmpty()) list.scrollToItem(lines.size - 1) }

    Column(Modifier.fillMaxSize().background(C.Bg)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Text("${vm.name} console", style = MaterialTheme.typography.titleMedium)
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(8.dp), state = list) { items(lines) { Text(it, style = Mono) } }
        Row(Modifier.padding(8.dp).background(C.Surface, RoundedCornerShape(8.dp)).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${vm.name}:${vm.cwd}$ ", style = Mono.copy(color = C.Green))
            androidx.compose.foundation.text.BasicTextField(
                cmd, { cmd = it }, Modifier.weight(1f), textStyle = Mono, singleLine = true,
                cursorBrush = androidx.compose.ui.graphics.SolidColor(C.Orange),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = {
                    val c = cmd; cmd = ""
                    lines.add("${vm.name}:${vm.cwd}$ $c")
                    if (c == "clear") lines.clear() else scope.launch { lines.add(mgr.exec(vm, c).output.trimEnd()) }
                }),
            )
        }
    }
}
