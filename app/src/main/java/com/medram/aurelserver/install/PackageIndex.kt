package com.medram.aurelserver.install

import java.io.InputStream

/** One entry of a dependency list: a package name with an optional version condition. */
class Dep(val name: String, val op: String?, val version: String?) {
    fun accepts(v: String): Boolean {
        if (op == null || version == null) return true
        val c = DebVersion.compare(v, version)
        return when (op) {
            ">=" -> c >= 0
            "<=" -> c <= 0
            ">>", ">" -> c > 0
            "<<", "<" -> c < 0
            "=" -> c == 0
            else -> true
        }
    }
}

/** A package of a Termux (Debian format) index. [depends] is a list of "any of these" groups. */
class Pkg(
    val name: String,
    val version: String,
    val depends: List<List<Dep>>,
    val filename: String,
    val sha256: String,
    val size: Long,
)

/** Debian version ordering (epoch, upstream, revision), as dpkg does it. */
object DebVersion {
    fun compare(a: String, b: String): Int {
        val (ea, ra) = epoch(a)
        val (eb, rb) = epoch(b)
        if (ea != eb) return ea.compareTo(eb)
        val (ua, va) = split(ra)
        val (ub, vb) = split(rb)
        val c = part(ua, ub)
        return if (c != 0) c else part(va, vb)
    }

    private fun epoch(v: String): Pair<Long, String> {
        val i = v.indexOf(':')
        if (i > 0 && v.substring(0, i).all { it.isDigit() }) return v.substring(0, i).toLong() to v.substring(i + 1)
        return 0L to v
    }

    private fun split(v: String): Pair<String, String> {
        val i = v.lastIndexOf('-')
        return if (i < 0) v to "" else v.substring(0, i) to v.substring(i + 1)
    }

    private fun order(c: Char?): Int = when {
        c == null || c.isDigit() -> 0
        c == '~' -> -1
        c.isLetter() -> c.code
        else -> c.code + 256
    }

    private fun part(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length || j < b.length) {
            while ((i < a.length && !a[i].isDigit()) || (j < b.length && !b[j].isDigit())) {
                val ac = order(a.getOrNull(i))
                val bc = order(b.getOrNull(j))
                if (ac != bc) return ac - bc
                i++
                j++
            }
            while (i < a.length && a[i] == '0') i++
            while (j < b.length && b[j] == '0') j++
            var firstDiff = 0
            while (i < a.length && a[i].isDigit() && j < b.length && b[j].isDigit()) {
                if (firstDiff == 0) firstDiff = a[i] - b[j]
                i++
                j++
            }
            if (i < a.length && a[i].isDigit()) return 1
            if (j < b.length && b[j].isDigit()) return -1
            if (firstDiff != 0) return firstDiff
        }
        return 0
    }
}

object PackageIndex {
    private val DEP = Regex("""^\s*([^\s(:]+)(?::\w+)?\s*(?:\(\s*(>=|<=|>>|<<|=|>|<)\s*([^)\s]+)\s*\))?""")

    @JvmStatic
    fun parseDepends(s: String?): List<List<Dep>> {
        if (s.isNullOrBlank()) return emptyList()
        return s.split(',').mapNotNull { group ->
            group.split('|').mapNotNull { alt -> DEP.find(alt)?.let { Dep(it.groupValues[1], it.groupValues[2].ifEmpty { null }, it.groupValues[3].ifEmpty { null }) } }
                .takeIf { it.isNotEmpty() }
        }
    }

    /** Reads a Packages index. */
    @JvmStatic
    fun parse(input: InputStream): Map<String, Pkg> {
        val out = HashMap<String, Pkg>()
        var f = HashMap<String, String>()
        fun flush() {
            val n = f["Package"]
            val v = f["Version"]
            val fn = f["Filename"]
            if (n != null && v != null && fn != null) {
                out[n] = Pkg(n, v, parseDepends(f["Depends"]), fn, f["SHA256"] ?: "", f["Size"]?.toLongOrNull() ?: 0L)
            }
            f = HashMap()
        }
        input.bufferedReader(Charsets.UTF_8).forEachLine { line ->
            when {
                line.isEmpty() -> flush()
                line[0] == ' ' || line[0] == '\t' -> {}
                else -> {
                    val i = line.indexOf(": ")
                    if (i > 0) f[line.substring(0, i)] = line.substring(i + 2).trim()
                }
            }
        }
        flush()
        return out
    }

    /** Name to version of the packages installed according to a dpkg status file. */
    @JvmStatic
    fun parseStatus(input: InputStream): Map<String, String> {
        val out = HashMap<String, String>()
        var name: String? = null
        var version: String? = null
        var ok = true
        fun flush() {
            if (name != null && version != null && ok) out[name!!] = version!!
            name = null; version = null; ok = true
        }
        input.bufferedReader(Charsets.UTF_8).forEachLine { line ->
            when {
                line.isEmpty() -> flush()
                line.startsWith("Package: ") -> name = line.substring(9).trim()
                line.startsWith("Version: ") -> version = line.substring(9).trim()
                line.startsWith("Status: ") -> ok = line.contains("installed") && !line.contains("not-installed")
            }
        }
        flush()
        return out
    }
}

/** What to install: [install] in dependency order, [problems] for dependencies that could not be resolved. */
class Plan(val install: List<Pkg>, val problems: List<String>)

/**
 * Chooses the packages to download so that [roots] run at their newest version with the least change to what is
 * installed: a package that is already installed is left alone unless it is in [core] (always newest) or a
 * dependency demands a version it does not have.
 */
class Planner(
    private val index: Map<String, Pkg>,
    private val installed: Map<String, String>,
    private val core: Set<String>,
    private val accept: (Pkg) -> Boolean = { true },
) {
    private val planned = LinkedHashMap<String, Pkg>()
    private val problems = ArrayList<String>()

    fun plan(roots: List<String>): Plan {
        for (r in roots) add(r, force = false)
        return Plan(planned.values.toList(), problems.toList())
    }

    private fun add(name: String, force: Boolean) {
        if (name in planned) return
        val p = index[name]
        if (p == null) {
            problems.add("$name is not in the index")
            return
        }
        if (!accept(p)) {
            problems.add("$name ${p.version} is not accepted")
            return
        }
        val cur = installed[name]
        if (cur != null) {
            if (DebVersion.compare(cur, p.version) >= 0) return
            if (!force && name !in core) return
        }
        planned[name] = p
        for (group in p.depends) resolve(group, name)
    }

    private fun resolve(group: List<Dep>, owner: String) {
        for (d in group) if (planned[d.name]?.let { d.accepts(it.version) } == true) return
        for (d in group) {
            val iv = installed[d.name] ?: continue
            if (d.accepts(iv)) {
                if (d.name in core) add(d.name, force = false)
                return
            }
        }
        for (d in group) {
            val q = index[d.name] ?: continue
            if (d.accepts(q.version)) {
                add(d.name, force = true)
                if (d.name in planned) return
            }
        }
        problems.add("$owner needs " + group.joinToString(" | ") { it.name } + " (not available)")
    }
}
