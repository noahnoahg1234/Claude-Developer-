package com.claudedev.app

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import com.claudedev.app.agent.PhoneTools
import com.claudedev.app.browser.BrowserController
import com.claudedev.app.browser.JsEngine
import com.claudedev.app.data.Settings
import com.claudedev.app.minios.MiniOs
import com.claudedev.app.phone.AppControl
import com.claudedev.app.phone.Hardware
import com.claudedev.app.phone.Workspace
import com.claudedev.app.vm.VmManager
import java.io.File

/** An app opened in the Mini OS app window. */
data class OpenApp(val file: File, val title: String, val nonce: Long = System.nanoTime())

class ClaudeDevApp : Application() {
    lateinit var settings: Settings
    lateinit var appControl: AppControl
    lateinit var vms: VmManager
    lateinit var miniOs: MiniOs
    lateinit var browser: BrowserController
    lateinit var js: JsEngine
    lateinit var tools: PhoneTools

    /** App currently shown in the Mini OS window (null = terminal only). */
    val openApp = mutableStateOf<OpenApp?>(null)
    var onClearTerminal: () -> Unit = {}
    /** Slash commands to run when the chat opens (debug builds only, used for screenshots/tests). */
    val startupCommands = androidx.compose.runtime.mutableStateListOf<String>()

    override fun onCreate() {
        super.onCreate()
        instance = this
        settings = Settings(this)
        appControl = AppControl(this)
        vms = VmManager(this)
        miniOs = MiniOs(this)
        browser = BrowserController(this)
        js = JsEngine(this)
        miniOs.host = object : MiniOs.Host {
            override suspend fun evalJs(code: String) = js.eval(code)
            override fun openApp(file: File, title: String) { openApp.value = OpenApp(file, title) }
            override fun clearScreen() = onClearTerminal()
        }
        tools = PhoneTools(this, appControl, vms, miniOs, browser, Hardware(this), Workspace(this))
    }

    companion object {
        lateinit var instance: ClaudeDevApp
            private set
    }
}
