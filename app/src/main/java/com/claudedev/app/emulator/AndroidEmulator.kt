package com.claudedev.app.emulator

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import com.claudedev.app.minios.MiniOs
import com.claudedev.app.projects.AppConfig
import com.claudedev.app.projects.ProjectStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A device the emulator can pretend to be. Sizes are in dp, portrait. */
data class Device(
    val id: String, val name: String, val widthDp: Int, val heightDp: Int,
    val density: Float, val android: String, val sdk: Int, val tablet: Boolean = false,
)

/** Something the emulator can launch. */
data class EmuApp(val id: String, val title: String, val icon: String, val url: String, val source: String)

/**
 * Android Emulator: a virtual Android device inside Claude Dev for testing apps at real
 * device sizes. It has device profiles (screen size, density, Android version, user agent),
 * rotation, font scale, offline mode, a status bar, navigation buttons and a launcher.
 *
 * Apps run in an Android WebView with an `Android` JavaScript interface, the same way
 * hybrid Android apps (WebView + addJavascriptInterface) work: Android.toast(), vibrate(),
 * notify(), getItem()/setItem(), getDeviceInfo(), share(), log().
 *
 * It does not boot a full Android system image: that needs hardware virtualization a phone
 * app can't use. Real APKs are handled by apk_info / apk_install on the phone itself.
 */
@SuppressLint("SetJavaScriptEnabled")
class AndroidEmulator(private val context: Context, private val projects: ProjectStore, private val os: MiniOs) {

    val device = mutableStateOf(DEVICES[0])
    val landscape = mutableStateOf(false)
    val fontScale = mutableStateOf(1f)
    val offline = mutableStateOf(false)
    /** The app on screen, or null for the launcher. */
    val current = mutableStateOf<EmuApp?>(null)
    val logs = mutableStateListOf<String>()
    /** Toasts and notifications shown over the screen. */
    val banners = mutableStateListOf<String>()
    val booted = mutableStateOf(false)

    private val storage = context.getSharedPreferences("emulator_storage", Context.MODE_PRIVATE)
    private var pageLoaded: CompletableDeferred<Unit>? = null
    private val phoneDensity get() = context.resources.displayMetrics.density
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    /** Screen size in dp, after rotation. */
    fun screenDp(): Pair<Int, Int> = device.value.let { d -> if (landscape.value) d.heightDp to d.widthDp else d.widthDp to d.heightDp }

    /** The part apps get: the screen minus the status and navigation bars. */
    fun viewportDp(): Pair<Int, Int> = screenDp().let { (w, h) -> w to (h - STATUS_DP - NAV_DP) }

    val webView: WebView by lazy {
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            @Suppress("DEPRECATION")
            settings.allowFileAccess = true
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = false
            setBackgroundColor(Color.WHITE)
            addJavascriptInterface(Bridge(), "Android")
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) { pageLoaded?.complete(Unit) }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                    log("[${m.messageLevel().name.lowercase()}] ${m.message()} (${m.sourceId().substringAfterLast('/')}:${m.lineNumber()})")
                    return true
                }
            }
            applySettings(this)
        }
    }

    private fun applySettings(wv: WebView) {
        val d = device.value
        wv.settings.userAgentString = "Mozilla/5.0 (Linux; Android ${d.android}; ${d.name}) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/126.0.0.0 ${if (d.tablet) "" else "Mobile "}Safari/537.36 ClaudeDevEmulator"
        wv.settings.textZoom = (fontScale.value * 100).toInt()
        wv.settings.blockNetworkLoads = offline.value
    }

    /** Takes the WebView off a screen it was shown on, so it can be shown again. */
    fun detach() { (webView.parent as? ViewGroup)?.removeView(webView) }

    /** Lays the WebView out at the device's size when it isn't on screen, so it still renders. */
    private fun layoutIfDetached() {
        val wv = webView
        if (wv.parent != null) return
        val (w, h) = viewportDp()
        val pw = (w * phoneDensity).toInt(); val ph = (h * phoneDensity).toInt()
        wv.measure(View.MeasureSpec.makeMeasureSpec(pw, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(ph, View.MeasureSpec.EXACTLY))
        wv.layout(0, 0, pw, ph)
    }

    fun log(line: String) {
        val t = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        val add = { logs.add("$t $line"); if (logs.size > 300) logs.removeAt(0) }
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) add() else main.post(add)
    }

    private fun banner(text: String) {
        main.post {
            banners.add(text)
            main.postDelayed({ banners.remove(text) }, 2800)
        }
    }

    // ---- What Claude and the screen call ----

    suspend fun start(deviceId: String?, land: Boolean?, scale: Float?, off: Boolean?): String = withContext(Dispatchers.Main) {
        deviceId?.let { id ->
            device.value = DEVICES.firstOrNull { it.id == id || it.name.equals(id, true) } ?: throw IllegalArgumentException("No device $id. Devices: ${DEVICES.joinToString { it.id }}")
            // A newly chosen device starts like a fresh one: upright, normal font size, online.
            landscape.value = false; fontScale.value = 1f; offline.value = false
        }
        land?.let { landscape.value = it }
        scale?.let { fontScale.value = it.coerceIn(0.5f, 2f) }
        off?.let { offline.value = it }
        applySettings(webView)
        if (!booted.value) { booted.value = true; log("Booted ${device.value.name}") }
        layoutIfDetached()
        status()
    }

    fun status(): String {
        val d = device.value
        val (w, h) = screenDp(); val (vw, vh) = viewportDp()
        return "${d.name} (Android ${d.android}, API ${d.sdk}) ${if (landscape.value) "landscape" else "portrait"}: screen ${w}x$h dp, " +
            "app viewport ${vw}x$vh CSS px, density ${d.density}x (${(w * d.density).toInt()}x${(h * d.density).toInt()} px), " +
            "font scale ${fontScale.value}, network ${if (offline.value) "OFF" else "on"}. " +
            "On screen: ${current.value?.let { "${it.icon} ${it.title}" } ?: "launcher (home)"}."
    }

    /** Apps on the launcher: web projects, Mini OS apps and OS Creator desktops. */
    fun apps(): List<EmuApp> {
        val out = mutableListOf<EmuApp>()
        runCatching {
            projects.list().forEach { p ->
                val c = projects.config(p.dir)
                val e = AppConfig.entry(p.dir, c)
                if (e != null && e.extension.lowercase() in setOf("html", "htm")) out += EmuApp(p.name, c.name, c.icon, "file://" + e.absolutePath, "project")
            }
        }
        runCatching {
            os.resolve("/apps").listFiles()?.filter { File(it, "index.html").isFile }?.sortedBy { it.name }?.forEach {
                out += EmuApp("minios:${it.name}", it.name, "🧩", "file://" + File(it, "index.html").absolutePath, "Mini OS")
            }
        }
        runCatching {
            os.builder.list().forEach { n ->
                val icon = runCatching { os.builder.manifest(n).optString("icon") }.getOrNull()?.ifBlank { null } ?: "💠"
                out += EmuApp("os:$n", n, icon, "file://" + os.builder.home(n).absolutePath, "OS Creator")
            }
        }
        return out
    }

    /** Opens a project, "minios:NAME", "os:NAME", a Claude Projects path or a URL. */
    suspend fun open(target: String): String {
        val t = target.trim()
        val app = withContext(Dispatchers.IO) {
            apps().firstOrNull { it.id.equals(t, true) || it.title.equals(t, true) } ?: when {
                t.startsWith("http://") || t.startsWith("https://") || t.startsWith("file://") -> EmuApp(t, t.substringAfter("://").take(40), "🌐", t, "url")
                else -> projects.resolve(t).takeIf { it.isFile }?.let { EmuApp(t, it.name, "📄", "file://" + it.absolutePath, "file") }
                    ?: throw IllegalArgumentException("No app or file '$t'. Apps: ${apps().joinToString { it.id }}")
            }
        }
        val start = logs.size
        withContext(Dispatchers.Main) {
            if (!booted.value) start(null, null, null, null)
            current.value = app
            layoutIfDetached()
            pageLoaded = CompletableDeferred()
            webView.clearHistory()
            webView.loadUrl(app.url)
        }
        withTimeoutOrNull(20_000) { pageLoaded?.await() }
        delay(500)
        log("Opened ${app.title}")
        val newLogs = withContext(Dispatchers.Main) { logs.drop(start) }
        return "Opened ${app.icon} ${app.title} on ${device.value.name}.\nLogs:\n" + newLogs.joinToString("\n").ifEmpty { "(none)" }
    }

    suspend fun home(): String = withContext(Dispatchers.Main) { current.value = null; "Home screen. Apps: " + apps().joinToString { "${it.icon} ${it.id}" } }

    suspend fun back(): String = withContext(Dispatchers.Main) {
        when {
            current.value == null -> "Already on the home screen."
            webView.canGoBack() -> { webView.goBack(); "Went back in ${current.value?.title}." }
            else -> { current.value = null; "Closed the app (home screen)." }
        }
    }

    suspend fun rotate(): String = withContext(Dispatchers.Main) {
        landscape.value = !landscape.value
        detachedRelayout()
        delay(300)
        status()
    }

    private fun detachedRelayout() { if (webView.parent == null) layoutIfDetached() else webView.requestLayout() }

    suspend fun js(code: String): String = withContext(Dispatchers.Main) {
        requireApp()
        val d = CompletableDeferred<String>()
        webView.evaluateJavascript(code) { d.complete(it ?: "null") }
        withTimeoutOrNull(15_000) { d.await() }?.let { decode(it) } ?: "Error: timed out"
    }

    /** Taps a point (CSS px in the app viewport), an element by CSS selector, or one by its text. */
    suspend fun tap(x: Int?, y: Int?, selector: String?, text: String?): String {
        requireApp()
        val find = when {
            selector != null -> "document.querySelector(${JSONObject.quote(selector)})"
            text != null -> "Array.from(document.querySelectorAll('a,button,input,select,textarea,label,[onclick],[role=button],li,div,span'))" +
                ".filter(e=>(e.innerText||e.value||'').trim().toLowerCase().includes(${JSONObject.quote(text.lowercase())}))" +
                ".sort((a,b)=>(a.innerText||'').length-(b.innerText||'').length)[0]"
            x != null && y != null -> "document.elementFromPoint($x,$y)"
            else -> throw IllegalArgumentException("Give x/y, selector or text")
        }
        val r = js("""(function(){var el=$find;if(!el)return 'nothing there';var r=el.getBoundingClientRect();
            var cx=${x ?: "r.left+r.width/2"},cy=${y ?: "r.top+r.height/2"};
            var o={bubbles:true,cancelable:true,clientX:cx,clientY:cy,view:window};
            ['pointerdown','mousedown','pointerup','mouseup'].forEach(function(t){el.dispatchEvent(t.indexOf('pointer')==0?new PointerEvent(t,o):new MouseEvent(t,o))});
            if(el.focus)el.focus();el.click();
            return 'tapped <'+el.tagName.toLowerCase()+(el.id?'#'+el.id:'')+'> "'+((el.innerText||el.value||'').trim().slice(0,40))+'" at '+Math.round(cx)+','+Math.round(cy);})()""")
        delay(400)
        return r
    }

    /** Types into the focused field (or [selector]); submit presses Enter / submits the form. */
    suspend fun type(text: String, selector: String?, submit: Boolean): String {
        requireApp()
        val el = selector?.let { "document.querySelector(${JSONObject.quote(it)})" } ?: "document.activeElement"
        val r = js("""(function(){var el=$el;if(!el||!('value' in el))return 'no text field focused (tap one first or pass selector)';
            el.focus();el.value=(el.value||'')+${JSONObject.quote(text)};
            el.dispatchEvent(new Event('input',{bubbles:true}));el.dispatchEvent(new Event('change',{bubbles:true}));
            ${if (submit) "var k={key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true};el.dispatchEvent(new KeyboardEvent('keydown',k));el.dispatchEvent(new KeyboardEvent('keyup',k));if(el.form){el.form.requestSubmit?el.form.requestSubmit():el.form.submit()}" else ""}
            return 'typed into <'+el.tagName.toLowerCase()+'>';})()""")
        delay(300)
        return r
    }

    private fun requireApp() { require(current.value != null) { "No app is open. Use action=open first (action=apps lists them)." } }

    /** The whole emulated screen (status bar, app or launcher, nav bar) as a JPEG. */
    suspend fun screenshot(): String? = withContext(Dispatchers.Main) {
        val (w, h) = screenDp()
        val px = phoneDensity
        val bw = (w * px).toInt(); val bh = (h * px).toInt()
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        c.drawColor(Color.parseColor("#1f1e1d"))
        val top = STATUS_DP * px; val navH = NAV_DP * px
        val app = current.value
        if (app != null) {
            layoutIfDetached()
            if (webView.width == 0) return@withContext null
            c.save(); c.translate(0f, top); webView.draw(c); c.restore()
        } else drawLauncher(c, paint, bw, top, bh - navH)
        // Status bar
        paint.color = Color.BLACK; c.drawRect(0f, 0f, bw.toFloat(), top, paint)
        paint.color = Color.WHITE; paint.textSize = 12 * px
        c.drawText(SimpleDateFormat("HH:mm", Locale.US).format(Date()), 12 * px, top - 7 * px, paint)
        val right = "${if (offline.value) "✈ " else "▾ "}Android ${device.value.android}  ▮ 87%"
        c.drawText(right, bw - paint.measureText(right) - 12 * px, top - 7 * px, paint)
        // Navigation bar
        paint.color = Color.BLACK; c.drawRect(0f, bh - navH, bw.toFloat(), bh.toFloat(), paint)
        paint.color = Color.WHITE; paint.textSize = 18 * px
        listOf("◀", "●", "■").forEachIndexed { i, s ->
            val cx = bw * (i + 1) / 4f
            c.drawText(s, cx - paint.measureText(s) / 2, bh - navH / 2 + 6 * px, paint)
        }
        // Toasts
        banners.lastOrNull()?.let { b ->
            paint.textSize = 13 * px
            val tw = paint.measureText(b).coerceAtMost(bw - 40 * px)
            val r = RectF(bw / 2f - tw / 2 - 14 * px, bh - navH - 64 * px, bw / 2f + tw / 2 + 14 * px, bh - navH - 30 * px)
            paint.color = Color.parseColor("#E6333333"); c.drawRoundRect(r, 17 * px, 17 * px, paint)
            paint.color = Color.WHITE; c.drawText(b, r.left + 14 * px, r.bottom - 11 * px, paint)
        }
        withContext(Dispatchers.Default) {
            if (app != null) {
                // A blank capture means the page wasn't drawn.
                val probe = (0 until 30).map { i -> bmp.getPixel((i * 37) % bw, (top + (i * 53) % (bh - top - navH)).toInt()) }
                if (probe.distinct().size == 1 && probe[0] == Color.TRANSPARENT) return@withContext null
            }
            val scale = minOf(1f, 1024f / maxOf(bw, bh))
            val out = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bw * scale).toInt(), (bh * scale).toInt(), true) else bmp
            val bytes = java.io.ByteArrayOutputStream().also { out.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
            android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
        }
    }

    private fun drawLauncher(c: Canvas, paint: Paint, w: Int, top: Float, bottom: Float) {
        val px = phoneDensity
        paint.color = Color.parseColor("#2b2a27"); c.drawRect(0f, top, w.toFloat(), bottom, paint)
        val list = runCatching { apps() }.getOrDefault(emptyList())
        val cols = if (screenDp().first >= 600) 6 else 4
        val cell = w / cols.toFloat()
        list.take(cols * 6).forEachIndexed { i, a ->
            val cx = cell * (i % cols) + cell / 2; val cy = top + 24 * px + (i / cols) * 96 * px
            paint.color = Color.parseColor("#3a3936"); c.drawRoundRect(RectF(cx - 26 * px, cy, cx + 26 * px, cy + 52 * px), 14 * px, 14 * px, paint)
            paint.textSize = 26 * px; paint.color = Color.WHITE
            c.drawText(a.icon, cx - paint.measureText(a.icon) / 2, cy + 36 * px, paint)
            paint.textSize = 11 * px
            val label = if (paint.measureText(a.title) > cell - 6 * px) a.title.take(10) + "…" else a.title
            c.drawText(label, cx - paint.measureText(label) / 2, cy + 68 * px, paint)
        }
        if (list.isEmpty()) { paint.color = Color.LTGRAY; paint.textSize = 14 * px; c.drawText("No apps yet", 20 * px, top + 40 * px, paint) }
    }

    /** The `Android` object apps call, like a real addJavascriptInterface bridge. Runs on a background thread. */
    inner class Bridge {
        @JavascriptInterface fun toast(msg: String?) { emu("[Android.toast] $msg"); banner(msg ?: "") }
        @JavascriptInterface fun showToast(msg: String?) = toast(msg)
        @JavascriptInterface fun vibrate(ms: Long) { emu("[Android.vibrate] ${ms}ms"); banner("📳 vibrate ${ms}ms") }
        @JavascriptInterface fun notify(title: String?, text: String?) { emu("[Android.notify] $title: $text"); banner("🔔 $title — $text") }
        @JavascriptInterface fun share(text: String?) { emu("[Android.share] $text"); banner("Share: ${text?.take(40)}") }
        @JavascriptInterface fun log(msg: String?) { emu("[Android.log] $msg") }
        private fun emu(line: String) = this@AndroidEmulator.log(line)
        @JavascriptInterface fun isEmulator(): Boolean = true
        @JavascriptInterface fun getItem(key: String?): String? = storage.getString(scope() + key, null)
        @JavascriptInterface fun setItem(key: String?, value: String?) { storage.edit().putString(scope() + key, value).apply() }
        @JavascriptInterface fun removeItem(key: String?) { storage.edit().remove(scope() + key).apply() }
        @JavascriptInterface fun getDeviceInfo(): String {
            val d = device.value; val (vw, vh) = viewportDp()
            return JSONObject().put("model", d.name).put("android", d.android).put("sdk", d.sdk).put("density", d.density.toDouble())
                .put("widthDp", vw).put("heightDp", vh).put("orientation", if (landscape.value) "landscape" else "portrait")
                .put("fontScale", fontScale.value.toDouble()).put("online", !offline.value).put("tablet", d.tablet).toString()
        }
        private fun scope() = (current.value?.id ?: "default") + ":"
    }

    companion object {
        const val STATUS_DP = 24
        const val NAV_DP = 48
        val DEVICES = listOf(
            Device("pixel8", "Pixel 8", 412, 915, 2.625f, "14", 34),
            Device("pixel8pro", "Pixel 8 Pro", 448, 998, 3f, "14", 34),
            Device("galaxys24", "Galaxy S24", 360, 780, 3f, "14", 34),
            Device("small", "Small phone", 360, 640, 2f, "10", 29),
            Device("fold", "Pixel Fold (open)", 600, 711, 2.625f, "14", 34, tablet = true),
            Device("tablet", "Pixel Tablet", 800, 1280, 2f, "14", 34, tablet = true),
        )

        /** evaluateJavascript returns JSON; turn a JSON string into plain text. */
        fun decode(r: String): String = if (r.startsWith("\"")) runCatching { org.json.JSONArray("[$r]").getString(0) }.getOrDefault(r) else r
    }
}
