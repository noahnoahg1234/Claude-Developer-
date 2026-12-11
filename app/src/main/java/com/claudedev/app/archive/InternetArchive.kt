package com.claudedev.app.archive

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest

/**
 * The Internet Archive (archive.org): search items, list an item's files, and download them
 * (checking each file's MD5 against the Archive's own record).
 */
class InternetArchive(private val base: String = "https://archive.org") {

    /** Searches items. [query] uses the Archive's search syntax (e.g. title:(apollo) AND year:1969). */
    fun search(query: String, mediatype: String? = null, rows: Int = 10, page: Int = 1, sort: String? = null): String {
        require(query.isNotBlank()) { "query is empty" }
        val q = buildString {
            append("(").append(query.trim()).append(")")
            mediatype?.takeIf { it.isNotBlank() }?.let {
                require(it in mediaTypes) { "mediatype must be one of ${mediaTypes.joinToString()}" }
                append(" AND mediatype:(").append(it).append(")")
            }
        }
        val params = mutableListOf("q" to q, "rows" to rows.coerceIn(1, 100).toString(), "page" to page.coerceAtLeast(1).toString(), "output" to "json")
        for (f in listOf("identifier", "title", "mediatype", "year", "creator", "downloads", "item_size")) params += "fl[]" to f
        sort?.takeIf { it.isNotBlank() }?.let { s ->
            require(s in sorts) { "sort must be one of ${sorts.keys.joinToString()}" }
            sorts[s]?.let { params += "sort[]" to it }
        }
        val json = JSONObject(get("$base/advancedsearch.php?" + params.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }))
        val resp = json.getJSONObject("response")
        val docs = resp.getJSONArray("docs")
        if (docs.length() == 0) return "No items found for: $query"
        val out = StringBuilder("${resp.optInt("numFound")} items found (page $page). Use ia_item with an identifier to see its files.\n")
        for (i in 0 until docs.length()) {
            val d = docs.getJSONObject(i)
            out.append("\n• ").append(d.optString("identifier")).append(" — ").append(first(d, "title").take(120))
            val bits = listOfNotNull(
                d.optString("mediatype").ifEmpty { null }, first(d, "year").ifEmpty { null }, first(d, "creator").take(60).ifEmpty { null },
                d.optLong("item_size", -1).takeIf { it > 0 }?.let { human(it) }, d.optLong("downloads", -1).takeIf { it >= 0 }?.let { "$it downloads" },
            )
            if (bits.isNotEmpty()) out.append("\n  ").append(bits.joinToString(" · "))
        }
        return out.toString()
    }

    /** An item's details and its files (name, size, format). [filter] is a name or glob such as *.mp3. */
    fun item(identifier: String, filter: String? = null, max: Int = 150): String {
        val id = idOf(identifier)
        val (meta, files) = metadata(id)
        val m = meta.optJSONObject("metadata") ?: JSONObject()
        val shown = files.filter { filter.isNullOrBlank() || matches(it.name, filter) }
        val out = StringBuilder()
        out.append(first(m, "title").ifEmpty { id }).append(" (").append(id).append(")\n")
        out.append("https://archive.org/details/").append(id).append("\n")
        listOf("mediatype", "creator", "date", "collection", "licenseurl").forEach { k ->
            first(m, k).takeIf { it.isNotEmpty() }?.let { out.append(k).append(": ").append(it.take(150)).append("\n") }
        }
        first(m, "description").takeIf { it.isNotEmpty() }?.let {
            out.append("description: ").append(it.replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim().take(400)).append("\n")
        }
        out.append("\n${shown.size} file${if (shown.size == 1) "" else "s"}")
        if (!filter.isNullOrBlank()) out.append(" matching $filter")
        out.append(" (${human(shown.sumOf { it.size })}):\n")
        for (f in shown.take(max)) {
            out.append("  ").append(f.name).append("  ").append(human(f.size))
            if (f.format.isNotEmpty()) out.append("  ").append(f.format)
            if (f.private) out.append("  [restricted, can't download]")
            out.append("\n")
        }
        if (shown.size > max) out.append("  … and ${shown.size - max} more (use filter to narrow down)\n")
        out.append("\nDownload with ia_download(identifier, file) — file can be a name or a pattern like *.pdf.")
        return out.toString()
    }

    data class IaFile(val name: String, val size: Long, val format: String, val md5: String, val private: Boolean)

    /** Accepts an identifier or an archive.org link (details/download/metadata). */
    fun idOf(identifier: String): String =
        identifier.trim().replace(Regex("^https?://(www\\.)?archive\\.org/(details|download|metadata)/"), "").substringBefore('/').substringBefore('?').substringBefore('#')

    private fun metadata(identifier: String): Pair<JSONObject, List<IaFile>> {
        val id = idOf(identifier)
        require(Regex("[A-Za-z0-9._-]{1,100}").matches(id)) { "Not an Internet Archive identifier: $identifier" }
        val meta = JSONObject(get("$base/metadata/$id"))
        if (meta.length() == 0 || !meta.has("files")) throw IllegalArgumentException("No item called $id on the Internet Archive")
        if (meta.optBoolean("is_dark")) throw IllegalArgumentException("$id has been taken down from the Internet Archive")
        val arr = meta.optJSONArray("files") ?: JSONArray()
        val files = (0 until arr.length()).map { arr.getJSONObject(it) }.map {
            IaFile(it.optString("name"), it.optString("size").toLongOrNull() ?: 0, it.optString("format"), it.optString("md5"),
                it.optString("private") == "true")
        }.filter { it.name.isNotEmpty() }
        return meta to files
    }

    /**
     * Downloads the files of [identifier] matching [file] (a name or a glob, "*" = all) into [dest].
     * Stops before starting if the total is over [maxBytes] or more than [maxFiles] files.
     */
    fun download(identifier: String, file: String, dest: File, maxBytes: Long, maxFiles: Int = 50, progress: (String) -> Unit = {}): String {
        val id = idOf(identifier)
        val (_, files) = metadata(id)
        val chosen = files.filter { it.name == file || matches(it.name, file) }
        require(chosen.isNotEmpty()) { "No file in $id matches $file. Use ia_item to see its files." }
        val restricted = chosen.filter { it.private }
        val todo = chosen - restricted.toSet()
        require(todo.isNotEmpty()) { "Those files are restricted (lending library or private), so they can't be downloaded." }
        require(todo.size <= maxFiles) { "$file matches ${todo.size} files; that's over $maxFiles. Use a narrower pattern." }
        val total = todo.sumOf { it.size }
        require(total <= maxBytes) { "That's ${human(total)}; the limit is ${human(maxBytes)}. Pick fewer files." }
        dest.mkdirs()
        require(dest.usableSpace == 0L || dest.usableSpace > total + 50_000_000) { "Not enough free space on the phone for ${human(total)}" }
        val root = dest.canonicalFile
        val lines = mutableListOf<String>()
        var got = 0L
        val failed = mutableListOf<String>()
        for ((i, f) in todo.withIndex()) {
            val target = File(root, f.name).canonicalFile
            require(target.path.startsWith(root.path + File.separator)) { "Refused an unsafe file name: ${f.name}" }
            target.parentFile?.mkdirs()
            progress("Downloading ${i + 1}/${todo.size}: ${f.name}")
            val url = "$base/download/$id/" + f.name.split('/').joinToString("/") { enc(it).replace("+", "%20") }
            val (bytes, md5) = try { fetch(url, target, maxBytes - got) } catch (e: Exception) {
                failed += "  ${f.name}: ${e.message}"; continue
            }
            got += bytes
            when {
                f.md5.isEmpty() -> lines += "  ${f.name}  ${human(bytes)}  (no checksum on record)"
                f.md5.equals(md5, ignoreCase = true) -> lines += "  ${f.name}  ${human(bytes)}  (MD5 verified)"
                else -> { target.delete(); got -= bytes; failed += "  ${f.name}: arrived damaged (MD5 didn't match), deleted" }
            }
        }
        if (lines.isEmpty()) throw IllegalStateException("Nothing downloaded:\n" + failed.joinToString("\n"))
        val skipped = if (restricted.isEmpty()) "" else "\nSkipped ${restricted.size} restricted file(s): ${restricted.take(5).joinToString { it.name }}"
        val bad = if (failed.isEmpty()) "" else "\nFailed ${failed.size} (try them again):\n" + failed.joinToString("\n")
        return "Downloaded ${lines.size} file${if (lines.size == 1) "" else "s"} (${human(got)}) from $id into ${dest.name}:\n" + lines.joinToString("\n") + bad + skipped
    }

    private fun conn(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 20_000; readTimeout = 120_000
        instanceFollowRedirects = true
        setRequestProperty("User-Agent", "ClaudeDev/1.9 (Android developer app)")
    }

    /** Follows redirects across hosts (archive.org sends downloads to its storage servers). */
    private fun open(url: String): HttpURLConnection {
        var u = url
        repeat(6) {
            val c = conn(u)
            val code = c.responseCode
            if (code in 300..399) {
                val loc = c.getHeaderField("Location") ?: throw IllegalStateException("Redirect without a location")
                c.disconnect(); u = URL(URL(u), loc).toString(); return@repeat
            }
            if (code == 401 || code == 403) { c.disconnect(); throw IllegalArgumentException("The Internet Archive refused access (HTTP $code): the file may be restricted.") }
            if (code == 404) { c.disconnect(); throw IllegalArgumentException("Not found on the Internet Archive (HTTP 404)") }
            if (code !in 200..299) { c.disconnect(); throw IllegalStateException("Internet Archive answered HTTP $code") }
            return c
        }
        throw IllegalStateException("Too many redirects")
    }

    private fun get(url: String): String {
        val c = open(url)
        try { return c.inputStream.bufferedReader().readText() } finally { c.disconnect() }
    }

    private fun fetch(url: String, target: File, limit: Long): Pair<Long, String> {
        val c = open(url)
        val tmp = File(target.path + ".part")
        try {
            val md = MessageDigest.getInstance("MD5")
            var n = 0L
            c.inputStream.use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(1 shl 16)
                    while (true) {
                        val k = input.read(buf); if (k < 0) break
                        n += k
                        if (n > limit) throw IllegalArgumentException("Download is bigger than expected; stopped.")
                        md.update(buf, 0, k); out.write(buf, 0, k)
                    }
                }
            }
            if (target.exists()) target.delete()
            check(tmp.renameTo(target)) { "Couldn't save ${target.name}" }
            return n to md.digest().joinToString("") { "%02x".format(it) }
        } finally { tmp.delete(); c.disconnect() }
    }

    private fun first(o: JSONObject, k: String): String = when (val v = o.opt(k)) {
        null, JSONObject.NULL -> ""
        is JSONArray -> (0 until v.length()).joinToString(", ") { v.optString(it) }
        else -> v.toString()
    }

    companion object {
        val sorts = mapOf(
            "relevance" to null, "downloads" to "downloads desc", "newest" to "publicdate desc",
            "oldest" to "publicdate asc", "title" to "titleSorter asc",
        )
        val mediaTypes = listOf("texts", "movies", "audio", "software", "image", "data", "web", "collection", "etree")

        fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

        /** Shell-style match: * and ?, case-insensitive; a pattern without / matches the file's base name too. */
        fun matches(name: String, pattern: String): Boolean {
            if (pattern == "*") return true
            val rx = Regex(pattern.split('*').joinToString(".*") { part -> part.split('?').joinToString(".") { Regex.escape(it) } }, RegexOption.IGNORE_CASE)
            return rx.matches(name) || (!pattern.contains('/') && rx.matches(name.substringAfterLast('/')))
        }

        fun human(b: Long): String = when {
            b < 1024 -> "$b B"
            b < 1 shl 20 -> "%.1f KB".format(b / 1024.0)
            b < 1 shl 30 -> "%.1f MB".format(b / 1048576.0)
            else -> "%.2f GB".format(b / 1073741824.0)
        }
    }
}
