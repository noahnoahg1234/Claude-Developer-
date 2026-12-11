package com.claudedev.app

import android.Manifest
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.sp
import com.claudedev.app.ui.*
import java.lang.ref.WeakReference

private data class Dest(val label: String, val icon: ImageVector)

/** Same order as [Tabs]. The first four are in the bottom bar, the rest under "More". */
private val DESTS = listOf(
    Dest("Claude", Icons.Default.AutoAwesome),
    Dest("Projects", Icons.Default.Work),
    Dest("Files", Icons.Default.Folder),
    Dest("Browser", Icons.Default.Language),
    Dest("VMs", Icons.Default.Dns),
    Dest("Mini OS", Icons.Default.Terminal),
    Dest("Dev Tools", Icons.Default.Build),
    Dest("Settings", Icons.Default.Settings),
    Dest("Emulator", Icons.Default.PhoneAndroid),
)
private const val IN_BAR = 4

class MainActivity : ComponentActivity() {
    private val app get() = ClaudeDevApp.instance

    // Android 9 and older need the storage permission to create Documents/Claude Projects.
    private val storagePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        runCatching { app.projects.setup() }
    }

    /** Extras: "tab" (0-8) opens a screen; in debug builds "run" holds chat messages
     *  or slash commands separated by ";;" (never honored in release builds). */
    private fun handle(intent: Intent?) {
        intent ?: return
        val t = intent.getIntExtra("tab", -1)
        if (t in DESTS.indices) app.tab.intValue = t
        if (BuildConfig.DEBUG) intent.getStringExtra("run")?.split(";;")
            ?.map { it.trim() }?.filter { it.isNotEmpty() }
            ?.let { app.startupCommands.addAll(it) }
        // Debug builds: "file" opens a Claude Projects file in the Files screen (used for screenshots).
        if (BuildConfig.DEBUG) intent.getStringExtra("file")?.let { p ->
            runCatching { app.projects.resolve(p) }.getOrNull()?.takeIf { it.exists() }?.let { f ->
                if (f.isDirectory) { app.browseDir.value = f; app.openFile.value = null }
                else { app.browseDir.value = f.parentFile; app.openFile.value = f }
                app.tab.intValue = Tabs.FILES
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onResume() {
        super.onResume()
        app.activity = WeakReference(this)
        app.mcp.resume()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handle(intent)
        if (savedInstanceState == null && app.projects.needsPermission())
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        val settings = app.settings
        setContent {
            ClaudeDevTheme {
                var connected by remember { mutableStateOf(settings.isConnected) }
                var tab by app.tab
                var more by remember { mutableStateOf(false) }
                Surface(Modifier.fillMaxSize(), color = C.Bg) {
                    if (!connected) {
                        Box(Modifier.safeDrawingPadding()) { ConnectScreen { connected = true } }
                    } else {
                        // Back goes to the Claude screen before leaving the app.
                        BackHandler(enabled = tab != Tabs.CLAUDE) { tab = Tabs.CLAUDE }
                        Scaffold(
                            containerColor = C.Bg,
                            bottomBar = {
                                NavigationBar(containerColor = C.Surface) {
                                    DESTS.take(IN_BAR).forEachIndexed { i, d ->
                                        NavigationBarItem(
                                            selected = tab == i, onClick = { tab = i },
                                            icon = { Icon(d.icon, d.label) },
                                            label = { Text(d.label, fontSize = 10.sp) },
                                        )
                                    }
                                    val inMore = tab >= IN_BAR
                                    NavigationBarItem(
                                        selected = inMore, onClick = { more = true },
                                        icon = {
                                            Box {
                                                Icon(if (inMore) DESTS[tab].icon else Icons.Default.MoreHoriz, "More")
                                                DropdownMenu(more, { more = false }) {
                                                    DESTS.drop(IN_BAR).forEachIndexed { j, d ->
                                                        DropdownMenuItem(
                                                            text = { Text(d.label) },
                                                            onClick = { tab = IN_BAR + j; more = false },
                                                            leadingIcon = { Icon(d.icon, null) },
                                                        )
                                                    }
                                                }
                                            }
                                        },
                                        label = { Text(if (inMore) DESTS[tab].label else "More", fontSize = 10.sp) },
                                    )
                                }
                            },
                        ) { pad ->
                            Box(Modifier.padding(pad).consumeWindowInsets(pad).imePadding()) {
                                when (tab) {
                                    Tabs.CLAUDE -> ChatScreen(openTab = { tab = it })
                                    Tabs.PROJECTS -> ProjectsScreen()
                                    Tabs.FILES -> FilesScreen()
                                    Tabs.BROWSER -> BrowserScreen()
                                    Tabs.VMS -> VmScreen()
                                    Tabs.MINIOS -> MiniOsScreen()
                                    Tabs.DEV -> DevToolsScreen()
                                    Tabs.EMULATOR -> EmulatorScreen()
                                    else -> SettingsScreen(onDisconnected = { connected = false })
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
