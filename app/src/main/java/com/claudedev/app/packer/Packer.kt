package com.claudedev.app.packer

import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Deflater
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Packs files and folders into .zip, .7z, .tar, .tar.gz, .iso or a Windows self-extracting
 * .exe, and lists or unpacks those formats (plus .gz).
 */
object Packer {
    val FORMATS = listOf("zip", "7z", "tar", "tar.gz", "iso", "exe")
    private const val MAX_UNPACK_BYTES = 8L shl 30
    private const val MAX_ENTRIES = 200_000
    private val SFX_MAGIC = "CDSFX001".toByteArray()

    /** The format a file name asks for, from its extension. */
    fun formatOf(name: String): String? {
        val n = name.lowercase()
        return when {
            n.endsWith(".tar.gz") || n.endsWith(".tgz") -> "tar.gz"
            n.endsWith(".zip") -> "zip"
            n.endsWith(".7z") -> "7z"
            n.endsWith(".tar") -> "tar"
            n.endsWith(".iso") -> "iso"
            n.endsWith(".exe") -> "exe"
            n.endsWith(".gz") -> "gz"
            else -> null
        }
    }

    private data class Item(val file: File, val path: String)

    /** Things never packed: the archive being written (and its .part file) and Claude Dev's hidden file history. */
    private fun skipper(out: File): (File) -> Boolean {
        val ex = out.canonicalFile
        val part = File(ex.path + ".part")
        return { f -> f.name == ".claude-history" || f.canonicalFile.let { it == ex || it == part } }
    }

    /** Every file and folder under [sources], with its path inside the archive. */
    private fun items(sources: List<File>, skip: (File) -> Boolean): List<Item> {
        val out = mutableListOf<Item>()
        for (src in sources) {
            require(src.exists()) { "No such file or folder: ${src.path}" }
            val base = src.parentFile
            src.walkTopDown().onEnter { !skip(it) }.filter { !skip(it) }.forEach { f ->
                val rel = if (base == null) f.name else f.relativeTo(base).invariantSeparatorsPath
                out += Item(f, rel)
            }
        }
        require(out.any { it.file.isFile }) { "Nothing to pack: no files found" }
        return out
    }

    /**
     * Packs [sources] into [out]. [format] defaults to the extension of [out].
     * For "exe", [sfxStub] supplies the Windows extractor program; [title] and [runAfter]
     * (a file inside the archive to open after extracting) are optional.
     */
    fun pack(
        sources: List<File>, out: File, format: String? = null, level: Int = 6,
        sfxStub: (() -> InputStream)? = null, title: String? = null, runAfter: String? = null,
    ): String {
        val fmt = format?.lowercase()?.removePrefix(".") ?: formatOf(out.name)
            ?: throw IllegalArgumentException("Say which format: ${FORMATS.joinToString()} (or end the output name with one)")
        require(fmt in FORMATS) { "Can't pack $fmt. Formats: ${FORMATS.joinToString()}" }
        val skip = skipper(out)
        val list = items(sources, skip)
        out.parentFile?.mkdirs()
        val tmp = File(out.path + ".part")
        try {
            val files = when (fmt) {
                "zip" -> BufferedOutputStream(tmp.outputStream()).use { zip(list, it, level, null) }
                "7z" -> sevenZ(list, tmp, level)
                "tar" -> BufferedOutputStream(tmp.outputStream()).use { tar(list, it) }
                "tar.gz" -> GzipLevel(BufferedOutputStream(tmp.outputStream()), level).use { tar(list, it) }
                "iso" -> IsoWriter(out.nameWithoutExtension.take(32)).run { sources.forEach { add(it, skip = skip) }; write(tmp) }
                "exe" -> exe(list, tmp, level, sfxStub ?: error("The self-extracting .exe needs the extractor program, which this build doesn't include."), title, runAfter)
                else -> error("unreachable")
            }
            if (out.exists()) out.delete()
            check(tmp.renameTo(out)) { "Couldn't save ${out.name}" }
            return "Packed $files file${if (files == 1) "" else "s"} into ${out.name} ($fmt, ${human(out.length())}, from ${human(list.sumOf { if (it.file.isFile) it.file.length() else 0 })})."
        } finally {
            tmp.delete()
        }
    }

    private class GzipLevel(out: OutputStream, level: Int) : GZIPOutputStream(out, 1 shl 16) {
        init { def.setLevel(level.coerceIn(0, 9)) }
    }

    private fun zip(list: List<Item>, os: OutputStream, level: Int, comment: String?): Int {
        var files = 0
        ZipOutputStream(os).use { z ->
            z.setLevel(level.coerceIn(Deflater.NO_COMPRESSION, Deflater.BEST_COMPRESSION))
            comment?.let { z.setComment(it) }
            for (it in list) {
                val e = ZipEntry(if (it.file.isDirectory) it.path + "/" else it.path)
                e.time = it.file.lastModified()
                z.putNextEntry(e)
                if (it.file.isFile) { it.file.inputStream().use { input -> input.copyTo(z, 1 shl 16) }; files++ }
                z.closeEntry()
            }
        }
        return files
    }

    private fun sevenZ(list: List<Item>, out: File, level: Int): Int {
        var files = 0
        SevenZOutputFile(out).use { z ->
            z.setContentCompression(if (level == 0) SevenZMethod.COPY else SevenZMethod.LZMA2)
            for (it in list) {
                val e = SevenZArchiveEntry().apply {
                    name = it.path; isDirectory = it.file.isDirectory
                    setHasStream(it.file.isFile); lastModifiedDate = java.util.Date(it.file.lastModified())
                    // 7-Zip and others tell folders from files by these Windows attributes.
                    setHasWindowsAttributes(true); windowsAttributes = if (it.file.isDirectory) 0x10 else 0x20
                }
                z.putArchiveEntry(e)
                if (it.file.isFile) { it.file.inputStream().use { input -> z.write(input) }; files++ }
                z.closeArchiveEntry()
            }
        }
        return files
    }

    private fun tar(list: List<Item>, os: OutputStream): Int {
        var files = 0
        TarArchiveOutputStream(os).use { t ->
            t.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
            t.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)
            for (it in list) {
                val e = TarArchiveEntry(it.file, it.path)
                t.putArchiveEntry(e)
                if (it.file.isFile) { it.file.inputStream().use { input -> input.copyTo(t, 1 shl 16) }; files++ }
                t.closeArchiveEntry()
            }
            t.finish()
        }
        return files
    }

    /** Extractor program + zip + trailer (magic, zip offset, zip length). */
    private fun exe(list: List<Item>, out: File, level: Int, stub: () -> InputStream, title: String?, runAfter: String?): Int {
        runAfter?.let { r -> require(list.any { it.file.isFile && it.path == r.trimStart('/') }) { "run_after: $r isn't one of the packed files. Use its path inside the archive, e.g. ${list.first { it.file.isFile }.path}" } }
        val meta = JSONObject().put("title", title ?: out.nameWithoutExtension).apply { runAfter?.let { put("run", it.trimStart('/')) } }.toString()
        var files = 0
        val counting = CountingStream(BufferedOutputStream(out.outputStream(), 1 shl 16))
        counting.use { o ->
            stub().use { it.copyTo(o, 1 shl 16) }
            val start = counting.count
            files = zip(list, NoClose(o), level, meta)
            val len = counting.count - start
            o.write(SFX_MAGIC)
            o.write(ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putLong(start).putLong(len).array())
        }
        return files
    }

    private class CountingStream(private val o: OutputStream) : OutputStream() {
        var count = 0L
        override fun write(b: Int) { o.write(b); count++ }
        override fun write(b: ByteArray, off: Int, len: Int) { o.write(b, off, len); count += len }
        override fun flush() = o.flush()
        override fun close() = o.close()
    }

    private class NoClose(private val o: OutputStream) : OutputStream() {
        override fun write(b: Int) = o.write(b)
        override fun write(b: ByteArray, off: Int, len: Int) = o.write(b, off, len)
        override fun flush() = o.flush()
        override fun close() = o.flush()
    }

    /** The embedded zip of a self-extracting .exe made by [pack], as (offset, length), or null. */
    private fun sfxZip(f: File): Pair<Long, Long>? = RandomAccessFile(f, "r").use { r ->
        if (r.length() < 24) return null
        r.seek(r.length() - 24)
        val t = ByteArray(24); r.readFully(t)
        if (!t.copyOfRange(0, 8).contentEquals(SFX_MAGIC)) return null
        val b = ByteBuffer.wrap(t, 8, 16).order(ByteOrder.LITTLE_ENDIAN)
        b.long to b.long
    }

    // ---- Listing and unpacking ----

    /** A short listing of what's inside [archive]. */
    fun list(archive: File, max: Int = 300): String {
        val lines = mutableListOf<String>()
        var count = 0; var total = 0L
        each(archive) { name, dir, size, _ ->
            if (!dir) { count++; total += size }
            if (lines.size < max) lines += if (dir) "$name/" else "$name  (${human(size)})"
        }
        val more = if (lines.size >= max) "\n… (first $max entries shown)" else ""
        return "${archive.name}: $count file${if (count == 1) "" else "s"}, ${human(total)} unpacked\n" + lines.joinToString("\n") + more
    }

    /** Unpacks [archive] into [dest], refusing paths that would land outside it. */
    fun unpack(archive: File, dest: File): String {
        dest.mkdirs()
        val base = dest.canonicalFile
        var files = 0; var bytes = 0L
        each(archive) { name, dir, size, open ->
            val target = File(base, name).canonicalFile
            require(target.path.startsWith(base.path + File.separator)) { "Refused an unsafe path in the archive: $name" }
            if (dir) target.mkdirs()
            else {
                bytes += size
                require(bytes <= MAX_UNPACK_BYTES) { "Stopped: the archive unpacks to more than ${human(MAX_UNPACK_BYTES)}" }
                target.parentFile?.mkdirs()
                open().use { input -> target.outputStream().use { input.copyTo(it, 1 shl 16) } }
                files++
            }
        }
        return "Unpacked $files file${if (files == 1) "" else "s"} (${human(bytes)}) into ${dest.name}."
    }

    /** Calls [visit] for each entry: name, isDirectory, size, and a way to read it (only valid during the call). */
    private fun each(f: File, visit: (String, Boolean, Long, () -> InputStream) -> Unit) {
        require(f.isFile) { "No such file: ${f.path}" }
        var n = 0
        val guard: (String, Boolean, Long, () -> InputStream) -> Unit = { a, b, c, d ->
            require(++n <= MAX_ENTRIES) { "Too many entries (over $MAX_ENTRIES)" }
            visit(a.trimStart('/').removePrefix("./"), b, c, d)
        }
        when (val fmt = sniff(f)) {
            "zip" -> ZipFile(f).use { z -> for (e in z.entries()) guard(e.name.trimEnd('/'), e.isDirectory, e.size.coerceAtLeast(0)) { z.getInputStream(e) } }
            "exe" -> {
                val (off, len) = sfxZip(f) ?: throw IllegalArgumentException("${f.name} isn't a self-extracting archive made by Claude Dev")
                val tmp = File.createTempFile("sfx", ".zip", f.parentFile)
                try {
                    RandomAccessFile(f, "r").use { r ->
                        r.seek(off)
                        tmp.outputStream().use { o -> copyN(r, o, len) }
                    }
                    ZipFile(tmp).use { z -> for (e in z.entries()) guard(e.name.trimEnd('/'), e.isDirectory, e.size.coerceAtLeast(0)) { z.getInputStream(e) } }
                } finally { tmp.delete() }
            }
            "7z" -> SevenZFile.builder().setFile(f).get().use { z ->
                for (e: SevenZArchiveEntry in z.entries) {
                    guard(e.name, e.isDirectory, if (e.hasStream()) e.size else 0) { z.getInputStream(e) }
                }
            }
            "tar", "tar.gz" -> {
                val raw = BufferedInputStream(f.inputStream(), 1 shl 16)
                val s: InputStream = if (fmt == "tar.gz") GZIPInputStream(raw, 1 shl 16) else raw
                TarArchiveInputStream(s).use { t ->
                    while (true) {
                        val e = t.nextEntry ?: break
                        if (!e.isFile && !e.isDirectory) continue
                        guard(e.name.trimEnd('/'), e.isDirectory, e.size) { NoCloseIn(t) }
                    }
                }
            }
            "gz" -> guard(f.name.removeSuffix(".gz").removeSuffix(".GZ"), false, -1) { GZIPInputStream(f.inputStream(), 1 shl 16) }
            "iso" -> IsoReader(f).use { iso -> iso.walk { name, dir, size, open -> guard(name, dir, size, open) } }
            else -> throw IllegalArgumentException("${f.name}: unknown archive type. Supported: zip, 7z, tar, tar.gz, gz, iso, and .exe made by Claude Dev")
        }
    }

    private class NoCloseIn(private val i: InputStream) : InputStream() {
        override fun read() = i.read()
        override fun read(b: ByteArray, off: Int, len: Int) = i.read(b, off, len)
        override fun close() {}
    }

    /** Works out the type from the file's first bytes (falling back to the extension). */
    fun sniff(f: File): String? {
        val head = ByteArray(8)
        val n = f.inputStream().use { it.read(head) }
        fun starts(vararg b: Int) = n >= b.size && b.indices.all { head[it] == b[it].toByte() }
        return when {
            starts(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C) -> "7z"
            starts(0x4D, 0x5A) -> "exe"
            starts(0x50, 0x4B) -> "zip"
            starts(0x1F, 0x8B) -> if (f.name.lowercase().let { it.endsWith(".tar.gz") || it.endsWith(".tgz") } || looksLikeTarGz(f)) "tar.gz" else "gz"
            IsoReader.isIso(f) -> "iso"
            isTar(f) -> "tar"
            else -> formatOf(f.name)
        }
    }

    private fun looksLikeTarGz(f: File): Boolean = runCatching {
        GZIPInputStream(f.inputStream()).use { val b = ByteArray(512); var r = 0; while (r < 512) { val k = it.read(b, r, 512 - r); if (k < 0) break; r += k }; r == 512 && String(b, 257, 5, Charsets.US_ASCII) == "ustar" }
    }.getOrDefault(false)

    private fun isTar(f: File): Boolean = runCatching {
        RandomAccessFile(f, "r").use { r -> if (r.length() < 512) false else { r.seek(257); val b = ByteArray(5); r.readFully(b); String(b, Charsets.US_ASCII) == "ustar" } }
    }.getOrDefault(false)

    private fun copyN(r: RandomAccessFile, o: OutputStream, n: Long) {
        val buf = ByteArray(1 shl 16); var left = n
        while (left > 0) {
            val k = r.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (k < 0) break
            o.write(buf, 0, k); left -= k
        }
    }

    fun human(b: Long): String = when {
        b < 0 -> "? B"
        b < 1024 -> "$b B"
        b < 1 shl 20 -> "%.1f KB".format(b / 1024.0)
        b < 1 shl 30 -> "%.1f MB".format(b / 1048576.0)
        else -> "%.2f GB".format(b / 1073741824.0)
    }
}

/** Reads ISO 9660 images (preferring Joliet names when present). */
class IsoReader(f: File) : AutoCloseable {
    private val r = RandomAccessFile(f, "r")
    private var joliet = false
    private var rootLba = 0
    private var rootSize = 0

    init {
        var pvd: ByteArray? = null
        var svd: ByteArray? = null
        for (s in 16 until 64) {
            val b = sector(s)
            if (String(b, 1, 5, Charsets.US_ASCII) != "CD001") break
            when (b[0].toInt() and 0xFF) {
                1 -> if (pvd == null) pvd = b
                2 -> if (b[88] == '%'.code.toByte() && b[89] == '/'.code.toByte()) svd = b
                255 -> break
            }
        }
        val vd = svd ?: pvd ?: throw IllegalArgumentException("Not an ISO 9660 image")
        joliet = svd != null
        val root = ByteBuffer.wrap(vd, 156, 34).order(ByteOrder.LITTLE_ENDIAN)
        rootLba = root.getInt(158); rootSize = root.getInt(166)
    }

    private fun sector(n: Int): ByteArray = ByteArray(2048).also { r.seek(n * 2048L); r.readFully(it) }

    fun walk(visit: (String, Boolean, Long, () -> InputStream) -> Unit) = walkDir(rootLba, rootSize, "", visit, 0)

    private fun walkDir(lba: Int, size: Int, prefix: String, visit: (String, Boolean, Long, () -> InputStream) -> Unit, depth: Int) {
        require(depth < 64) { "ISO folders nest too deeply" }
        val data = ByteArray(size).also { r.seek(lba * 2048L); r.readFully(it) }
        var pos = 0
        while (pos < size) {
            val len = data[pos].toInt() and 0xFF
            if (len == 0) { pos = (pos / 2048 + 1) * 2048; continue }
            val b = ByteBuffer.wrap(data, pos, len).order(ByteOrder.LITTLE_ENDIAN)
            val extent = b.getInt(pos + 2); val dataLen = b.getInt(pos + 10).toLong() and 0xFFFFFFFFL
            val flags = data[pos + 25].toInt()
            val idLen = data[pos + 32].toInt() and 0xFF
            val id = data.copyOfRange(pos + 33, pos + 33 + idLen)
            pos += len
            if (idLen == 1 && (id[0].toInt() == 0 || id[0].toInt() == 1)) continue
            var name = if (joliet) String(id, Charsets.UTF_16BE) else String(id, Charsets.US_ASCII)
            name = name.substringBefore(';').removeSuffix(".")
            val path = prefix + name
            if (flags and 2 != 0) {
                visit(path, true, 0) { ByteArray(0).inputStream() }
                walkDir(extent, dataLen.toInt(), "$path/", visit, depth + 1)
            } else {
                visit(path, false, dataLen) { Section(r, extent * 2048L, dataLen) }
            }
        }
    }

    private class Section(private val r: RandomAccessFile, start: Long, private var left: Long) : InputStream() {
        private var pos = start
        override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xFF }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            r.seek(pos)
            val n = r.read(b, off, minOf(len.toLong(), left).toInt())
            if (n > 0) { pos += n; left -= n }
            return n
        }
    }

    override fun close() = r.close()

    companion object {
        fun isIso(f: File): Boolean = runCatching {
            RandomAccessFile(f, "r").use { r -> if (r.length() < 17 * 2048) false else { r.seek(16 * 2048L + 1); val b = ByteArray(5); r.readFully(b); String(b, Charsets.US_ASCII) == "CD001" } }
        }.getOrDefault(false)
    }
}
