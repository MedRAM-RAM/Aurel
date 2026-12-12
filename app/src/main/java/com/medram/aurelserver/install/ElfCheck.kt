package com.medram.aurelserver.install

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Reads the shared libraries a 64-bit little-endian ELF file asks for (DT_NEEDED), without running it. */
object ElfCheck {
    private const val PT_LOAD = 1
    private const val PT_DYNAMIC = 2
    private const val DT_NEEDED = 1L
    private const val DT_STRTAB = 5L

    /** The needed library names, or null when [f] is not a 64-bit little-endian ELF file. */
    @JvmStatic
    fun needed(f: File): List<String>? {
        if (!f.isFile || f.length() < 64) return null
        RandomAccessFile(f, "r").use { raf ->
            val head = ByteArray(64)
            raf.readFully(head)
            if (head[0] != 0x7f.toByte() || head[1] != 'E'.code.toByte() || head[2] != 'L'.code.toByte() || head[3] != 'F'.code.toByte()) return null
            if (head[4].toInt() != 2 || head[5].toInt() != 1) return null
            val h = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
            val phoff = h.getLong(32)
            val phentsize = h.getShort(54).toInt() and 0xffff
            val phnum = h.getShort(56).toInt() and 0xffff
            class Seg(val type: Int, val off: Long, val vaddr: Long, val filesz: Long)
            val segs = ArrayList<Seg>()
            for (i in 0 until phnum) {
                val b = ByteArray(56)
                raf.seek(phoff + i.toLong() * phentsize)
                raf.readFully(b)
                val p = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
                segs.add(Seg(p.getInt(0), p.getLong(8), p.getLong(16), p.getLong(32)))
            }
            val dyn = segs.firstOrNull { it.type == PT_DYNAMIC } ?: return emptyList()
            val buf = ByteArray(dyn.filesz.toInt().coerceIn(0, 1 shl 20))
            raf.seek(dyn.off)
            raf.readFully(buf)
            val d = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
            val names = ArrayList<Long>()
            var strtab = -1L
            var pos = 0
            while (pos + 16 <= buf.size) {
                val tag = d.getLong(pos)
                val value = d.getLong(pos + 8)
                if (tag == 0L) break
                if (tag == DT_NEEDED) names.add(value)
                if (tag == DT_STRTAB) strtab = value
                pos += 16
            }
            if (strtab < 0 || names.isEmpty()) return emptyList()
            val load = segs.firstOrNull { it.type == PT_LOAD && strtab >= it.vaddr && strtab < it.vaddr + it.filesz } ?: return emptyList()
            val strOff = load.off + (strtab - load.vaddr)
            return names.map { n ->
                raf.seek(strOff + n)
                val sb = StringBuilder()
                while (sb.length < 512) {
                    val c = raf.read()
                    if (c <= 0) break
                    sb.append(c.toChar())
                }
                sb.toString()
            }
        }
    }

    /** The needed libraries of [f] that none of [dirs] has (an empty list when all are found or [f] is not an ELF file). */
    @JvmStatic
    fun unresolved(f: File, dirs: List<File>): List<String> =
        (needed(f) ?: emptyList()).filter { lib -> dirs.none { File(it, lib).exists() } }
}
