package com.claudedev.app.mcp

import com.claudedev.app.agent.ToolOutput
import com.claudedev.app.agent.ToolSpec
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors

/**
 * A small MCP server (Streamable HTTP transport, JSON responses) that gives
 * Claude Code the same tools the in-app chat has. Claude Code signs in with the
 * user's own Claude account; this server only runs the tools it asks for.
 *
 * Every request needs `Authorization: Bearer <token>`. By default it listens on
 * 127.0.0.1 only (Claude Code in Termux on the same phone); [lan] also accepts
 * other devices on the Wi-Fi.
 */
class McpServer(
    private val tools: () -> List<ToolSpec>,
    private val execute: suspend (String, Map<String, Any?>) -> ToolOutput,
    private val instructions: () -> String,
    private val version: String,
) {
    /** Something happened worth showing in the app (a client connected, a tool ran). */
    var onEvent: (String) -> Unit = {}
    /** The last client that connected, e.g. "claude-code 2.1.0". */
    @Volatile var client: String? = null
        private set
    @Volatile var port: Int = 0
        private set
    val running: Boolean get() = socket?.isClosed == false

    private var socket: ServerSocket? = null
    private var token: String = ""
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "mcp").apply { isDaemon = true } }

    @Synchronized
    fun start(port: Int, token: String, lan: Boolean) {
        stop()
        require(token.length >= 16) { "token too short" }
        this.token = token
        val bind = if (lan) InetAddress.getByName("0.0.0.0") else InetAddress.getLoopbackAddress()
        val s = ServerSocket()
        s.reuseAddress = true
        s.bind(InetSocketAddress(bind, port))
        socket = s
        this.port = s.localPort
        Thread({
            while (!s.isClosed) {
                val c = try { s.accept() } catch (_: SocketException) { break }
                pool.execute { handle(c) }
            }
        }, "mcp-accept").apply { isDaemon = true }.start()
    }

    @Synchronized
    fun stop() {
        runCatching { socket?.close() }
        socket = null
    }

    // ---- HTTP ----

    private class Request(val method: String, val path: String, val headers: Map<String, String>, val body: ByteArray)

    private fun handle(c: Socket) = c.use {
        it.soTimeout = 30_000
        val input = BufferedInputStream(it.getInputStream())
        val out = it.getOutputStream()
        // Keep-alive: serve requests on this connection until the client closes it.
        while (true) {
            val req = try { readRequest(input) } catch (_: Exception) { null } ?: break
            val keep = req.headers["connection"]?.lowercase() != "close"
            try { route(req, out, keep) } catch (_: Exception) { break }
            if (!keep) break
        }
    }

    private fun readLine(input: InputStream): String? {
        val b = ByteArrayOutputStream()
        while (true) {
            val ch = input.read()
            if (ch == -1) return if (b.size() == 0) null else b.toString(Charsets.ISO_8859_1.name())
            if (ch == '\n'.code) break
            if (ch != '\r'.code) b.write(ch)
            if (b.size() > 16_384) throw IllegalStateException("line too long")
        }
        return b.toString(Charsets.ISO_8859_1.name())
    }

    private fun readRequest(input: InputStream): Request? {
        var first = readLine(input) ?: return null
        while (first.isEmpty()) first = readLine(input) ?: return null
        val parts = first.split(" ")
        if (parts.size < 2) return null
        val headers = HashMap<String, String>()
        while (true) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
            val i = line.indexOf(':')
            if (i > 0) headers[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
            if (headers.size > 100) throw IllegalStateException("too many headers")
        }
        val body = when {
            headers["transfer-encoding"]?.lowercase()?.contains("chunked") == true -> readChunked(input)
            else -> {
                val n = headers["content-length"]?.toIntOrNull() ?: 0
                if (n > MAX_BODY) throw IllegalStateException("body too large")
                readExactly(input, n)
            }
        }
        return Request(parts[0].uppercase(), parts[1].substringBefore('?'), headers, body)
    }

    private fun readExactly(input: InputStream, n: Int): ByteArray {
        val buf = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = input.read(buf, off, n - off)
            if (r < 0) throw IllegalStateException("short body")
            off += r
        }
        return buf
    }

    private fun readChunked(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val size = (readLine(input) ?: break).substringBefore(';').trim().toInt(16)
            if (size == 0) { while ((readLine(input) ?: "").isNotEmpty()) Unit; break }
            if (out.size() + size > MAX_BODY) throw IllegalStateException("body too large")
            out.write(readExactly(input, size))
            readLine(input)
        }
        return out.toByteArray()
    }

    private fun send(out: OutputStream, status: Int, body: String, keep: Boolean, type: String = "application/json", extra: Map<String, String> = emptyMap()) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val reason = when (status) { 200 -> "OK"; 202 -> "Accepted"; 400 -> "Bad Request"; 401 -> "Unauthorized"; 403 -> "Forbidden"; 404 -> "Not Found"; 405 -> "Method Not Allowed"; else -> "Error" }
        val head = StringBuilder("HTTP/1.1 $status $reason\r\n")
        if (bytes.isNotEmpty() || status == 200) head.append("Content-Type: $type; charset=utf-8\r\n")
        head.append("Content-Length: ${bytes.size}\r\n")
        head.append(if (keep) "Connection: keep-alive\r\n" else "Connection: close\r\n")
        extra.forEach { (k, v) -> head.append("$k: $v\r\n") }
        head.append("\r\n")
        out.write(head.toString().toByteArray(Charsets.ISO_8859_1))
        out.write(bytes)
        out.flush()
    }

    private fun authorized(req: Request): Boolean {
        val auth = req.headers["authorization"] ?: return false
        if (!auth.startsWith("Bearer ", ignoreCase = true)) return false
        val given = auth.substring(7).trim().toByteArray()
        return MessageDigest.isEqual(given, token.toByteArray())
    }

    /** Blocks web pages from reaching the server (DNS rebinding); Claude Code sends no Origin. */
    private fun originOk(req: Request): Boolean {
        val origin = req.headers["origin"] ?: return true
        val host = origin.substringAfter("://").substringBefore('/').substringBeforeLast(':')
        return host == "localhost" || host == "127.0.0.1" || host == "[::1]"
    }

    private fun route(req: Request, out: OutputStream, keep: Boolean) {
        if (!originOk(req)) return send(out, 403, error(null, -32600, "Origin not allowed").toString(), keep)
        if (req.path != "/mcp") {
            return if (req.path == "/" && req.method == "GET")
                send(out, 200, "Claude Dev MCP server. Connect Claude Code to /mcp with your connection code.\n", keep, "text/plain")
            else send(out, 404, "", keep)
        }
        if (!authorized(req)) {
            onEvent("Refused a request with a wrong or missing connection code")
            return send(out, 401, error(null, -32001, "Wrong or missing connection code. Copy the command from Claude Dev › Settings › Claude Code.").toString(),
                keep, extra = mapOf("WWW-Authenticate" to "Bearer"))
        }
        when (req.method) {
            "POST" -> post(req, out, keep)
            "DELETE" -> send(out, 200, "", keep)
            // No server-to-client stream: responses come back on each POST.
            else -> send(out, 405, "", keep, extra = mapOf("Allow" to "POST, DELETE"))
        }
    }

    private fun post(req: Request, out: OutputStream, keep: Boolean) {
        val text = req.body.toString(Charsets.UTF_8).trim()
        val parsed = try {
            if (text.startsWith("[")) JSONArray(text) else JSONObject(text)
        } catch (e: Exception) {
            return send(out, 400, error(null, -32700, "Parse error").toString(), keep)
        }
        val session = req.headers["mcp-session-id"] ?: UUID.randomUUID().toString()
        val headers = mapOf("Mcp-Session-Id" to session)
        if (parsed is JSONArray) {
            val replies = JSONArray()
            for (i in 0 until parsed.length()) (parsed.opt(i) as? JSONObject)?.let { m -> dispatch(m)?.let(replies::put) }
            return if (replies.length() == 0) send(out, 202, "", keep, extra = headers)
            else send(out, 200, replies.toString(), keep, extra = headers)
        }
        val reply = dispatch(parsed as JSONObject)
        if (reply == null) send(out, 202, "", keep, extra = headers) else send(out, 200, reply.toString(), keep, extra = headers)
    }

    // ---- JSON-RPC / MCP ----

    /** Handles one message; null for notifications and responses (nothing to send back). */
    fun dispatch(msg: JSONObject): JSONObject? {
        val id = msg.opt("id")
        val method = msg.optString("method", "")
        if (!msg.has("id") || id == JSONObject.NULL) return null
        if (method.isEmpty()) return null
        val params = msg.optJSONObject("params") ?: JSONObject()
        return try {
            when (method) {
                "initialize" -> result(id, initialize(params))
                "ping" -> result(id, JSONObject())
                "tools/list" -> result(id, JSONObject().put("tools", toolList()))
                "tools/call" -> result(id, call(params))
                "resources/list" -> result(id, JSONObject().put("resources", JSONArray()))
                "prompts/list" -> result(id, JSONObject().put("prompts", JSONArray()))
                else -> error(id, -32601, "Method not found: $method")
            }
        } catch (e: IllegalArgumentException) {
            error(id, -32602, e.message ?: "Invalid params")
        } catch (e: Exception) {
            error(id, -32603, e.message ?: e.toString())
        }
    }

    private fun initialize(p: JSONObject): JSONObject {
        val asked = p.optString("protocolVersion", "")
        val info = p.optJSONObject("clientInfo")
        client = listOfNotNull(info?.optString("name")?.ifEmpty { null }, info?.optString("version")?.ifEmpty { null })
            .joinToString(" ").ifEmpty { "an MCP client" }
        onEvent("Connected: $client")
        return JSONObject()
            .put("protocolVersion", if (asked in PROTOCOLS) asked else PROTOCOLS.first())
            .put("capabilities", JSONObject().put("tools", JSONObject().put("listChanged", false)))
            .put("serverInfo", JSONObject().put("name", "claude-dev").put("title", "Claude Dev").put("version", version))
            .put("instructions", instructions())
    }

    private fun toolList(): JSONArray {
        val arr = JSONArray()
        for (t in tools()) {
            val schema = JSONObject().put("type", "object").put("properties", toJson(t.properties))
            if (t.required.isNotEmpty()) schema.put("required", JSONArray(t.required))
            val o = JSONObject().put("name", t.name).put("description", t.description).put("inputSchema", schema)
            if (t.sensitive) o.put("annotations", JSONObject().put("destructiveHint", true))
            arr.put(o)
        }
        return arr
    }

    private fun call(p: JSONObject): JSONObject {
        val name = p.optString("name").ifEmpty { throw IllegalArgumentException("Missing tool name") }
        if (tools().none { it.name == name }) throw IllegalArgumentException("Unknown tool: $name")
        val args = p.optJSONObject("arguments")?.let { toMap(it) } ?: emptyMap()
        onEvent("▶ $name")
        val content = JSONArray()
        return try {
            val r = runBlocking { execute(name, args) }
            content.put(JSONObject().put("type", "text").put("text", r.text.ifEmpty { "(done)" }))
            r.jpegBase64?.let { content.put(JSONObject().put("type", "image").put("data", it).put("mimeType", "image/jpeg")) }
            JSONObject().put("content", content).put("isError", false)
        } catch (e: Exception) {
            onEvent("✗ $name: ${e.message}")
            content.put(JSONObject().put("type", "text").put("text", "Error: ${e.message ?: e}"))
            JSONObject().put("content", content).put("isError", true)
        }
    }

    private fun result(id: Any?, r: JSONObject) = JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", r)
    private fun error(id: Any?, code: Int, message: String) = JSONObject().put("jsonrpc", "2.0").put("id", id ?: JSONObject.NULL)
        .put("error", JSONObject().put("code", code).put("message", message))

    companion object {
        const val DEFAULT_PORT = 8765
        private const val MAX_BODY = 32 * 1024 * 1024
        val PROTOCOLS = listOf("2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05")

        fun newToken(): String {
            val chars = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"
            val rnd = java.security.SecureRandom()
            return (1..32).map { chars[rnd.nextInt(chars.length)] }.joinToString("")
        }

        /** The command that adds this server to Claude Code, for every folder (user scope). */
        fun addCommand(host: String, port: Int, token: String) =
            "claude mcp add --scope user --transport http claude-dev http://$host:$port/mcp --header \"Authorization: Bearer $token\""

        /**
         * One line to paste into Termux on the phone. Claude Code has no Android build, so this
         * installs a small Debian inside Termux (proot-distro), installs Claude Code there with
         * Anthropic's installer, replaces any old Claude Dev entry, then starts Claude Code for login.
         * Debian shares the phone's network, so 127.0.0.1 still reaches Claude Dev.
         */
        fun termuxSetup(port: Int, token: String): String {
            val inside = "apt-get update && apt-get install -y curl ca-certificates && " +
                "(test -x \$HOME/.local/bin/claude || curl -fsSL https://claude.ai/install.sh | bash) && " +
                "export PATH=\$HOME/.local/bin:\$PATH && " +
                "(claude mcp remove --scope user claude-dev >/dev/null 2>&1; true) && " +
                "${addCommand("127.0.0.1", port, token)} && claude"
            return "pkg update -y && pkg install -y proot-distro && (proot-distro install debian || true) && " +
                "proot-distro login debian -- bash -c '$inside'"
        }

        /** Starts Claude Code again later, from Termux. */
        const val TERMUX_START = "proot-distro login debian -- bash -c '\$HOME/.local/bin/claude'"

        fun toJson(v: Any?): Any = when (v) {
            null -> JSONObject.NULL
            is Map<*, *> -> JSONObject().also { o -> v.forEach { (k, x) -> o.put(k.toString(), toJson(x)) } }
            is Collection<*> -> JSONArray().also { a -> v.forEach { a.put(toJson(it)) } }
            is Array<*> -> JSONArray().also { a -> v.forEach { a.put(toJson(it)) } }
            else -> v
        }

        fun toMap(o: JSONObject): Map<String, Any?> {
            val m = LinkedHashMap<String, Any?>()
            for (k in o.keys()) m[k] = fromJson(o.opt(k))
            return m
        }

        private fun fromJson(v: Any?): Any? = when (v) {
            null, JSONObject.NULL -> null
            is JSONObject -> toMap(v)
            is JSONArray -> (0 until v.length()).map { fromJson(v.opt(it)) }
            else -> v
        }
    }
}
