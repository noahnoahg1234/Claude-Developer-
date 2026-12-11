package com.claudedev.app.agent

import android.content.Context
import com.claudedev.app.archive.InternetArchive
import com.claudedev.app.packer.Packer
import com.claudedev.app.phone.Workspace
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun str(desc: String) = mapOf("type" to "string", "description" to desc)
private fun int(desc: String) = mapOf("type" to "integer", "description" to desc)
private fun enumOf(desc: String, vararg v: String) = mapOf("type" to "string", "enum" to v.toList(), "description" to desc)

/** Internet Archive, file packer and file-inspection tools. */
class FileTools(private val context: Context, private val workspace: Workspace) {
    private val projects get() = workspace.projects
    private val ia = InternetArchive()

    val specs = listOf(
        // --- Internet Archive ---
        ToolSpec("ia_search", "Search the Internet Archive (archive.org): public-domain books, old software, films, audio, " +
            "images and web history. Returns item identifiers to use with ia_item and ia_download. Query syntax is Lucene: " +
            "words, \"exact phrase\", title:(x), creator:(x), year:[1980 TO 1990], AND/OR/NOT.",
            mapOf("query" to str("What to look for"),
                "mediatype" to enumOf("Only this kind of item", *InternetArchive.mediaTypes.toTypedArray()),
                "sort" to enumOf("Order, default relevance", *InternetArchive.sorts.keys.toTypedArray()),
                "rows" to int("Results per page, 1-50 (default 10)"), "page" to int("Page number, default 1")), listOf("query")),
        ToolSpec("ia_item", "Show an Internet Archive item: title, description, metadata and its files with sizes and formats. " +
            "Accepts an identifier or an archive.org link.",
            mapOf("identifier" to str("Item identifier or archive.org link"),
                "filter" to str("Only list files matching this glob, e.g. *.pdf or *.mp3")), listOf("identifier")),
        ToolSpec("ia_download", "Download files from an Internet Archive item into Claude Projects. Each file is checked " +
            "against the Archive's MD5. Limit 2 GB and 50 files per call. Restricted (lending) files are skipped.",
            mapOf("identifier" to str("Item identifier or archive.org link"),
                "file" to str("File name, or a glob like *.pdf, or * for every file. Use ia_item to see the names."),
                "path" to str("Folder to save into, default \"Internet Archive/<identifier>\"")), listOf("identifier", "file")),

        // --- Packing ---
        ToolSpec("pack_files", "Pack files and folders into an archive: .zip, .7z (LZMA2), .tar, .tar.gz, .iso (CD/DVD image " +
            "with long names) or .exe (a Windows self-extractor that unpacks itself when opened). The format comes from " +
            "the output name unless you set format.",
            mapOf("sources" to mapOf("type" to "array", "items" to str("Path"), "description" to "Files and folders to pack (paths in Claude Projects)"),
                "output" to str("Archive to create, e.g. my-app/dist/my-app.7z"),
                "format" to enumOf("Format, if the output name doesn't say", *Packer.FORMATS.toTypedArray()),
                "level" to int("Compression 0-9 (default 6; 0 = store) for zip, 7z, tar.gz and exe"),
                "title" to str(".exe only: name shown by the extractor"),
                "run_after" to str(".exe only: a packed file to open after extracting, e.g. my-app/index.html")),
            listOf("sources", "output")),
        ToolSpec("archive_list", "List what's inside an archive: .zip, .7z, .tar, .tar.gz/.tgz, .gz, .iso, or a .exe made by pack_files.",
            mapOf("path" to str("The archive")), listOf("path")),
        ToolSpec("archive_extract", "Unpack an archive (.zip, .7z, .tar, .tar.gz/.tgz, .gz, .iso, or a .exe made by pack_files).",
            mapOf("path" to str("The archive"), "dest" to str("Folder to unpack into, default a folder next to the archive")), listOf("path")),

        // --- Inspecting files ---
        ToolSpec("file_info", "Details of a file or folder: size, type (from its contents), modified time, line count for " +
            "text, and file/folder counts for folders.", mapOf("path" to str("Path")), listOf("path")),
        ToolSpec("file_hash", "Checksum of a file (sha256 by default), e.g. to verify a download or compare two files.",
            mapOf("path" to str("Path"), "algorithm" to enumOf("Algorithm", "md5", "sha1", "sha256", "sha512"),
                "expected" to str("Optional checksum to compare against")), listOf("path")),
    )

    val names = specs.map { it.name }.toSet()

    private fun Map<String, Any?>.s(k: String) = this[k]?.toString()?.takeIf { it.isNotBlank() }
    private fun Map<String, Any?>.i(k: String) = (this[k] as? Number)?.toInt() ?: this[k]?.toString()?.toDoubleOrNull()?.toInt()

    /** Runs one of [names]. Blocking; call from an IO thread. */
    fun run(name: String, input: Map<String, Any?>): String = when (name) {
        "ia_search" -> ia.search(input.s("query")!!, input.s("mediatype"), (input.i("rows") ?: 10).coerceIn(1, 50),
            (input.i("page") ?: 1).coerceAtLeast(1), input.s("sort"))
        "ia_item" -> ia.item(input.s("identifier")!!, input.s("filter"))
        "ia_download" -> {
            val id = ia.idOf(input.s("identifier")!!)
            val dest = workspace.resolve(input.s("path") ?: "Internet Archive/$id")
            require(!dest.isFile) { "path is a file; give a folder" }
            ia.download(id, input.s("file") ?: "*", dest, IA_LIMIT).also { projects.changed() } +
                "\nSaved in ${projects.relative(dest)}"
        }
        "pack_files" -> {
            val sources = when (val v = input["sources"]) {
                is List<*> -> v.mapNotNull { it?.toString()?.takeIf(String::isNotBlank) }
                null -> emptyList()
                else -> listOf(v.toString())
            }
            require(sources.isNotEmpty()) { "Give at least one file or folder in sources" }
            val files = sources.map { p -> workspace.resolve(p).also { if (!it.exists()) throw FileNotFoundException("No such file or folder: $p") } }
            val out = workspace.resolve(input.s("output")!!)
            require(!out.isDirectory) { "output is a folder; give the archive's file name, e.g. ${input.s("output")!!.trimEnd('/')}/pack.zip" }
            require(files.none { it == out }) { "output can't be one of the sources" }
            projects.history.backup(out)
            Packer.pack(files, out, input.s("format"), (input.i("level") ?: 6).coerceIn(0, 9), sfxStub(),
                input.s("title"), input.s("run_after")).also { projects.changed() } + "\nSaved as ${projects.relative(out)}"
        }
        "archive_list" -> Packer.list(existing(input.s("path")!!))
        "archive_extract" -> {
            val f = existing(input.s("path")!!)
            val dest = input.s("dest")?.let { workspace.resolve(it) } ?: File(f.parentFile, stem(f.name))
            require(!dest.isFile) { "dest is a file; give a folder" }
            Packer.unpack(f, dest).also { projects.changed() } + "\nIn ${projects.relative(dest)}"
        }
        "file_info" -> info(workspace.resolve(input.s("path")!!))
        "file_hash" -> {
            val f = existing(input.s("path")!!)
            val alg = input.s("algorithm") ?: "sha256"
            val h = hash(f, alg)
            val exp = input.s("expected")?.trim()
            "$alg  $h  ${projects.relative(f)}" + when {
                exp == null -> ""
                exp.equals(h, ignoreCase = true) -> "\nMatches the expected checksum."
                else -> "\nDOES NOT match the expected checksum ($exp)."
            }
        }
        else -> throw IllegalArgumentException("Unknown tool $name")
    }

    private fun existing(path: String): File = workspace.resolve(path).also {
        if (!it.isFile) throw FileNotFoundException(if (it.isDirectory) "$path is a folder" else "No such file: $path")
    }

    /** The Windows extractor program for .exe, if this build has it. */
    private fun sfxStub(): (() -> java.io.InputStream)? =
        if (context.assets.list("sfx")?.contains(SFX_STUB) == true) { { context.assets.open("sfx/$SFX_STUB") } } else null

    private fun info(f: File): String {
        if (!f.exists()) throw FileNotFoundException("No such file or folder: ${projects.relative(f)}")
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(f.lastModified()))
        if (f.isDirectory) {
            var files = 0; var dirs = 0; var bytes = 0L
            f.walkTopDown().filter { it != f }.forEach { if (it.isDirectory) dirs++ else { files++; bytes += it.length() } }
            return "${projects.relative(f)}/\nFolder: $files files in $dirs subfolders, ${Packer.human(bytes)}\nModified $time"
        }
        val type = when (val a = Packer.sniff(f)) {
            null -> sniffType(f)
            "exe" -> "Windows program, self-extracting archive made by Claude Dev"
            "gz" -> "gzip-compressed file"
            else -> "$a archive"
        }
        val lines = if (type.startsWith("text")) "\nLines: " + f.bufferedReader().useLines { it.count() } else ""
        return "${projects.relative(f)}\nSize: ${Packer.human(f.length())} (${f.length()} bytes)\nType: $type\nModified $time$lines"
    }

    companion object {
        const val SFX_STUB = "claude-dev-sfx-windows-x64.exe"
        const val IA_LIMIT = 2L * 1024 * 1024 * 1024

        /** File name without archive extensions (.tar.gz counts as one). */
        fun stem(name: String): String {
            val n = name.lowercase()
            val cut = listOf(".tar.gz", ".tgz", ".tar", ".zip", ".7z", ".iso", ".exe", ".gz").firstOrNull { n.endsWith(it) }
            return (if (cut != null) name.dropLast(cut.length) else name.substringBeforeLast('.')).ifEmpty { "$name-files" }
        }

        fun hash(f: File, alg: String): String {
            val md = MessageDigest.getInstance(when (alg.lowercase()) {
                "md5" -> "MD5"; "sha1" -> "SHA-1"; "sha256" -> "SHA-256"; "sha512" -> "SHA-512"
                else -> throw IllegalArgumentException("Unknown algorithm $alg")
            })
            f.inputStream().use { input ->
                val buf = ByteArray(1 shl 16)
                while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        /** A rough file type from the first bytes. */
        fun sniffType(f: File): String {
            val head = ByteArray(512)
            val n = f.inputStream().use { it.read(head) }.coerceAtLeast(0)
            fun starts(vararg b: Int) = n >= b.size && b.indices.all { head[it] == b[it].toByte() }
            return when {
                n == 0 -> "empty"
                starts(0x89, 0x50, 0x4E, 0x47) -> "PNG image"
                starts(0xFF, 0xD8, 0xFF) -> "JPEG image"
                starts(0x47, 0x49, 0x46, 0x38) -> "GIF image"
                starts(0x52, 0x49, 0x46, 0x46) && n >= 12 && String(head, 8, 4, Charsets.ISO_8859_1) == "WEBP" -> "WebP image"
                starts(0x25, 0x50, 0x44, 0x46) -> "PDF document"
                starts(0x4D, 0x5A) -> "Windows program (.exe/.dll)"
                starts(0x7F, 0x45, 0x4C, 0x46) -> "Linux program (ELF)"
                starts(0x49, 0x44, 0x33) || starts(0xFF, 0xFB) -> "MP3 audio"
                n >= 8 && String(head, 4, 4, Charsets.ISO_8859_1) == "ftyp" -> "MP4/MOV video"
                starts(0x4F, 0x67, 0x67, 0x53) -> "Ogg audio"
                starts(0x64, 0x65, 0x78, 0x0A) -> "Android DEX"
                (0 until n).none { head[it] == 0.toByte() } && runCatching {
                    // A full buffer may end mid-character, so leave off its last 3 bytes.
                    Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(head, 0, if (n == head.size) n - 3 else n)); true
                }.getOrDefault(false) -> "text (UTF-8)"
                else -> "binary data"
            }
        }
    }
}
