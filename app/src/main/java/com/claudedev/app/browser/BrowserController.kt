package com.claudedev.app.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/** Decodes the JSON value WebView.evaluateJavascript hands back. */
internal fun decodeJsResult(raw: String?): String {
    if (raw == null || raw == "null" || raw == "undefined") return ""
    return runCatching { JSONArray("[$raw]").get(0).toString() }.getOrDefault(raw)
}

internal suspend fun WebView.evalOnMain(code: String): String = withContext(Dispatchers.Main) {
    val d = CompletableDeferred<String>()
    evaluateJavascript(code) { d.complete(decodeJsResult(it)) }
    withTimeoutOrNull(20_000) { d.await() } ?: "JS timed out"
}

/**
 * The in-app browser. One WebView is shared by the Browser tab and by Claude,
 * so Claude can browse even when the tab isn't on screen, and you can watch.
 */
@SuppressLint("SetJavaScriptEnabled")
class BrowserController(private val appContext: Context) {

    data class Tab(val id: Int, var url: String, var title: String)

    val pageUrl = mutableStateOf("https://www.google.com")
    val pageTitle = mutableStateOf("")
    val loading = mutableStateOf(false)
    val loadProgress = mutableStateOf(0)
    val tabs = mutableStateListOf(Tab(0, "https://www.google.com", "New tab"))
    val activeTab = mutableStateOf(0)
    val console = mutableStateListOf<String>()
    /** Console messages ever received (the list itself keeps only the last 500). */
    var consoleTotal = 0
        private set
    private var nextTabId = 1
    private var pageLoaded: CompletableDeferred<Unit>? = null

    val webView: WebView by lazy {
        WebView(appContext).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            // Lets project pages (file://…/Claude Projects/…) open here; other sites still can't read files.
            @Suppress("DEPRECATION")
            settings.allowFileAccess = true
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView, u: String, favicon: Bitmap?) {
                    loading.value = true; pageUrl.value = u
                }
                override fun onPageFinished(view: WebView, u: String) {
                    loading.value = false; pageUrl.value = u; pageTitle.value = view.title ?: u
                    tabs.indexOfFirst { it.id == activeTab.value }.takeIf { it >= 0 }?.let {
                        tabs[it] = tabs[it].copy(url = u, title = view.title ?: u)
                    }
                    pageLoaded?.complete(Unit)
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView, p: Int) { loadProgress.value = p }
                override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                    consoleTotal++
                    console.add("[${m.messageLevel()}] ${m.message()} (${m.sourceId().substringAfterLast('/')}:${m.lineNumber()})")
                    if (console.size > 500) console.removeAt(0)
                    return true
                }
            }
            loadUrl(pageUrl.value)
        }
    }

    /** WebViews may only be created and used on the main thread, so touch [webView] only in here. */
    private suspend fun js(code: String): String = withContext(Dispatchers.Main) { webView.evalOnMain(code) }

    /** Detaches the shared WebView from a previous screen before re-embedding it. */
    fun detach() { (webView.parent as? ViewGroup)?.removeView(webView) }

    fun normalize(input: String): String {
        val s = input.trim()
        return when {
            s.startsWith("http://") || s.startsWith("https://") || s.startsWith("file://") || s.startsWith("about:") -> s
            s.contains('.') && !s.contains(' ') -> "https://$s"
            else -> "https://www.google.com/search?q=" + java.net.URLEncoder.encode(s, "UTF-8")
        }
    }

    suspend fun open(input: String): String = withContext(Dispatchers.Main) {
        val target = normalize(input)
        pageLoaded = CompletableDeferred()
        webView.loadUrl(target)
        withTimeoutOrNull(20_000) { pageLoaded?.await() }
        "Loaded: ${webView.title} — ${webView.url}"
    }

    suspend fun readText(maxChars: Int = 20_000): String {
        val text = js("document.body ? document.body.innerText : ''")
        return "URL: ${pageUrl.value}\nTitle: ${pageTitle.value}\n\n" + text.take(maxChars)
    }

    suspend fun links(): String = js(
        "Array.from(document.querySelectorAll('a[href]')).slice(0,150).map((a,i)=>i+': '+(a.innerText||'').trim().slice(0,80)+' -> '+a.href).join('\\n')"
    )

    suspend fun runJs(code: String): String = js(code)

    suspend fun click(selectorOrText: String): String {
        val q = JSONObject.quote(selectorOrText)
        val r = js("""(function(){var s=$q;var el=null;try{el=document.querySelector(s)}catch(e){}
            if(!el){el=Array.from(document.querySelectorAll('a,button,input[type=submit],[role=button]')).find(e=>(e.innerText||e.value||'').trim().toLowerCase().includes(s.toLowerCase()))}
            if(!el)return 'not found';el.scrollIntoView();el.click();return 'clicked '+el.tagName;})()""")
        kotlinx.coroutines.delay(1200)
        return r
    }

    suspend fun type(selector: String, text: String, submit: Boolean): String {
        val r = js("""(function(){var el=document.querySelector(${JSONObject.quote(selector)});
            if(!el)return 'not found';el.focus();el.value=${JSONObject.quote(text)};
            el.dispatchEvent(new Event('input',{bubbles:true}));el.dispatchEvent(new Event('change',{bubbles:true}));
            ${if (submit) "if(el.form){el.form.requestSubmit?el.form.requestSubmit():el.form.submit()}" else ""}
            return 'typed into '+el.tagName;})()""")
        return r
    }

    suspend fun navigate(action: String): String = withContext(Dispatchers.Main) {
        when (action) {
            "back" -> if (webView.canGoBack()) webView.goBack()
            "forward" -> if (webView.canGoForward()) webView.goForward()
            "reload" -> webView.reload()
        }
        "ok: $action"
    }

    fun newTab(u: String = "https://www.google.com") {
        val t = Tab(nextTabId++, u, "New tab")
        tabs.add(t); switchTab(t.id)
    }

    fun switchTab(id: Int) {
        val t = tabs.firstOrNull { it.id == id } ?: return
        activeTab.value = id
        webView.loadUrl(t.url)
    }

    fun closeTab(id: Int) {
        if (tabs.size == 1) return
        tabs.removeAll { it.id == id }
        if (activeTab.value == id) switchTab(tabs.last().id)
    }
}

/** A hidden WebView used as the Mini OS JavaScript engine. */
@SuppressLint("SetJavaScriptEnabled")
class JsEngine(appContext: Context) {
    private val webView: WebView by lazy {
        WebView(appContext).apply { settings.javaScriptEnabled = true; loadData("<html></html>", "text/html", "utf-8") }
    }

    suspend fun eval(code: String): String {
        val wrapped = """(function(){var __o=[];var __l=console.log;
            console.log=function(){__o.push(Array.from(arguments).map(a=>typeof a==='object'?JSON.stringify(a):String(a)).join(' '))};
            var __r;try{__r=(0,eval)(${JSONObject.quote(code)})}catch(e){__o.push('Error: '+e)}
            console.log=__l;if(__r!==undefined)__o.push(typeof __r==='object'?JSON.stringify(__r):String(__r));
            return __o.join('\n');})()"""
        return withContext(Dispatchers.Main) { webView.evalOnMain(wrapped) }
    }
}
