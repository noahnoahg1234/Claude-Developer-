package com.claudedev.app

import android.app.Activity
import android.app.Application
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import com.claudedev.app.agent.PhoneTools
import com.claudedev.app.browser.BrowserController
import com.claudedev.app.browser.JsEngine
import com.claudedev.app.data.Settings
import com.claudedev.app.minios.MiniOs
import com.claudedev.app.phone.AppControl
import com.claudedev.app.phone.Hardware
import com.claudedev.app.phone.Workspace
import com.claudedev.app.projects.ProjectStore
import com.claudedev.app.vm.VmManager
import java.io.File
import java.lang.ref.WeakReference

/** An app opened in the Mini OS app window. */
data class OpenApp(val file: File, val title: String, val nonce: Long = System.nanoTime())

/** The app's screens, in bottom-bar order (the last four are under "More"). */
object Tabs {
    const val CLAUDE = 0
    const val PROJECTS = 1
    const val FILES = 2
    const val BROWSER = 3
    const val VMS = 4
    const val MINIOS = 5
    const val DEV = 6
    const val SETTINGS = 7
    const val EMULATOR = 8
    val names = listOf("chat", "projects", "files", "browser", "vms", "minios", "dev", "settings", "emulator")
    fun byName(n: String) = names.indexOf(n.lowercase().trim()).takeIf { it >= 0 } ?: CLAUDE
}

class ClaudeDevApp : Application() {
    lateinit var settings: Settings
    lateinit var appControl: AppControl
    lateinit var vms: VmManager
    lateinit var miniOs: MiniOs
    lateinit var browser: BrowserController
    lateinit var js: JsEngine
    lateinit var projects: ProjectStore
    lateinit var tools: PhoneTools
    lateinit var emulator: com.claudedev.app.emulator.AndroidEmulator
    /** The Claude Code connection (MCP server). */
    lateinit var mcp: com.claudedev.app.mcp.McpController

    /** The screen on show. */
    val tab = mutableIntStateOf(Tabs.CLAUDE)
    /** Folder and file open in the Files screen. */
    val browseDir = mutableStateOf<File?>(null)
    val openFile = mutableStateOf<File?>(null)
    /** Line to jump to in the open file (set by Claude's show_user). */
    val openLine = mutableStateOf<Int?>(null)
    /** Text to put in the chat box (e.g. from "Ask Claude" on a project). */
    val chatDraft = mutableStateOf("")
    /** App currently shown in the Mini OS window (null = terminal only). */
    val openApp = mutableStateOf<OpenApp?>(null)
    var onClearTerminal: () -> Unit = {}
    /** Messages or slash commands to run when the chat opens. */
    val startupCommands = mutableStateListOf<String>()
    /** The visible activity, for permission requests. */
    var activity: WeakReference<Activity>? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        settings = Settings(this)
        appControl = AppControl(this)
        vms = VmManager(this)
        miniOs = MiniOs(this)
        browser = BrowserController(this)
        js = JsEngine(this)
        projects = ProjectStore(this)
        runCatching { projects.setup() }
        miniOs.host = object : MiniOs.Host {
            override suspend fun evalJs(code: String) = js.eval(code)
            override fun openApp(file: File, title: String) { openApp.value = OpenApp(file, title) }
            override fun clearScreen() = onClearTerminal()
        }
        emulator = com.claudedev.app.emulator.AndroidEmulator(this, projects, miniOs)
        tools = PhoneTools(this, appControl, vms, miniOs, browser, Hardware(this), Workspace(this, projects))
        mcp = com.claudedev.app.mcp.McpController(this, tools)
    }

    companion object {
        lateinit var instance: ClaudeDevApp
            private set
    }
}
