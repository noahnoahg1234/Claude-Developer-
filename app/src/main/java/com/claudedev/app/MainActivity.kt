package com.claudedev.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.sp
import com.claudedev.app.ui.*

private data class Dest(val label: String, val icon: ImageVector)

private val DESTS = listOf(
    Dest("Claude", Icons.Default.AutoAwesome),
    Dest("Browser", Icons.Default.Language),
    Dest("VMs", Icons.Default.Dns),
    Dest("Mini OS", Icons.Default.Terminal),
    Dest("Dev", Icons.Default.Build),
    Dest("Settings", Icons.Default.Settings),
)

class MainActivity : ComponentActivity() {
    private val tabState = mutableIntStateOf(0)

    /** Extras: "tab" (0-5) opens a tab; in debug builds "run" holds chat messages
     *  or slash commands separated by ";;" (never honored in release builds). */
    private fun handle(intent: Intent?) {
        intent ?: return
        val t = intent.getIntExtra("tab", -1)
        if (t in DESTS.indices) tabState.intValue = t
        if (BuildConfig.DEBUG) intent.getStringExtra("run")?.split(";;")
            ?.map { it.trim() }?.filter { it.isNotEmpty() }
            ?.let { ClaudeDevApp.instance.startupCommands.addAll(it) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handle(intent)
        val settings = ClaudeDevApp.instance.settings
        setContent {
            ClaudeDevTheme {
                var connected by remember { mutableStateOf(settings.isConnected) }
                var tab by tabState
                Surface(Modifier.fillMaxSize(), color = C.Bg) {
                    if (!connected) {
                        Box(Modifier.safeDrawingPadding()) { ConnectScreen { connected = true } }
                    } else {
                        Scaffold(
                            containerColor = C.Bg,
                            bottomBar = {
                                NavigationBar(containerColor = C.Surface) {
                                    DESTS.forEachIndexed { i, d ->
                                        NavigationBarItem(
                                            selected = tab == i, onClick = { tab = i },
                                            icon = { Icon(d.icon, d.label) },
                                            label = { Text(d.label, fontSize = 10.sp) },
                                        )
                                    }
                                }
                            },
                        ) { pad ->
                            Box(Modifier.padding(pad).consumeWindowInsets(pad).imePadding()) {
                                when (tab) {
                                    0 -> ChatScreen(openTab = { tab = it })
                                    1 -> BrowserScreen()
                                    2 -> VmScreen()
                                    3 -> MiniOsScreen()
                                    4 -> DevToolsScreen()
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
