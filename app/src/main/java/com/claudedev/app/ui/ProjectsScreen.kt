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
}

@Composable
private fun ProjectCard(
    p: ProjectStore.Project, active: Boolean,
    onFiles: () -> Unit, onRun: () -> Unit, onAsk: () -> Unit, onActive: () -> Unit, onExport: () -> Unit, onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable(onClick = onFiles), colors = CardDefaults.cardColors(containerColor = C.Surface)) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    when (p.kind) { "web" -> Icons.Default.Language; "javascript" -> Icons.Default.Code; "shell" -> Icons.Default.Terminal; else -> Icons.Default.Folder },
                    null, tint = C.Orange,
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(p.name, fontWeight = FontWeight.Bold)
                        if (active) Text("  ● active", color = C.Green, fontSize = 12.sp)
                    }
                    Text(
                        "${p.kind} • ${p.files} files • ${sizeText(p.bytes)} • " +
                            SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(p.modified)),
                        style = Mono.copy(color = C.Muted, fontSize = 12.sp),
                    )
                }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text(if (active) "Unset active" else "Set active") }, { menu = false; onActive() }, leadingIcon = { Icon(Icons.Default.Star, null) })
                        DropdownMenuItem({ Text("Export .zip") }, { menu = false; onExport() }, leadingIcon = { Icon(Icons.Default.Archive, null) })
                        DropdownMenuItem({ Text("Delete", color = C.Red) }, { menu = false; onDelete() }, leadingIcon = { Icon(Icons.Default.Delete, null, tint = C.Red) })
                    }
                }
            }
            if (p.description.isNotEmpty()) Text(p.description, color = C.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
            Row {
                TextButton(onClick = onFiles) { Icon(Icons.Default.FolderOpen, null, Modifier.size(18.dp)); Text(" Files") }
                TextButton(onClick = onRun) { Icon(Icons.Default.PlayArrow, null, Modifier.size(18.dp)); Text(" Run") }
                TextButton(onClick = onAsk) { Icon(Icons.Default.AutoAwesome, null, Modifier.size(18.dp)); Text(" Ask Claude") }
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
