package com.claudedev.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.claudedev.app.ClaudeDevApp
import com.claudedev.app.emulator.AndroidEmulator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun EmulatorScreen() {
    val app = ClaudeDevApp.instance
    val emu = app.emulator
    val scope = rememberCoroutineScope()
    val device = emu.device.value
    val current = emu.current.value
    var deviceMenu by remember { mutableStateOf(false) }
    var showLogs by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) { if (!emu.booted.value) emu.start(null, null, null, null) }

    Column(Modifier.fillMaxSize().background(C.Bg)) {
        // Controls
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box {
                TextButton(onClick = { deviceMenu = true }) { Icon(Icons.Default.PhoneAndroid, null); Text(" ${device.name} ▾", maxLines = 1) }
                DropdownMenu(deviceMenu, { deviceMenu = false }) {
                    AndroidEmulator.DEVICES.forEach { d ->
                        DropdownMenuItem({ Text("${d.name}  ${d.widthDp}×${d.heightDp} • Android ${d.android}") }, onClick = {
                            deviceMenu = false; scope.launch { emu.start(d.id, null, null, null) }
                        })
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { scope.launch { emu.rotate() } }) { Icon(Icons.Default.ScreenRotation, "Rotate") }
            IconButton(onClick = { scope.launch { emu.start(null, null, null, !emu.offline.value) } }) {
                Icon(if (emu.offline.value) Icons.Default.AirplanemodeActive else Icons.Default.Wifi, "Network", tint = if (emu.offline.value) C.Orange else C.Text)
            }
            IconButton(onClick = { scope.launch { emu.start(null, null, if (emu.fontScale.value >= 1.3f) 1f else emu.fontScale.value + 0.15f, null) } }) {
                Icon(Icons.Default.FormatSize, "Font scale")
            }
            IconButton(onClick = { showLogs = !showLogs }) { Icon(Icons.Default.Notes, "Logs", tint = if (showLogs) C.Orange else C.Text) }
        }

        // The device
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
            val (sw, sh) = emu.screenDp()
            val (vw, vh) = emu.viewportDp()
            val frame = 10
            val scale = minOf(maxWidth.value / (sw + frame * 2), maxHeight.value / (sh + frame * 2), 1f)
            Box(Modifier.size(((sw + frame * 2) * scale).dp, ((sh + frame * 2) * scale).dp)) {
                Box(
                    Modifier.wrapContentSize(Alignment.TopStart, unbounded = true)
                        .requiredSize((sw + frame * 2).dp, (sh + frame * 2).dp)
                        .graphicsLayer { scaleX = scale; scaleY = scale; transformOrigin = TransformOrigin(0f, 0f) }
                        .background(Color(0xFF0B0B0B), RoundedCornerShape(28.dp))
                        .border(2.dp, Color(0xFF3A3936), RoundedCornerShape(28.dp))
                        .padding(frame.dp),
                ) {
                    Column(Modifier.requiredSize(sw.dp, sh.dp).clip(RoundedCornerShape(18.dp)).background(Color(0xFF2B2A27))) {
                        StatusBar(emu)
                        Box(Modifier.requiredSize(vw.dp, vh.dp)) {
                            if (current != null) {
                                AndroidView(
                                    factory = { emu.detach(); emu.webView },
                                    modifier = Modifier.requiredSize(vw.dp, vh.dp),
                                )
                            } else Launcher(emu) { a -> scope.launch { emu.open(a.id) } }
                            emu.banners.lastOrNull()?.let { b ->
                                Text(b, color = Color.White, fontSize = 13.sp, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp)
                                    .background(Color(0xE6333333), RoundedCornerShape(18.dp)).padding(horizontal = 14.dp, vertical = 8.dp))
                            }
                        }
                        NavBar(onBack = { scope.launch { emu.back() } }, onHome = { scope.launch { emu.home() } },
                            onRecents = { scope.launch { if (current != null) emu.open(current.id) } })
                    }
                }
            }
        }

        if (showLogs) {
            val list = rememberLazyListState()
            LaunchedEffect(emu.logs.size) { if (emu.logs.isNotEmpty()) list.scrollToItem(emu.logs.size - 1) }
            Text("Logcat", color = C.Muted, fontSize = 11.sp, modifier = Modifier.padding(start = 10.dp))
            LazyColumn(Modifier.fillMaxWidth().height(110.dp).padding(horizontal = 10.dp), state = list) {
                items(emu.logs) { line ->
                    Text(line, style = Mono.copy(fontSize = 11.sp, color = when {
                        "[error]" in line -> C.Red
                        "[warning]" in line -> C.Orange
                        "[Android." in line -> C.Green
                        else -> C.Muted
                    }))
                }
            }
        }
    }
}

@Composable
private fun StatusBar(emu: AndroidEmulator) {
    var time by remember { mutableStateOf(SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(20_000); time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date()) } }
    Row(Modifier.fillMaxWidth().height(AndroidEmulator.STATUS_DP.dp).background(Color.Black).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(time, color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f))
        Text("${if (emu.offline.value) "✈" else "▾"}  Android ${emu.device.value.android}  ▮ 87%", color = Color.White, fontSize = 11.sp)
    }
}

@Composable
private fun NavBar(onBack: () -> Unit, onHome: () -> Unit, onRecents: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(AndroidEmulator.NAV_DP.dp).background(Color.Black), horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBackIosNew, "Back", tint = Color.White) }
        IconButton(onClick = onHome) { Icon(Icons.Default.Circle, "Home", tint = Color.White) }
        IconButton(onClick = onRecents) { Icon(Icons.Default.CropSquare, "Reload app", tint = Color.White) }
    }
}

@Composable
private fun Launcher(emu: AndroidEmulator, onOpen: (com.claudedev.app.emulator.EmuApp) -> Unit) {
    val version = ClaudeDevApp.instance.projects.version.intValue
    val apps by produceState(emptyList<com.claudedev.app.emulator.EmuApp>(), version) {
        value = withContext(Dispatchers.IO) { runCatching { emu.apps() }.getOrDefault(emptyList()) }
    }
    val cols = if (emu.screenDp().first >= 600) 6 else 4
    if (apps.isEmpty()) Text("No apps yet.\nWeb projects, Mini OS apps and OS Creator systems show up here.",
        color = Color.LightGray, textAlign = TextAlign.Center, modifier = Modifier.fillMaxSize().padding(24.dp))
    LazyVerticalGrid(GridCells.Fixed(cols), Modifier.fillMaxSize().padding(8.dp)) {
        items(apps) { a ->
            Column(Modifier.clickable { onOpen(a) }.padding(vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(52.dp).background(Color(0xFF3A3936), RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
                    Text(a.icon, fontSize = 26.sp)
                }
                Text(a.title, color = Color.White, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp, start = 2.dp, end = 2.dp))
            }
        }
    }
}
