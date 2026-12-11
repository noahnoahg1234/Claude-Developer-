package com.claudedev.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.claudedev.app.ClaudeDevApp
import com.claudedev.app.Tabs
import com.claudedev.app.projects.CodeTools
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val TOK_STYLE = mapOf(
    Tok.KEYWORD to SpanStyle(color = Color(0xFFC792EA), fontWeight = FontWeight.SemiBold),
    Tok.STRING to SpanStyle(color = Color(0xFFA5D6A7)),
    Tok.COMMENT to SpanStyle(color = Color(0xFF7A786F), fontStyle = FontStyle.Italic),
    Tok.NUMBER to SpanStyle(color = Color(0xFFF7B267)),
    Tok.TAG to SpanStyle(color = Color(0xFF7AA2F7)),
    Tok.ATTR to SpanStyle(color = Color(0xFFE0AF68)),
    Tok.FUNC to SpanStyle(color = Color(0xFF7DCFFF)),
    Tok.TYPE to SpanStyle(color = Color(0xFFD97757)),
    Tok.PROP to SpanStyle(color = Color(0xFF89DDFF)),
)
private val MATCH = SpanStyle(background = Color(0x55E0AF68))
private val CURRENT_MATCH = SpanStyle(background = Color(0xAAD97757))

/** Colours code and marks find matches; the text itself is unchanged. */
private class CodeTransformation(private val name: String, private val query: String, private val current: Int) : VisualTransformation {
    private var lastText: String? = null
    private var last: AnnotatedString = AnnotatedString("")

    override fun filter(text: AnnotatedString): TransformedText {
        if (text.text != lastText) { last = build(text.text); lastText = text.text }
        return TransformedText(last, OffsetMapping.Identity)
    }

    private fun build(t: String) = buildAnnotatedString {
        append(t)
        Syntax.spans(name, t).forEach { s -> TOK_STYLE[s.tok]?.let { addStyle(it, s.start, s.end) } }
        findAll(t, query).forEachIndexed { i, r -> addStyle(if (i == current) CURRENT_MATCH else MATCH, r.first, r.last + 1) }
    }

    override fun equals(other: Any?) = other is CodeTransformation && other.name == name && other.query == query && other.current == current
    override fun hashCode() = (name.hashCode() * 31 + query.hashCode()) * 31 + current
}

private fun findAll(text: String, q: String): List<IntRange> {
    if (q.isEmpty()) return emptyList()
    val out = ArrayList<IntRange>()
    var i = text.indexOf(q, ignoreCase = true)
    while (i >= 0 && out.size < 5000) { out += i until i + q.length; i = text.indexOf(q, i + q.length, ignoreCase = true) }
    return out
}

/** Undo/redo with typing grouped into bursts. */
private class EditHistory {
    val undo = ArrayDeque<TextFieldValue>()
    val redo = ArrayDeque<TextFieldValue>()
    private var lastAt = 0L

    fun record(before: TextFieldValue, after: TextFieldValue) {
        val now = System.currentTimeMillis()
        val small = kotlin.math.abs(after.text.length - before.text.length) <= 1 && !after.text.endsWith("\n")
        if (!small || now - lastAt > 800 || undo.isEmpty()) { undo.addLast(before); if (undo.size > 300) undo.removeFirst() }
        redo.clear(); lastAt = now
    }
}

private val SYMBOLS = listOf("⇥", "{", "}", "(", ")", "[", "]", "<", ">", "=", ";", ":", "\"", "'", "/", "+", "-", "*", "!", "&", "|", ".", ",", "$", "#", "_", "←", "→")
private val OPENERS = setOf('{', '(', '[', ':')

/**
 * Code view and code editor: syntax colours, line numbers, view/edit modes, undo/redo,
 * find & replace, go to line, outline, syntax check, saved versions with diffs, and a
 * row of code symbols above the keyboard.
 */
@Composable
fun CodeEditor(app: ClaudeDevApp, file: File, initial: String, onClose: () -> Unit, onOutput: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var value by remember(file) { mutableStateOf(TextFieldValue(initial)) }
    var saved by remember(file) { mutableStateOf(initial) }
    var editing by remember(file) { mutableStateOf(initial.isEmpty()) }
    val hist = remember(file) { EditHistory() }
    var fontSize by remember { mutableFloatStateOf(13f) }
    var wrap by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var findOpen by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var replacement by remember { mutableStateOf("") }
    var matchIdx by remember { mutableIntStateOf(0) }
    var gotoOpen by remember { mutableStateOf(false) }
    var outline by remember { mutableStateOf<List<Pair<Int, String>>?>(null) }
    var versionsOpen by remember { mutableStateOf(false) }
    var confirmClose by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }

    val dirty = value.text != saved
    val vScroll = rememberScrollState()
    val hScroll = rememberScrollState()
    val density = LocalDensity.current
    val style = Mono.copy(fontSize = fontSize.sp, lineHeight = (fontSize * 1.45f).sp)
    val lineHeightPx = with(density) { (fontSize * 1.45f).sp.toPx() }
    val padPx = with(density) { 8.dp.toPx() }
    val matches = remember(value.text, query) { findAll(value.text, query) }
    val runnable = file.extension.lowercase() in setOf("html", "htm", "js", "sh")

    fun lineOf(offset: Int) = value.text.substring(0, offset.coerceIn(0, value.text.length)).count { it == '\n' } + 1

    fun jumpTo(offset: Int, end: Int = offset) {
        value = value.copy(selection = TextRange(offset, end))
        val y = ((lineOf(offset) - 1) * lineHeightPx + padPx - vScroll.viewportSize / 3f).toInt().coerceAtLeast(0)
        scope.launch { vScroll.animateScrollTo(y) }
    }

    fun jumpToLine(n: Int) {
        val lines = value.text.split('\n')
        val line = n.coerceIn(1, lines.size)
        jumpTo(lines.take(line - 1).sumOf { it.length + 1 })
    }

    fun change(new: TextFieldValue) {
        if (new.text == value.text) { value = new; return }
        var v = new
        // Auto-indent: a new line keeps the indent of the line above, one level deeper after { ( [ :
        val p = v.selection.start
        if (v.selection.collapsed && v.text.length == value.text.length + 1 && p > 0 && v.text[p - 1] == '\n') {
            val prevStart = v.text.lastIndexOf('\n', p - 2) + 1
            val prev = v.text.substring(prevStart, p - 1)
            var indent = prev.takeWhile { it == ' ' || it == '\t' }
            if (prev.trimEnd().lastOrNull() in OPENERS) indent += "  "
            if (indent.isNotEmpty()) v = TextFieldValue(v.text.substring(0, p) + indent + v.text.substring(p), TextRange(p + indent.length))
        }
        hist.record(value, v)
        value = v
    }

    fun insert(s: String) {
        val sel = value.selection
        when (s) {
            "←" -> { value = value.copy(selection = TextRange((sel.min - 1).coerceAtLeast(0))); return }
            "→" -> { value = value.copy(selection = TextRange((sel.max + 1).coerceAtMost(value.text.length))); return }
        }
        val text = if (s == "⇥") "  " else s
        change(TextFieldValue(value.text.replaceRange(sel.min, sel.max, text), TextRange(sel.min + text.length)))
    }

    fun undo() { hist.undo.removeLastOrNull()?.let { hist.redo.addLast(value); value = it } }
    fun redo() { hist.redo.removeLastOrNull()?.let { hist.undo.addLast(value); value = it } }

    fun save(then: () -> Unit = {}) {
        val t = value.text
        scope.launch {
            note = withContext(Dispatchers.IO) {
                runCatching { app.projects.history.backup(file); file.writeText(t); saved = t; app.projects.changed(); "" }
                    .getOrElse { "Save failed: ${it.message}" }
            }
            if (note.isEmpty()) then()
        }
    }

    // Opened by Claude (show_user with a line), or a version restored.
    val openLine = app.openLine.value
    LaunchedEffect(openLine) { if (openLine != null) { kotlinx.coroutines.delay(150); jumpToLine(openLine); app.openLine.value = null } }

    val close: () -> Unit = { if (dirty) { confirmClose = true } else { onClose() } }
    BackHandler { if (findOpen) findOpen = false else close() }

    Column(Modifier.fillMaxSize().background(C.Bg)) {
        // Top bar
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Column(Modifier.weight(1f)) {
                Text((if (dirty) "● " else "") + file.name, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(claudePath(app, file), style = Mono.copy(color = C.Muted, fontSize = 11.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (editing) {
                IconButton(onClick = { undo() }, enabled = hist.undo.isNotEmpty()) { Icon(Icons.AutoMirrored.Filled.Undo, "Undo") }
                IconButton(onClick = { redo() }, enabled = hist.redo.isNotEmpty()) { Icon(Icons.AutoMirrored.Filled.Redo, "Redo") }
                IconButton(onClick = { save() }, enabled = dirty) { Icon(Icons.Default.Save, "Save") }
            } else {
                IconButton(onClick = { editing = true }) { Icon(Icons.Default.Edit, "Edit") }
                if (runnable) IconButton(onClick = { scope.launch { runForUser(app, file)?.let(onOutput) } }) {
                    Icon(Icons.Default.PlayArrow, "Run", tint = C.Green)
                }
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More") }
                DropdownMenu(menu, { menu = false }) {
                    val entries = buildList<Triple<String, androidx.compose.ui.graphics.vector.ImageVector, () -> Unit>> {
                        if (editing) add(Triple("View mode", Icons.Default.Visibility) { editing = false })
                        if (editing && runnable) add(Triple("Save and run", Icons.Default.PlayArrow) { save { scope.launch { runForUser(app, file)?.let(onOutput) } } })
                        add(Triple("Find and replace", Icons.Default.Search) { findOpen = true })
                        add(Triple("Go to line", Icons.Default.FormatListNumbered) { gotoOpen = true })
                        add(Triple("Outline", Icons.Default.AccountTree) {
                            outline = CodeTools.outline(file.name, value.text).lines().mapNotNull { l ->
                                l.substringBefore(':').toIntOrNull()?.let { it to l.substringAfter(": ") }
                            }
                        })
                        add(Triple("Check syntax", Icons.Default.CheckCircle) { scope.launch { onOutput(app.tools.checkCode(file.name, value.text)) } })
                        add(Triple("Versions", Icons.Default.History) { versionsOpen = true })
                        add(Triple(if (wrap) "Don't wrap lines" else "Wrap lines", Icons.Default.Notes) { wrap = !wrap })
                        add(Triple("Bigger text", Icons.Default.ZoomIn) { fontSize = (fontSize + 1).coerceAtMost(24f) })
                        add(Triple("Smaller text", Icons.Default.ZoomOut) { fontSize = (fontSize - 1).coerceAtLeast(8f) })
                        add(Triple("Copy all", Icons.Default.ContentCopy) { clipboard.setText(AnnotatedString(value.text)) })
                        add(Triple("Ask Claude", Icons.Default.AutoAwesome) {
                            val sel = value.selection
                            app.chatDraft.value = if (sel.collapsed) "Look at ${claudePath(app, file)} and "
                                else "In ${claudePath(app, file)}, lines ${lineOf(sel.min)}-${lineOf(sel.max)}: "
                            app.tab.intValue = Tabs.CLAUDE
                        })
                    }
                    entries.forEach { (label, icon, action) ->
                        DropdownMenuItem({ Text(label) }, { menu = false; action() }, leadingIcon = { Icon(icon, null) })
                    }
                }
            }
        }

        if (findOpen) {
            Column(Modifier.fillMaxWidth().background(C.Surface).padding(horizontal = 8.dp, vertical = 4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SmallField(query, { query = it; matchIdx = 0; findAll(value.text, it).firstOrNull()?.let { r -> jumpTo(r.first, r.last + 1) } },
                        "Find", Modifier.weight(1f))
                    Text(if (matches.isEmpty()) "0/0" else "${matchIdx + 1}/${matches.size}", style = Mono.copy(color = C.Muted), modifier = Modifier.padding(horizontal = 6.dp))
                    IconButton(onClick = {
                        if (matches.isNotEmpty()) { matchIdx = (matchIdx - 1 + matches.size) % matches.size; matches[matchIdx].let { jumpTo(it.first, it.last + 1) } }
                    }) { Icon(Icons.Default.KeyboardArrowUp, "Previous") }
                    IconButton(onClick = {
                        if (matches.isNotEmpty()) { matchIdx = (matchIdx + 1) % matches.size; matches[matchIdx].let { jumpTo(it.first, it.last + 1) } }
                    }) { Icon(Icons.Default.KeyboardArrowDown, "Next") }
                    IconButton(onClick = { findOpen = false; query = "" }) { Icon(Icons.Default.Close, "Close find") }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SmallField(replacement, { replacement = it }, "Replace with", Modifier.weight(1f))
                    TextButton(onClick = {
                        matches.getOrNull(matchIdx)?.let { r ->
                            change(TextFieldValue(value.text.replaceRange(r.first, r.last + 1, replacement), TextRange(r.first + replacement.length)))
                            editing = true
                        }
                    }, enabled = matches.isNotEmpty()) { Text("Replace") }
                    TextButton(onClick = {
                        val n = matches.size
                        change(TextFieldValue(value.text.replace(query, replacement, ignoreCase = true)))
                        editing = true; note = "Replaced $n"
                    }, enabled = matches.isNotEmpty()) { Text("All") }
                }
            }
        }
        if (note.isNotEmpty()) Text(note, color = C.Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp))

        // Code
        val transformation = remember(file.name, query, matchIdx) { CodeTransformation(file.name, query, matchIdx) }
        Row(Modifier.weight(1f).fillMaxWidth().background(C.Surface).verticalScroll(vScroll)) {
            if (!wrap) {
                val lines = value.text.count { it == '\n' } + 1
                Text((1..lines).joinToString("\n"), style = style.copy(color = C.Muted),
                    modifier = Modifier.background(C.Surface2).padding(start = 6.dp, end = 6.dp, top = 8.dp, bottom = 8.dp))
            }
            BasicTextField(
                value, { change(it) },
                (if (wrap) Modifier.weight(1f) else Modifier.weight(1f).horizontalScroll(hScroll)).padding(8.dp),
                readOnly = !editing, textStyle = style, cursorBrush = SolidColor(C.Orange),
                visualTransformation = transformation,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii),
            )
        }

        if (editing) {
            Row(Modifier.fillMaxWidth().background(C.Surface2).horizontalScroll(rememberScrollState()).padding(2.dp)) {
                SYMBOLS.forEach { s ->
                    Text(s, style = Mono.copy(fontSize = 16.sp), modifier = Modifier.padding(2.dp)
                        .background(C.Surface, RoundedCornerShape(6.dp)).clickable { insert(s) }.padding(horizontal = 12.dp, vertical = 8.dp))
                }
            }
        }
        val line = lineOf(value.selection.start)
        val col = value.selection.start - (value.text.lastIndexOf('\n', value.selection.start - 1) + 1) + 1
        Text(
            "Ln $line, Col $col • ${value.text.count { it == '\n' } + 1} lines • ${file.extension.ifEmpty { "text" }}" +
                (if (editing) " • editing" else " • view") + (if (dirty) " • unsaved" else ""),
            color = C.Muted, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
        )
    }

    if (gotoOpen) {
        var n by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { gotoOpen = false },
            title = { Text("Go to line") },
            text = { OutlinedTextField(n, { n = it.filter(Char::isDigit) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)) },
            confirmButton = { TextButton(onClick = { gotoOpen = false; n.toIntOrNull()?.let { jumpToLine(it) } }) { Text("Go") } },
            dismissButton = { TextButton(onClick = { gotoOpen = false }) { Text("Cancel") } },
        )
    }
    outline?.let { items ->
        AlertDialog(
            onDismissRequest = { outline = null },
            title = { Text("Outline") },
            text = {
                if (items.isEmpty()) Text("Nothing found for this file type.", color = C.Muted)
                else LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(items) { (ln, label) ->
                        Text("$ln  $label", style = Mono, modifier = Modifier.fillMaxWidth().clickable { outline = null; jumpToLine(ln) }.padding(vertical = 6.dp))
                    }
                }
            },
            confirmButton = { TextButton(onClick = { outline = null }) { Text("Close") } },
        )
    }
    if (versionsOpen) VersionsDialog(app, file, value.text, onDismiss = { versionsOpen = false }, onRestore = { text ->
        versionsOpen = false
        change(TextFieldValue(text)); saved = text; note = "Restored an older version"
    })
    if (confirmClose) AlertDialog(
        onDismissRequest = { confirmClose = false },
        title = { Text("Save changes to ${file.name}?") },
        confirmButton = { TextButton(onClick = { confirmClose = false; save { onClose() } }) { Text("Save") } },
        dismissButton = {
            Row {
                TextButton(onClick = { confirmClose = false; onClose() }) { Text("Discard", color = C.Red) }
                TextButton(onClick = { confirmClose = false }) { Text("Cancel") }
            }
        },
    )
}

@Composable
private fun SmallField(v: String, onChange: (String) -> Unit, hint: String, modifier: Modifier) {
    Box(modifier.background(C.Bg, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 8.dp)) {
        if (v.isEmpty()) Text(hint, style = Mono.copy(color = C.Muted))
        BasicTextField(v, onChange, Modifier.fillMaxWidth(), singleLine = true, textStyle = Mono, cursorBrush = SolidColor(C.Orange))
    }
}

/** Saved versions of a file; pick one to see what changed and restore it. */
@Composable
private fun VersionsDialog(app: ClaudeDevApp, file: File, current: String, onDismiss: () -> Unit, onRestore: (String) -> Unit) {
    val versions = remember(file) { app.projects.history.versions(file) }
    var picked by remember { mutableStateOf<File?>(null) }
    val p = picked
    if (p == null) AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Versions of ${file.name}") },
        text = {
            if (versions.isEmpty()) Text("No saved versions yet. A version is kept every time you save or Claude changes this file.", color = C.Muted)
            else LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(versions) { v ->
                    Row(Modifier.fillMaxWidth().clickable { picked = v }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.History, null, tint = C.Muted)
                        Spacer(Modifier.width(8.dp))
                        Text(app.projects.history.label(v), Modifier.weight(1f))
                        Text(sizeText(v.length()), color = C.Muted, fontSize = 12.sp)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    ) else {
        val old = remember(p) { runCatching { p.readText() }.getOrDefault("") }
        DiffDialog("Changes since ${app.projects.history.label(p)}", old, current,
            onDismiss = { picked = null },
            confirm = { TextButton(onClick = { onRestore(old) }) { Text("Restore this version") } })
    }
}

/** Shows a line diff: removed lines in red, added lines in green. */
@Composable
fun DiffDialog(title: String, old: String, new: String, onDismiss: () -> Unit, confirm: @Composable () -> Unit = {}) {
    val lines = remember(old, new) { CodeTools.diff(old, new) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontSize = 16.sp) },
        text = { DiffView(lines, Modifier.heightIn(max = 460.dp)) },
        confirmButton = { Row { confirm(); TextButton(onClick = onDismiss) { Text("Back") } } },
    )
}

@Composable
fun DiffView(lines: List<CodeTools.Line>, modifier: Modifier = Modifier) {
    val changed = lines.indices.filter { lines[it].op != CodeTools.Op.SAME }
    if (changed.isEmpty()) { Text("No differences.", color = C.Muted); return }
    // Show changed lines with 2 lines of context.
    val keep = changed.flatMap { (it - 2)..(it + 2) }.filter { it in lines.indices }.toSortedSet().toList()
    LazyColumn(modifier.background(C.Bg, RoundedCornerShape(6.dp))) {
        items(keep.size) { k ->
            val i = keep[k]; val l = lines[i]
            if (k > 0 && keep[k - 1] != i - 1) Text("⋯", style = Mono.copy(color = C.Muted), modifier = Modifier.padding(start = 6.dp))
            val (bg, sign) = when (l.op) {
                CodeTools.Op.ADD -> Color(0x3332A852) to "+"
                CodeTools.Op.DEL -> Color(0x33E5675C) to "-"
                CodeTools.Op.SAME -> Color.Transparent to " "
            }
            Text("%4s %s %s".format(if (l.newNo > 0) l.newNo else l.oldNo, sign, l.text), style = Mono.copy(fontSize = 12.sp),
                maxLines = 1, softWrap = false, modifier = Modifier.fillMaxWidth().background(bg).padding(horizontal = 4.dp))
        }
    }
}
