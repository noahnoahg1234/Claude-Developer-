package com.claudedev.app.ui

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.claudedev.app.ClaudeDevApp
import com.claudedev.app.OpenApp
import com.claudedev.app.Tabs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val IMAGE_EXT = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp")
private val RUNNABLE = setOf("html", "htm", "js", "sh")
private const val MAX_EDIT_BYTES = 2_000_000L

private data class Root(val label: String, val dir: File)

private fun roots(app: ClaudeDevApp) = listOf(
    Root("Claude Projects", app.projects.root),
    Root("Mini OS", File(app.filesDir, "minios")),
)

/** How a file is named to Claude: a Claude Projects path, or a Mini OS path. */
internal fun claudePath(app: ClaudeDevApp, f: File): String {
    val p = app.projects.root.canonicalFile
    val mini = File(app.filesDir, "minios").canonicalFile
    val c = f.canonicalFile
    return when {
        c.path.startsWith(p.path) -> c.relativeTo(p).path.ifEmpty { "Claude Projects" }
        c.path.startsWith(mini.path) -> "Mini OS /" + c.relativeTo(mini).path
        else -> c.path
    }
}

internal fun sizeText(b: Long) = when {
    b < 1024 -> "$b B"
    b < 1_048_576 -> "${b / 1024} KB"
    else -> "%.1f MB".format(b / 1_048_576.0)
}

/** Runs a file for the user: web pages open in the Mini OS window, scripts return their output. */
internal suspend fun runForUser(app: ClaudeDevApp, file: File): String? {
    // A script that sits next to index.html belongs to a web page: run the page.
    val f = file.parentFile?.let { File(it, "index.html") }?.takeIf { file.extension.lowercase() == "js" && it.exists() } ?: file
    return runFile(app, f)
}

private suspend fun runFile(app: ClaudeDevApp, f: File): String? = when (f.extension.lowercase()) {
    "html", "htm" -> {
        app.openApp.value = OpenApp(f, f.parentFile?.name ?: f.name)
        app.tab.intValue = Tabs.MINIOS
        null
    }
    else -> runCatching { app.tools.runFile(f) }.getOrElse { "Error: ${it.message}" }
}

@Composable
fun FilesScreen() {
    val app = ClaudeDevApp.instance
    val rootsList = roots(app)
    val dir = app.browseDir.value?.takeIf { it.isDirectory } ?: app.projects.root
    val open = app.openFile.value
    val root = rootsList.firstOrNull { dir.canonicalPath.startsWith(it.dir.canonicalPath) } ?: rootsList[0]
    var refresh by remember { mutableIntStateOf(0) }
    val version = app.projects.version.intValue
    var newKind by remember { mutableStateOf<String?>(null) }   // "file" or "folder"
    var renaming by remember { mutableStateOf<File?>(null) }
    var deleting by remember { mutableStateOf<File?>(null) }
    var output by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    if (open != null) {
        FileEditor(app, open, onClose = { app.openFile.value = null; refresh++ }, onOutput = { output = it })
        output?.let { OutputDialog(it) { output = null } }
        return
    }

    BackHandler(enabled = dir.canonicalPath != root.dir.canonicalPath) { app.browseDir.value = dir.parentFile }

    val entries by produceState(emptyList<File>(), dir, refresh, version) {
        value = withContext(Dispatchers.IO) {
            (dir.listFiles() ?: emptyArray()).filter { !it.name.startsWith(".") }
                .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
        }
    }

    Column(Modifier.fillMaxSize().background(C.Bg)) {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp)) {
            rootsList.forEach { r ->
                FilterChip(selected = r == root, onClick = { app.browseDir.value = r.dir.apply { mkdirs() } },
                    label = { Text(r.label) }, modifier = Modifier.padding(end = 4.dp))
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { app.browseDir.value = dir.parentFile }, enabled = dir.canonicalPath != root.dir.canonicalPath) {
                Icon(Icons.Default.ArrowUpward, "Up")
            }
            Text(
                root.label + "/" + dir.canonicalFile.relativeTo(root.dir.canonicalFile).path,
                style = Mono.copy(color = C.Muted), maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { newKind = "file" }) { Icon(Icons.Default.Add, "New file") }
            IconButton(onClick = { newKind = "folder" }) { Icon(Icons.Default.CreateNewFolder, "New folder") }
        }
        if (error.isNotEmpty()) Text(error, color = C.Red, modifier = Modifier.padding(horizontal = 12.dp))
        if (entries.isEmpty()) Text("Empty folder", color = C.Muted, modifier = Modifier.padding(16.dp))
        LazyColumn(Modifier.weight(1f)) {
            items(entries, key = { it.path }) { f ->
                FileRow(f,
                    onClick = { if (f.isDirectory) app.browseDir.value = f else app.openFile.value = f },
                    onRun = if (f.isFile && f.extension.lowercase() in RUNNABLE) ({ scope.launch { output = runForUser(app, f) } }) else null,
                    onAsk = { app.chatDraft.value = "Look at ${claudePath(app, f)} and "; app.tab.intValue = Tabs.CLAUDE },
                    onRename = { renaming = f },
                    onDelete = { deleting = f },
                )
            }
        }
    }

    newKind?.let { kind ->
        NameDialog(if (kind == "file") "New file" else "New folder", "") { name ->
            newKind = null
            if (name != null) {
                error = runCatching {
                    val f = safeChild(dir, name)
                    require(!f.exists()) { "$name already exists" }
                    if (kind == "file") { f.parentFile?.mkdirs(); f.createNewFile(); app.openFile.value = f } else f.mkdirs()
                    app.projects.changed(); ""
                }.getOrElse { it.message ?: "Failed" }
            }
        }
    }
    renaming?.let { f ->
        NameDialog("Rename", f.name) { name ->
            renaming = null
            if (name != null && name != f.name) error = runCatching {
                val to = safeChild(f.parentFile!!, name)
                require(!to.exists()) { "$name already exists" }
                require(f.renameTo(to)) { "Rename failed" }
                app.projects.changed(); ""
            }.getOrElse { it.message ?: "Failed" }
        }
    }
    deleting?.let { f ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete ${f.name}?") },
            text = { Text(if (f.isDirectory) "This folder and everything in it will be deleted." else "This file will be deleted.") },
            confirmButton = { TextButton(onClick = { f.deleteRecursively(); deleting = null; app.projects.changed() }) { Text("Delete", color = C.Red) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
    output?.let { OutputDialog(it) { output = null } }
}

/** A file name typed by the user, kept inside [dir]. */
private fun safeChild(dir: File, name: String): File {
    val n = name.trim()
    require(n.isNotEmpty() && n != "." && n != ".." && !n.contains('/') && !n.contains('\\')) { "Invalid name" }
    return File(dir, n)
}

@Composable
private fun FileRow(f: File, onClick: () -> Unit, onRun: (() -> Unit)?, onAsk: () -> Unit, onRename: () -> Unit, onDelete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            when {
                f.isDirectory -> Icons.Default.Folder
                f.extension.lowercase() in IMAGE_EXT -> Icons.Default.Image
                f.extension.lowercase() in setOf("html", "htm", "css", "js", "sh", "kt", "py", "json", "md") -> Icons.Default.Code
                else -> Icons.Default.Description
            },
            null, tint = if (f.isDirectory) C.Orange else C.Muted,
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                (if (f.isDirectory) "${f.list()?.size ?: 0} items" else sizeText(f.length())) + " • " +
                    SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date(f.lastModified())),
                color = C.Muted, fontSize = 12.sp,
            )
        }
        if (onRun != null) IconButton(onClick = onRun) { Icon(Icons.Default.PlayArrow, "Run", tint = C.Green) }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More") }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text("Ask Claude") }, { menu = false; onAsk() }, leadingIcon = { Icon(Icons.Default.AutoAwesome, null) })
                DropdownMenuItem({ Text("Rename") }, { menu = false; onRename() }, leadingIcon = { Icon(Icons.Default.Edit, null) })
                DropdownMenuItem({ Text("Delete", color = C.Red) }, { menu = false; onDelete() }, leadingIcon = { Icon(Icons.Default.Delete, null, tint = C.Red) })
            }
        }
    }
}

@Composable
private fun FileEditor(app: ClaudeDevApp, f: File, onClose: () -> Unit, onOutput: (String) -> Unit) {
    val ext = f.extension.lowercase()
    val scope = rememberCoroutineScope()
    var text by remember(f) { mutableStateOf<String?>(null) }
    var saved by remember(f) { mutableStateOf("") }
    var note by remember(f) { mutableStateOf("") }
    val image = remember(f) { if (ext in IMAGE_EXT) runCatching { BitmapFactory.decodeFile(f.path)?.asImageBitmap() }.getOrNull() else null }
    LaunchedEffect(f) {
        if (ext !in IMAGE_EXT) withContext(Dispatchers.IO) {
            val t = when {
                !f.exists() -> ""
                f.length() > MAX_EDIT_BYTES -> null
                else -> runCatching { f.readText() }.getOrNull()?.takeIf { s -> s.take(4000).none { it == '\u0000' } }
            }
            text = t ?: ""; saved = text ?: ""
            if (t == null) note = "Binary or very large file (${sizeText(f.length())}); not shown."
        }
    }
    val dirty = text != null && text != saved && note.isEmpty()
    fun save() {
        val t = text ?: return
        scope.launch {
            note = withContext(Dispatchers.IO) { runCatching { f.writeText(t); saved = t; app.projects.changed(); "" }.getOrElse { "Save failed: ${it.message}" } }
        }
    }
    var confirmClose by remember { mutableStateOf(false) }
    val close: () -> Unit = { if (dirty) { confirmClose = true } else { onClose() } }
    BackHandler { close() }

    Column(Modifier.fillMaxSize().background(C.Bg)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Column(Modifier.weight(1f)) {
                Text((if (dirty) "● " else "") + f.name, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(claudePath(app, f), style = Mono.copy(color = C.Muted, fontSize = 11.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (ext in RUNNABLE) IconButton(onClick = { save(); scope.launch { runForUser(app, f)?.let(onOutput) } }) {
                Icon(Icons.Default.PlayArrow, "Run", tint = C.Green)
            }
            IconButton(onClick = { app.chatDraft.value = "Look at ${claudePath(app, f)} and "; app.tab.intValue = Tabs.CLAUDE }) {
                Icon(Icons.Default.AutoAwesome, "Ask Claude", tint = C.Orange)
            }
            IconButton(onClick = { save() }, enabled = dirty) { Icon(Icons.Default.Save, "Save") }
        }
        if (note.isNotEmpty()) Text(note, color = C.Muted, modifier = Modifier.padding(12.dp))
        when {
            image != null -> Image(image, f.name, Modifier.fillMaxSize().padding(8.dp), contentScale = ContentScale.Fit)
            text == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            note.isEmpty() -> {
                val lines = text!!.count { it == '\n' } + 1
                Row(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).background(C.Surface)) {
                    Text((1..lines).joinToString("\n"), style = Mono.copy(color = C.Muted), modifier = Modifier.padding(start = 6.dp, end = 8.dp, top = 8.dp))
                    BasicTextField(
                        text!!, { text = it }, Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(top = 8.dp, end = 8.dp),
                        textStyle = Mono, cursorBrush = SolidColor(C.Orange),
                    )
                }
                Text("$lines lines • ${sizeText(text!!.length.toLong())}${if (dirty) " • unsaved" else ""}",
                    color = C.Muted, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp))
            }
        }
    }
    if (confirmClose) AlertDialog(
        onDismissRequest = { confirmClose = false },
        title = { Text("Save changes to ${f.name}?") },
        confirmButton = { TextButton(onClick = { confirmClose = false; save(); onClose() }) { Text("Save") } },
        dismissButton = {
            Row {
                TextButton(onClick = { confirmClose = false; onClose() }) { Text("Discard", color = C.Red) }
                TextButton(onClick = { confirmClose = false }) { Text("Cancel") }
            }
        },
    )
}

@Composable
internal fun NameDialog(title: String, initial: String, onDone: (String?) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = { onDone(null) },
        title = { Text(title) },
        text = { OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Name") }) },
        confirmButton = { TextButton(onClick = { onDone(name.trim()) }, enabled = name.isNotBlank()) { Text("OK") } },
        dismissButton = { TextButton(onClick = { onDone(null) }) { Text("Cancel") } },
    )
}

@Composable
internal fun OutputDialog(text: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Output") },
        text = {
            SelectionContainer {
                Text(text.ifEmpty { "(no output)" }, style = Mono,
                    modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())
                        .background(C.Bg, RoundedCornerShape(6.dp)).padding(8.dp))
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
