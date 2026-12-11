package com.claudedev.app.phone

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.util.Base64
import android.view.Display
import java.io.ByteArrayOutputStream
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Accessibility service that lets Claude see and operate any app on the phone:
 * read the screen, tap, type, scroll, swipe and press Back/Home/Recents.
 * The user must turn it on in Android Settings > Accessibility > Claude Dev.
 */
class PhoneControlService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        if (event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {
            val text = event.text.joinToString(" ").trim()
            if (text.isNotEmpty()) synchronized(notifications) {
                notifications.addLast("${java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date())} [${event.packageName}] $text")
                while (notifications.size > 50) notifications.removeFirst()
            }
            return
        }
        event.packageName?.let { lastPackage = it.toString() }
    }

    /** A JPEG of the screen (Android 11+), scaled so the long edge is at most 1280 px. */
    data class Shot(val jpegBase64: String, val screenW: Int, val screenH: Int, val imageW: Int, val imageH: Int)

    suspend fun screenshot(): Shot? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return suspendCancellableCoroutine { cont ->
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(result: ScreenshotResult) {
                    val shot = runCatching {
                        val hw = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                        val bmp = hw!!.copy(Bitmap.Config.ARGB_8888, false)
                        result.hardwareBuffer.close()
                        val scale = minOf(1f, 1280f / maxOf(bmp.width, bmp.height))
                        val out = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true) else bmp
                        val bytes = ByteArrayOutputStream().also { out.compress(Bitmap.CompressFormat.JPEG, 70, it) }.toByteArray()
                        Shot(Base64.encodeToString(bytes, Base64.NO_WRAP), bmp.width, bmp.height, out.width, out.height)
                    }.getOrNull()
                    if (cont.isActive) cont.resume(shot)
                }
                override fun onFailure(errorCode: Int) { if (cont.isActive) cont.resume(null) }
            })
        }
    }

    /** Waits until some text appears on screen. */
    suspend fun waitForText(text: String, timeoutMs: Long): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            val root = rootInActiveWindow
            if (root != null && root.findAccessibilityNodeInfosByText(text).isNotEmpty()) return true
            kotlinx.coroutines.delay(400)
        }
        return false
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    // ---- Reading the screen ----

    /** A numbered outline of the visible UI. Claude refers to elements by these numbers. */
    fun dumpScreen(): String {
        val root = rootInActiveWindow ?: return "No active window (screen may be locked)."
        nodeIndex.clear()
        val sb = StringBuilder("App: ${root.packageName}\n")
        walk(root, 0, sb)
        return sb.toString()
    }

    private fun walk(node: AccessibilityNodeInfo, depth: Int, sb: StringBuilder) {
        if (!node.isVisibleToUser) return
        val text = node.text?.toString()?.take(120)
        val desc = node.contentDescription?.toString()?.take(120)
        val id = node.viewIdResourceName?.substringAfter(":id/")
        val interesting = !text.isNullOrBlank() || !desc.isNullOrBlank() ||
            node.isClickable || node.isEditable || node.isScrollable || node.isCheckable
        if (interesting) {
            val n = nodeIndex.size
            nodeIndex += node
            val r = Rect().also { node.getBoundsInScreen(it) }
            sb.append("  ".repeat(depth.coerceAtMost(12)))
            sb.append("[$n] ").append(node.className?.toString()?.substringAfterLast('.') ?: "View")
            if (!text.isNullOrBlank()) sb.append(" text=\"").append(text).append('"')
            if (!desc.isNullOrBlank()) sb.append(" desc=\"").append(desc).append('"')
            if (id != null) sb.append(" id=").append(id)
            val flags = buildList {
                if (node.isClickable) add("click")
                if (node.isEditable) add("edit")
                if (node.isScrollable) add("scroll")
                if (node.isCheckable) add(if (node.isChecked) "checked" else "unchecked")
                if (!node.isEnabled) add("disabled")
            }
            if (flags.isNotEmpty()) sb.append(" {").append(flags.joinToString(",")).append('}')
            sb.append(" @").append(r.centerX()).append(',').append(r.centerY()).append('\n')
        }
        for (i in 0 until node.childCount) node.getChild(i)?.let { walk(it, depth + 1, sb) }
    }

    // ---- Acting ----

    fun clickNode(index: Int): Boolean {
        val node = nodeIndex.getOrNull(index) ?: return false
        var n: AccessibilityNodeInfo? = node
        while (n != null && !n.isClickable) n = n.parent
        return n?.performAction(AccessibilityNodeInfo.ACTION_CLICK) ?: false
    }

    fun clickText(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val matches = root.findAccessibilityNodeInfosByText(text)
        for (m in matches) {
            var n: AccessibilityNodeInfo? = m
            while (n != null && !n.isClickable) n = n.parent
            if (n?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return true
        }
        return false
    }

    fun typeText(index: Int?, text: String): Boolean {
        val target = if (index != null) nodeIndex.getOrNull(index)
        else rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        target ?: return false
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun scroll(index: Int?, forward: Boolean): Boolean {
        val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        val node = index?.let { nodeIndex.getOrNull(it) } ?: findScrollable(rootInActiveWindow)
        return node?.performAction(action) ?: false
    }

    private fun findScrollable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        node ?: return null
        if (node.isScrollable && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) findScrollable(node.getChild(i))?.let { return it }
        return null
    }

    fun global(action: String): Boolean {
        val id = when (action.lowercase()) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
            // These two only exist on Android 9+.
            "screenshot" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) GLOBAL_ACTION_TAKE_SCREENSHOT else return false
            "lock" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) GLOBAL_ACTION_LOCK_SCREEN else return false
            else -> return false
        }
        return performGlobalAction(id)
    }

    suspend fun gesture(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean {
        val path = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs.coerceIn(1, 5000)))
            .build()
        return suspendCancellableCoroutine { cont ->
            val ok = dispatchGesture(g, object : GestureResultCallback() {
                override fun onCompleted(d: GestureDescription?) { if (cont.isActive) cont.resume(true) }
                override fun onCancelled(d: GestureDescription?) { if (cont.isActive) cont.resume(false) }
            }, null)
            if (!ok && cont.isActive) cont.resume(false)
        }
    }

    companion object {
        @Volatile var instance: PhoneControlService? = null
            private set
        @Volatile var lastPackage: String = ""
        val notifications = ArrayDeque<String>()
        private val nodeIndex = mutableListOf<AccessibilityNodeInfo>()
        val isEnabled: Boolean get() = instance != null
    }
}
