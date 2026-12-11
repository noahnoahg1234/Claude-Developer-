package com.claudedev.app.packer

import java.io.BufferedOutputStream
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Calendar
import java.util.TimeZone

/**
 * Writes an ISO 9660 disc image with Joliet names, so Windows, macOS and Linux all show
 * the original long file names. Plain ISO 9660 names are kept for older readers.
 */
class IsoWriter(private val volumeId: String) {

    private class Node(val name: String, val file: File?, val parent: Node?) {
        val children = mutableListOf<Node>()
        val isDir get() = file == null || file.isDirectory
        val size: Long get() = file?.takeIf { it.isFile }?.length() ?: 0
        var isoName = ""
        var jolietName = ""
        // Per tree (0 = ISO 9660, 1 = Joliet): directory extent and size.
        val dirLba = IntArray(2); val dirSize = IntArray(2)
        var fileLba = 0
        val number = IntArray(2)
    }

    private val root = Node("", null, null)
    private val now = Calendar.getInstance(TimeZone.getTimeZone("UTC"))

    /** Adds a file or a whole folder at [path] inside the image ("" = top level). */
    fun add(src: File, path: String = "", skip: (File) -> Boolean = { false }) {
        var dir = root
        path.split('/').filter { it.isNotEmpty() }.forEach { part -> dir = childDir(dir, part) }
        if (src.isDirectory) {
            val d = childDir(dir, src.name)
            src.listFiles()?.sortedBy { it.name }?.forEach { addInto(d, it, skip) }
        } else addInto(dir, src, skip)
    }

    private fun childDir(dir: Node, name: String): Node =
        dir.children.firstOrNull { it.isDir && it.name == name } ?: Node(name, null, dir).also { dir.children += it }

    private fun addInto(dir: Node, f: File, skip: (File) -> Boolean) {
        if (skip(f)) return
        if (f.isDirectory) {
            val d = childDir(dir, f.name)
            f.listFiles()?.sortedBy { it.name }?.forEach { addInto(d, it, skip) }
        } else {
            require(f.length() < 0xFFFFFFFFL) { "${f.name} is 4 GB or larger, too big for an ISO file entry" }
            dir.children.removeAll { !it.isDir && it.name == f.name }
            dir.children += Node(f.name, f, dir)
        }
    }

    // ---- Names ----

    private fun assignNames(dir: Node) {
        val usedIso = HashSet<String>(); val usedJ = HashSet<String>()
        for (c in dir.children) {
            c.isoName = unique(isoName(c), usedIso, c.isDir)
            c.jolietName = unique(c.name.take(if (c.isDir) 64 else 62), usedJ, c.isDir)
            if (c.isDir) assignNames(c)
        }
    }

    private fun isoName(n: Node): String {
        fun clean(s: String) = s.uppercase().map { if (it in 'A'..'Z' || it in '0'..'9' || it == '_') it else '_' }.joinToString("")
        if (n.isDir) return clean(n.name).take(31).ifEmpty { "DIR" }
        val dot = n.name.lastIndexOf('.')
        val base = clean(if (dot > 0) n.name.substring(0, dot) else n.name).ifEmpty { "FILE" }
        val ext = if (dot > 0) clean(n.name.substring(dot + 1)).take(8) else ""
        return base.take(30 - ext.length - 1) + "." + ext
    }

    private fun unique(name: String, used: MutableSet<String>, dir: Boolean): String {
        var n = name; var i = 1
        while (!used.add(n.uppercase())) {
            val tag = "~${i++}"
            n = if (dir || !name.contains('.')) name.take(name.length.coerceAtMost(28)) + tag
            else name.substringBeforeLast('.').take(24) + tag + "." + name.substringAfterLast('.')
        }
        return n
    }

    private fun idBytes(n: Node, tree: Int): ByteArray {
        val id = if (tree == 0) n.isoName + if (n.isDir) "" else ";1" else n.jolietName + if (n.isDir) "" else ";1"
        return if (tree == 0) id.toByteArray(Charsets.US_ASCII) else id.toByteArray(Charsets.UTF_16BE)
    }

    private fun sorted(dir: Node, tree: Int) = dir.children.sortedWith(compareBy { if (tree == 0) it.isoName else it.jolietName })

    // ---- Layout ----

    /** Breadth-first, ordered by parent then name: the path table order for one tree. */
    private fun dirs(tree: Int): List<Node> {
        val out = mutableListOf(root)
        var i = 0
        while (i < out.size) { out += sorted(out[i], tree).filter { it.isDir }; i++ }
        out.forEachIndexed { idx, d -> d.number[tree] = idx + 1 }
        return out
    }

    private fun recordLen(idLen: Int) = 33 + idLen + if (idLen % 2 == 0) 1 else 0

    private fun dirBytes(dir: Node, tree: Int): Int {
        var used = 0; var size = 0
        val lens = listOf(recordLen(1), recordLen(1)) + sorted(dir, tree).map { recordLen(idBytes(it, tree).size) }
        for (l in lens) {
            if (used + l > SECTOR) { size += SECTOR; used = 0 }
            used += l
        }
        return size + SECTOR
    }

    private fun pathTableSize(dirs: List<Node>, tree: Int) = dirs.sumOf {
        val len = if (it === root) 1 else idBytes(it, tree).size
        8 + len + (len % 2)
    }

    private fun sectors(bytes: Long) = ((bytes + SECTOR - 1) / SECTOR).toInt()

    /** Writes the image to [out]. Returns the number of files written. */
    fun write(out: File): Int {
        assignNames(root)
        val order = Array(2) { dirs(it) }
        val dirs = order[0]
        val files = mutableListOf<Node>()
        fun collect(d: Node) { sorted(d, 0).forEach { if (it.isDir) collect(it) else files += it } }
        collect(root)

        val pt = IntArray(2) { pathTableSize(order[it], it) }
        var lba = 19 // 16 system area + PVD + Joliet SVD + terminator
        val ptLba = Array(2) { IntArray(2) }
        for (t in 0..1) for (e in 0..1) { ptLba[t][e] = lba; lba += sectors(pt[t].toLong()) }
        for (t in 0..1) for (d in dirs) { d.dirSize[t] = dirBytes(d, t); d.dirLba[t] = lba; lba += d.dirSize[t] / SECTOR }
        for (f in files) { f.fileLba = if (f.size == 0L) 0 else lba; lba += sectors(f.size) }
        val total = lba

        BufferedOutputStream(out.outputStream(), 1 shl 16).use { o ->
            o.write(ByteArray(16 * SECTOR))
            o.write(volumeDescriptor(1, total, pt[0], ptLba[0]))
            o.write(volumeDescriptor(2, total, pt[1], ptLba[1]))
            o.write(ByteArray(SECTOR).also { it[0] = 255.toByte(); "CD001".toByteArray().copyInto(it, 1); it[6] = 1 })
            for (t in 0..1) {
                writePadded(o, pathTable(order[t], t, ByteOrder.LITTLE_ENDIAN))
                writePadded(o, pathTable(order[t], t, ByteOrder.BIG_ENDIAN))
            }
            for (t in 0..1) for (d in dirs) o.write(directory(d, t))
            val buf = ByteArray(1 shl 16)
            for (f in files) {
                var left = f.size
                f.file!!.inputStream().use { input ->
                    while (left > 0) {
                        val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                        if (n < 0) error("${f.name} changed while packing")
                        o.write(buf, 0, n); left -= n
                    }
                }
                val pad = (SECTOR - (f.size % SECTOR).toInt()) % SECTOR
                if (pad > 0) o.write(ByteArray(pad))
            }
        }
        return files.size
    }

    private fun writePadded(o: OutputStream, b: ByteArray) {
        o.write(b)
        val pad = (SECTOR - b.size % SECTOR) % SECTOR
        if (pad > 0) o.write(ByteArray(pad))
    }

    // ---- Structures ----

    private fun ByteBuffer.both32(v: Int) { order(ByteOrder.LITTLE_ENDIAN); putInt(v); order(ByteOrder.BIG_ENDIAN); putInt(v) }
    private fun ByteBuffer.both16(v: Int) { order(ByteOrder.LITTLE_ENDIAN); putShort(v.toShort()); order(ByteOrder.BIG_ENDIAN); putShort(v.toShort()) }

    private fun record(id: ByteArray, lba: Int, size: Int, dir: Boolean): ByteArray {
        val len = recordLen(id.size)
        val b = ByteBuffer.allocate(len)
        b.put(len.toByte()); b.put(0)
        b.both32(lba); b.both32(size)
        b.put(recDate())
        b.put(if (dir) 2 else 0); b.put(0); b.put(0)
        b.both16(1)
        b.put(id.size.toByte()); b.put(id)
        return b.array()
    }

    private fun directory(d: Node, tree: Int): ByteArray {
        val out = ByteArray(d.dirSize[tree])
        var pos = 0
        val parent = d.parent ?: d
        val recs = listOf(record(byteArrayOf(0), d.dirLba[tree], d.dirSize[tree], true),
            record(byteArrayOf(1), parent.dirLba[tree], parent.dirSize[tree], true)) +
            sorted(d, tree).map { c ->
                if (c.isDir) record(idBytes(c, tree), c.dirLba[tree], c.dirSize[tree], true)
                else record(idBytes(c, tree), c.fileLba, c.size.toInt(), false)
            }
        for (r in recs) {
            if (pos % SECTOR + r.size > SECTOR) pos = (pos / SECTOR + 1) * SECTOR
            r.copyInto(out, pos); pos += r.size
        }
        return out
    }

    private fun pathTable(dirs: List<Node>, tree: Int, order: ByteOrder): ByteArray {
        val b = ByteBuffer.allocate(pathTableSize(dirs, tree)).order(order)
        for (d in dirs) {
            val id = if (d === root) byteArrayOf(0) else idBytes(d, tree)
            b.put(id.size.toByte()); b.put(0)
            b.putInt(d.dirLba[tree]); b.putShort((d.parent ?: d).number[tree].toShort())
            b.put(id); if (id.size % 2 == 1) b.put(0)
        }
        return b.array()
    }

    private fun text(s: String, len: Int, joliet: Boolean): ByteArray {
        val out = ByteArray(len)
        if (joliet) {
            for (i in 0 until len / 2) { out[i * 2] = 0; out[i * 2 + 1] = ' '.code.toByte() }
            s.take(len / 2).toByteArray(Charsets.UTF_16BE).copyInto(out)
        } else {
            out.fill(' '.code.toByte())
            s.take(len).toByteArray(Charsets.US_ASCII).copyInto(out)
        }
        return out
    }

    private fun volumeDescriptor(type: Int, total: Int, ptSize: Int, ptLba: IntArray): ByteArray {
        val j = type == 2
        val tree = if (j) 1 else 0
        val b = ByteBuffer.allocate(SECTOR)
        b.put(type.toByte()); b.put("CD001".toByteArray()); b.put(1); b.put(0)
        b.put(text("", 32, j))
        val vid = if (j) volumeId else volumeId.uppercase().map { if (it in 'A'..'Z' || it in '0'..'9') it else '_' }.joinToString("")
        b.put(text(vid, 32, j))
        b.put(ByteArray(8))
        b.both32(total)
        b.put(ByteArray(32).also { if (j) { it[0] = '%'.code.toByte(); it[1] = '/'.code.toByte(); it[2] = 'E'.code.toByte() } })
        b.both16(1); b.both16(1); b.both16(SECTOR)
        b.both32(ptSize)
        b.order(ByteOrder.LITTLE_ENDIAN); b.putInt(ptLba[0]); b.putInt(0)
        b.order(ByteOrder.BIG_ENDIAN); b.putInt(ptLba[1]); b.putInt(0)
        b.put(record(byteArrayOf(0), root.dirLba[tree], root.dirSize[tree], true))
        b.put(text("", 128, j)); b.put(text("", 128, j)); b.put(text("CLAUDE DEV", 128, j)); b.put(text("CLAUDE DEV", 128, j))
        b.put(text("", 37, j)); b.put(text("", 37, j)); b.put(text("", 37, j))
        val d = volDate()
        b.put(d); b.put(d); b.put(ByteArray(16) { '0'.code.toByte() } + 0.toByte()); b.put(ByteArray(16) { '0'.code.toByte() } + 0.toByte())
        b.put(1)
        return b.array()
    }

    private fun recDate() = byteArrayOf(
        (now.get(Calendar.YEAR) - 1900).toByte(), (now.get(Calendar.MONTH) + 1).toByte(), now.get(Calendar.DAY_OF_MONTH).toByte(),
        now.get(Calendar.HOUR_OF_DAY).toByte(), now.get(Calendar.MINUTE).toByte(), now.get(Calendar.SECOND).toByte(), 0)

    private fun volDate(): ByteArray = (String.format(java.util.Locale.US, "%04d%02d%02d%02d%02d%02d00",
        now.get(Calendar.YEAR), now.get(Calendar.MONTH) + 1, now.get(Calendar.DAY_OF_MONTH),
        now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE), now.get(Calendar.SECOND)).toByteArray() + 0.toByte())

    companion object { const val SECTOR = 2048 }
}
