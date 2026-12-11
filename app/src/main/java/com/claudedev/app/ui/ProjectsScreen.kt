package com.claudedev.app.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.claudedev.app.ClaudeDevApp
import com.claudedev.app.Tabs
import com.claudedev.app.projects.AppConfig
import com.claudedev.app.projects.ProjectStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ProjectsScreen() {
    val app = ClaudeDevApp.instance
    val store = app.projects
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val version = store.version.intValue
    var showNew by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<ProjectStore.Project?>(null) }
    var configuring by remember { mutableStateOf<ProjectStore.Project?>(null) }
    var output by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf("") }
    var fullAccess by remember { mutableStateOf(store.hasFullAccess()) }

    // Re-check storage access when coming back from Android settings.
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME && store.hasFullAccess() != fullAccess) {
                fullAccess = store.hasFullAccess(); runCatching { store.setup() }
            }
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        fullAccess = store.hasFullAccess(); runCatching { store.setup() }
    }

    val projects by produceState(emptyList<ProjectStore.Project>(), version) {
        value = withContext(Dispatchers.IO) { runCatching { store.list() }.getOrDefault(emptyList()) }
    }

    Column(Modifier.fillMaxSize().background(C.Bg).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Projects", style = MaterialTheme.typography.titleLarge)
                Text(
                    if (store.isShared) "Phone storage › Documents › Claude Projects" else store.root.path,
                    color = C.Muted, fontSize = 12.sp,
                )
            }
            Button(onClick = { showNew = true }) { Icon(Icons.Default.Add, null); Text("New") }
        }
        if (!fullAccess) {
            Card(Modifier.fillMaxWidth().padding(top = 8.dp), colors = CardDefaults.cardColors(containerColor = C.Surface)) {
                Column(Modifier.padding(12.dp)) {
                    Text(
                        if (Build.VERSION.SDK_INT >= 30) "Optional: allow all-files access so Claude can also open files you copy into Claude Projects with other apps."
                        else "Allow storage access to keep your projects in Documents/Claude Projects.",
                        fontSize = 13.sp,
                    )
                    TextButton(onClick = {
                        if (Build.VERSION.SDK_INT >= 30) runCatching {
                            ctx.startActivity(Intent(AndroidSettings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}")))
                        }.onFailure { ctx.startActivity(Intent(AndroidSettings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
                        else askPermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    }) { Text("Allow access") }
                }
            }
        }
        if (message.isNotEmpty()) Text(message, color = C.Green, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
        Spacer(Modifier.height(6.dp))
        if (projects.isEmpty()) Text("No projects yet. Tap New, or ask Claude to build something.", color = C.Muted)
        LazyColumn(Modifier.weight(1f)) {
            items(projects, key = { it.name }) { p ->
                ProjectCard(
                    p, active = store.active.value == p.name,
                    onFiles = { app.browseDir.value = p.dir; app.openFile.value = null; app.tab.intValue = Tabs.FILES },
                    onRun = {
                        val entry = store.entryPoint(p.dir)
                        if (entry == null) message = "${p.name} has nothing to run yet (index.html, main.js or main.sh)."
                        else scope.launch { output = runForUser(app, entry) }
                    },
                    onAsk = {
                        store.setActive(p.name)
                        app.chatDraft.value = "In my project ${p.name}, "
                        app.tab.intValue = Tabs.CLAUDE
                    },
                    onActive = { store.setActive(if (store.active.value == p.name) null else p.name) },
                    onExport = {
                        scope.launch {
                            message = withContext(Dispatchers.IO) {
                                runCatching { "Saved ${store.export(p.name).name} in Claude Projects/Exports" }.getOrElse { "Export failed: ${it.message}" }
                            }
                        }
                    },
                    onDelete = { deleting = p },
                    onConfig = { configuring = p },
                )
            }
        }
    }

    if (showNew) NewProjectDialog(onDone = { name, template, desc ->
        showNew = false
        if (name != null) message = runCatching {
            val p = store.create(name, template, desc); store.setActive(p.name); "Created ${p.name}"
        }.getOrElse { it.message ?: "Failed" }
    })
    deleting?.let { p ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete ${p.name}?") },
            text = { Text("All ${p.files} files in this project will be deleted from your phone.") },
            confirmButton = { TextButton(onClick = { runCatching { store.delete(p.name) }; deleting = null }) { Text("Delete", color = C.Red) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
    output?.let { OutputDialog(it) { output = null } }
    configuring?.let { p ->
        AppConfigDialog(p.dir, onDone = { msg -> configuring = null; if (msg != null) { message = msg; store.changed() } })
    }
}

/** Edits a project's app.json. */
@Composable
private fun AppConfigDialog(dir: java.io.File, onDone: (String?) -> Unit) {
    val loaded = remember(dir) { runCatching { AppConfig.load(dir) } }
    val c0 = loaded.getOrNull() ?: AppConfig(dir.name)
    var name by remember { mutableStateOf(c0.name) }
    var version by remember { mutableStateOf(c0.version) }
    var icon by remember { mutableStateOf(c0.icon) }
    var desc by remember { mutableStateOf(c0.description) }
    var entry by remember { mutableStateOf(c0.entry) }
    var runner by remember { mutableStateOf(c0.runner) }
    var args by remember { mutableStateOf(c0.args) }
    var env by remember { mutableStateOf(c0.env.entries.joinToString("\n") { "${it.key}=${it.value}" }) }
    var settings by remember { mutableStateOf(if (c0.settings.length() == 0) "{}" else c0.settings.toString(2)) }
    var check by remember { mutableStateOf(c0.checkBeforeRun) }
    var width by remember { mutableStateOf(if (c0.width > 0) c0.width.toString() else "") }
    var height by remember { mutableStateOf(if (c0.height > 0) c0.height.toString() else "") }
    var error by remember { mutableStateOf(loaded.exceptionOrNull()?.let { "${it.message} — saving replaces it." } ?: "") }
    AlertDialog(
        onDismissRequest = { onDone(null) },
        title = { Text("App config • ${dir.name}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row {
                    OutlinedTextField(icon, { icon = it.take(8) }, singleLine = true, label = { Text("Icon") }, modifier = Modifier.width(80.dp))
                    Spacer(Modifier.width(6.dp))
                    OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Name") }, modifier = Modifier.weight(1f))
                }
                OutlinedTextField(version, { version = it }, singleLine = true, label = { Text("Version") })
                OutlinedTextField(desc, { desc = it }, singleLine = true, label = { Text("Description") })
                OutlinedTextField(entry, { entry = it }, singleLine = true, label = { Text("Entry file (empty = auto)") },
                    placeholder = { Text(AppConfig.entry(dir, c0)?.name ?: "index.html") })
                Text("Runner", color = C.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    AppConfig.RUNNERS.forEach { r ->
                        FilterChip(selected = runner == r, onClick = { runner = r }, label = { Text(r) }, modifier = Modifier.padding(end = 4.dp))
                    }
                }
                OutlinedTextField(args, { args = it }, singleLine = true, label = { Text("Arguments") })
                OutlinedTextField(env, { env = it }, label = { Text("Env vars (KEY=value per line)") }, textStyle = Mono, minLines = 2)
                OutlinedTextField(settings, { settings = it }, label = { Text("Settings (JSON)") }, textStyle = Mono, minLines = 3)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Check code before each run", Modifier.weight(1f))
                    Switch(check, { check = it })
                }
                Row {
                    OutlinedTextField(width, { width = it.filter(Char::isDigit).take(4) }, singleLine = true, label = { Text("Window W") }, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(6.dp))
                    OutlinedTextField(height, { height = it.filter(Char::isDigit).take(4) }, singleLine = true, label = { Text("Window H") }, modifier = Modifier.weight(1f))
                }
                Text("Web pages read these as window.APP_CONFIG (include app.config.js). JS gets APP_CONFIG and args; shell scripts get the env vars.",
                    color = C.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
                if (error.isNotEmpty()) Text(error, color = C.Red, fontSize = 12.sp)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                error = runCatching {
                    // Replace env and settings wholesale: what's in the boxes is the new value.
                    val base = c0.copy(env = emptyMap(), settings = org.json.JSONObject())
                    val c = AppConfig.update(base, mapOf(
                        "name" to name, "version" to version, "icon" to icon, "description" to desc, "entry" to entry,
                        "runner" to runner, "args" to args, "env" to env, "settings" to settings.ifBlank { "{}" },
                        "check_before_run" to check, "width" to width.ifBlank { "0" }, "height" to height.ifBlank { "0" },
                    ))
                    AppConfig.save(dir, c)
                    val notes = AppConfig.validate(dir, c)
                    onDone("Saved app config for ${dir.name}" + if (notes.isEmpty()) "" else " — " + notes.joinToString("; "))
                    ""
                }.getOrElse { it.message ?: "Couldn't save" }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = { onDone(null) }) { Text("Cancel") } },
    )
}

@Composable
private fun ProjectCard(
    p: ProjectStore.Project, active: Boolean,
    onFiles: () -> Unit, onRun: () -> Unit, onAsk: () -> Unit, onActive: () -> Unit, onExport: () -> Unit, onDelete: () -> Unit,
    onConfig: () -> Unit,
) {
    val cfg = remember(p) { if (AppConfig.exists(p.dir)) runCatching { AppConfig.load(p.dir) }.getOrNull() else null }
    var menu by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable(onClick = onFiles), colors = CardDefaults.cardColors(containerColor = C.Surface)) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (cfg != null) Text(cfg.icon, fontSize = 22.sp)
                else Icon(
                    when (p.kind) { "web" -> Icons.Default.Language; "javascript" -> Icons.Default.Code; "shell" -> Icons.Default.Terminal; else -> Icons.Default.Folder },
                    null, tint = C.Orange,
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(cfg?.name?.takeIf { it != p.name }?.let { "$it  (${p.name})" } ?: p.name, fontWeight = FontWeight.Bold)
                        if (active) Text("  ● active", color = C.Green, fontSize = 12.sp)
                    }
                    Text(
                        (cfg?.let { "v${it.version} • " } ?: "") + "${p.kind} • ${p.files} files • ${sizeText(p.bytes)} • " +
                            SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(p.modified)),
                        style = Mono.copy(color = C.Muted, fontSize = 12.sp),
                    )
                }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text(if (active) "Unset active" else "Set active") }, { menu = false; onActive() }, leadingIcon = { Icon(Icons.Default.Star, null) })
                        DropdownMenuItem({ Text("App config") }, { menu = false; onConfig() }, leadingIcon = { Icon(Icons.Default.Settings, null) })
                        DropdownMenuItem({ Text("Export .zip") }, { menu = false; onExport() }, leadingIcon = { Icon(Icons.Default.Archive, null) })
                        DropdownMenuItem({ Text("Delete", color = C.Red) }, { menu = false; onDelete() }, leadingIcon = { Icon(Icons.Default.Delete, null, tint = C.Red) })
                    }
                }
            }
            if (p.description.isNotEmpty()) Text(p.description, color = C.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
            Row {
                TextButton(onClick = onFiles) { Icon(Icons.Default.FolderOpen, null, Modifier.size(18.dp)); Text(" Files") }
                TextButton(onClick = onRun) { Icon(Icons.Default.PlayArrow, null, Modifier.size(18.dp)); Text(" Run") }
                TextButton(onClick = onConfig) { Icon(Icons.Default.Tune, null, Modifier.size(18.dp)); Text(" Config") }
                TextButton(onClick = onAsk) { Icon(Icons.Default.AutoAwesome, null, Modifier.size(18.dp)); Text(" Ask") }
            }
        }
    }
}

@Composable
private fun NewProjectDialog(onDone: (String?, String, String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var desc by remember { mutableStateOf("") }
    var template by remember { mutableStateOf("web") }
    AlertDialog(
        onDismissRequest = { onDone(null, "", "") },
        title = { Text("New project") },
        text = {
            Column {
                OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Name") })
                OutlinedTextField(desc, { desc = it }, singleLine = true, label = { Text("Description (optional)") })
                Spacer(Modifier.height(8.dp))
                Text("Template", color = C.Muted, fontSize = 12.sp)
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    ProjectStore.TEMPLATES.forEach { t ->
                        FilterChip(selected = template == t, onClick = { template = t }, label = { Text(t) }, modifier = Modifier.padding(end = 4.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onDone(name, template, desc) }, enabled = name.isNotBlank()) { Text("Create") } },
        dismissButton = { TextButton(onClick = { onDone(null, "", "") }) { Text("Cancel") } },
    )
}
