package com.claudedev.app.data

import android.content.Context
import com.claudedev.app.agent.ClaudeAgent
import com.claudedev.app.agent.Effort
import com.claudedev.app.mcp.McpServer

/** App settings, kept in private app storage. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("claude_dev", Context.MODE_PRIVATE)

    /** Claude API key for the in-app chat (kept under its old name so existing installs keep it). */
    var connectCode: String
        get() = prefs.getString("connect_code", "") ?: ""
        set(v) = prefs.edit().putString("connect_code", v.trim()).apply()

    var model: String
        get() = prefs.getString("model", ClaudeAgent.DEFAULT_MODEL) ?: ClaudeAgent.DEFAULT_MODEL
        set(v) = prefs.edit().putString("model", v).apply()

    var effort: Effort
        get() = runCatching { Effort.valueOf(prefs.getString("effort", "HIGH")!!) }.getOrDefault(Effort.HIGH)
        set(v) = prefs.edit().putString("effort", v.name).apply()

    /** "Ask" mode: Claude must get approval before actions that change the phone. */
    var askBeforeActions: Boolean
        get() = prefs.getBoolean("ask_before_actions", true)
        set(v) = prefs.edit().putBoolean("ask_before_actions", v).apply()

    /** Before finishing, Claude reviews and tests everything it changed for bugs. */
    var doubleCheck: Boolean
        get() = prefs.getBoolean("double_check", true)
        set(v) = prefs.edit().putBoolean("double_check", v).apply()

    /** Humanize coding: Claude writes code in a natural, hand-written style that matches the project. */
    var humanize: Boolean
        get() = prefs.getBoolean("humanize", false)
        set(v) = prefs.edit().putBoolean("humanize", v).apply()

    /** Claude Code connection: Claude Code (signed in with the user's Claude account) uses Claude Dev's tools over MCP. */
    var mcpEnabled: Boolean
        get() = prefs.getBoolean("mcp_enabled", false)
        set(v) = prefs.edit().putBoolean("mcp_enabled", v).apply()

    /** The connection code Claude Code must send. Made on first use; "New code" replaces it. */
    var mcpToken: String
        get() = prefs.getString("mcp_token", null) ?: McpServer.newToken().also { mcpToken = it }
        set(v) = prefs.edit().putString("mcp_token", v).apply()

    var mcpPort: Int
        get() = prefs.getInt("mcp_port", McpServer.DEFAULT_PORT)
        set(v) = prefs.edit().putInt("mcp_port", v).apply()

    /** Also accept Claude Code on other devices on the same Wi-Fi (e.g. a computer). */
    var mcpLan: Boolean
        get() = prefs.getBoolean("mcp_lan", false)
        set(v) = prefs.edit().putBoolean("mcp_lan", v).apply()

    val hasApiKey: Boolean get() = connectCode.isNotBlank()
    /** Set up one way or the other: an API key for the in-app chat, or the Claude Code connection. */
    val isConnected: Boolean get() = hasApiKey || mcpEnabled

    companion object {
        fun looksValid(code: String) = code.trim().startsWith("sk-ant-") && code.trim().length > 20
    }
}
