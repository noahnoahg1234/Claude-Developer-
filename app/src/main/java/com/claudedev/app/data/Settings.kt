package com.claudedev.app.data

import android.content.Context
import com.claudedev.app.agent.ClaudeAgent
import com.claudedev.app.agent.Effort

/** App settings, kept in private app storage. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("claude_dev", Context.MODE_PRIVATE)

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

    val isConnected: Boolean get() = connectCode.isNotBlank()

    companion object {
        fun looksValid(code: String) = code.trim().startsWith("sk-ant-") && code.trim().length > 20
    }
}
