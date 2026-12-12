package com.medram.aurelserver.install

import android.content.Context
import android.system.Os
import android.util.Log
import com.medram.aurelserver.JellyfinBootstrapper
import com.medram.aurelserver.util.Files
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/**
 * Brings Jellyfin, FFmpeg and .NET of the bundled runtime up to the newest Termux packages of the same Jellyfin
 * series. Every step is checked (SHA-256 of each .deb, a start of ffmpeg and dotnet afterwards) and the whole change
 * is undone when anything fails, so the bundled runtime keeps working.
 */
object RuntimePackages {
    private const val TAG = "RuntimePackages"
    private const val JELLYFIN_MAJOR = 12
    private const val PREF = "aurel_runtime"
    private const val KEY_DISABLED = "latest_disabled"
    private val ROOTS = listOf("jellyfin-server")
    val CORE = setOf(
        "jellyfin-server", "jellyfin-ffmpeg", "dotnet-runtime-10.0", "aspnetcore-runtime-10.0",
        "dotnet-hostfxr-10.0", "dotnet-host-10.0",
    )
    private val REPLACE_DIRS = listOf("lib/jellyfin", "opt/jellyfin")

    fun interface Progress { fun onProgress(message: String, percent: Int) }

    @JvmStatic
    fun isDisabled(c: Context): Boolean = c.getSharedPreferences(PREF, Context.MODE_PRIVATE).getBoolean(KEY_DISABLED, false)

    @JvmStatic
    fun setDisabled(c: Context, v: Boolean) {
        c.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putBoolean(KEY_DISABLED, v).apply()
    }

    private fun versionOk(p: Pkg): Boolean =
        p.name != "jellyfin-server" || p.version.substringAfter(':').substringBefore('.').toIntOrNull() == JELLYFIN_MAJOR

    private fun ownFile(prefix: File) = File(prefix, "var/lib/aurel/packages.json")

    @JvmStatic
    fun installedVersions(prefix: File): Map<String, String> {
        val out = HashMap<String, String>()
        val status = File(prefix, "var/lib/dpkg/status")
        if (status.isFile) runCatching { status.inputStream().use { out.putAll(PackageIndex.parseStatus(it)) } }
        val own = ownFile(prefix)
        if (own.isFile) runCatching {
            val o = JSONObject(own.readText())
            for (k in o.keys()) out[k] = o.getString(k)
        }
        return out
    }

    private fun saveVersions(prefix: File, pkgs: List<Pkg>) {
        val f = ownFile(prefix)
        val o = JSONObject()
        if (f.isFile) runCatching { val old = JSONObject(f.readText()); for (k in old.keys()) o.put(k, old.getString(k)) }
        for (p in pkgs) o.put(p.name, p.version)
        f.parentFile?.mkdirs()
        f.writeText(o.toString())
    }

    internal fun fetchIndex(): Map<String, Pkg>? {
        for (mirror in TermuxPackages.MIRRORS) {
            val url = mirror + "dists/stable/main/binary-aarch64/Packages.gz"
            try {
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 15000
                conn.readTimeout = 60000
                conn.setRequestProperty("User-Agent", "Aurel-Server")
                if (conn.responseCode != 200) { conn.disconnect(); continue }
                val idx = GZIPInputStream(BufferedInputStream(conn.inputStream, 65536)).use { PackageIndex.parse(it) }
                if (idx.containsKey("jellyfin-server")) return idx
            } catch (t: Throwable) {
                Log.w(TAG, "Index from $url failed: " + t.message)
            }
        }
        return null
    }

    private fun download(p: Pkg, dest: File, cb: Downloader.Callback): Boolean {
        for (mirror in TermuxPackages.MIRRORS) {
            try {
                dest.delete()
                Downloader.download(mirror + p.filename, dest, cb)
                if (!TermuxPackages.isArArchive(dest)) continue
                if (p.sha256.isNotEmpty() && !JellyfinBootstrapper.sha256(dest).equals(p.sha256, true)) continue
                return true
            } catch (t: Throwable) {
                if (cb.isCancelled()) return false
                Log.w(TAG, "Download of ${p.name} from $mirror failed: " + t.message)
            }
        }
        return false
    }

    private fun env(context: Context, prefix: File): Map<String, String> = mapOf(
        "PREFIX" to prefix.absolutePath,
        "HOME" to File(prefix.parentFile, "home").absolutePath,
        "DOTNET_ROOT" to File(prefix, "lib/dotnet").absolutePath,
        "DOTNET_ROLL_FORWARD" to "Major",
        "DOTNET_CLI_TELEMETRY_OPTOUT" to "1",
        "LD_LIBRARY_PATH" to listOf(File(prefix, "opt/jellyfin/lib"), File(prefix, "lib"), File(context.applicationInfo.nativeLibraryDir))
            .joinToString(":") { it.absolutePath },
    )

    private fun run(context: Context, prefix: File, vararg cmd: String): String? = try {
        val pb = ProcessBuilder(*cmd).redirectErrorStream(true)
        pb.environment().putAll(env(context, prefix))
        val p = pb.start()
        val text = p.inputStream.bufferedReader().readText()
        if (!p.waitFor(30, TimeUnit.SECONDS)) { p.destroyForcibly(); null } else if (p.exitValue() == 0) text else null
    } catch (t: Throwable) { null }

    private fun validate(context: Context, prefix: File): String? {
        val need = listOf("lib/jellyfin/jellyfin.dll", "lib/dotnet/dotnet", "opt/jellyfin/bin/ffmpeg")
        for (r in need) if (!File(prefix, r).exists()) return "missing $r"
        val fx = File(prefix, "lib/dotnet/shared/Microsoft.NETCore.App")
        if (fx.listFiles()?.any { File(it, "System.Private.CoreLib.dll").exists() } != true) return "missing .NET runtime"
        val asp = File(prefix, "lib/dotnet/shared/Microsoft.AspNetCore.App")
        if (asp.listFiles()?.any { File(it, "Microsoft.AspNetCore.dll").exists() } != true) return "missing ASP.NET runtime"
        for (b in listOf("lib/dotnet/dotnet", "opt/jellyfin/bin/ffmpeg", "opt/jellyfin/bin/ffprobe")) {
            val f = File(prefix, b)
            if (f.exists()) runCatching { Os.chmod(f.absolutePath, "755".toInt(8)) }
        }
        val dirs = listOf(File(prefix, "opt/jellyfin/lib"), File(prefix, "lib"), File(context.applicationInfo.nativeLibraryDir))
        val ffmpegMissing = ElfCheck.unresolved(File(prefix, "opt/jellyfin/bin/ffmpeg"), dirs)
        if (ffmpegMissing.isNotEmpty()) return "ffmpeg needs " + ffmpegMissing.joinToString()
        if (run(context, prefix, File(prefix, "opt/jellyfin/bin/ffmpeg").absolutePath, "-version") == null) return "ffmpeg does not start"
        val rt = run(context, prefix, File(prefix, "lib/dotnet/dotnet").absolutePath, "--list-runtimes")
        if (rt == null || !rt.contains("Microsoft.NETCore.App")) return "dotnet does not start"
        return null
    }

    /** True when the runtime now runs the newest packages; false when nothing changed (or a failure was undone). */
    @JvmStatic
    fun updateToLatest(context: Context, prefix: File, cancelled: () -> Boolean, progress: Progress): Boolean {
        val work = File(prefix.parentFile, ".runtime_update")
        var journal: StagedInstall.Journal? = null
        try {
            progress.onProgress("Checking the latest Jellyfin, .NET and FFmpeg...", 0)
            val index = fetchIndex() ?: run { Log.w(TAG, "No index, bundled runtime kept"); return false }
            val plan = Planner(index, installedVersions(prefix), CORE, ::versionOk).plan(ROOTS)
            plan.problems.forEach { Log.w(TAG, "Plan: $it") }
            if (plan.install.none { it.name == "jellyfin-server" }) return false
            Files.deleteRecursively(work)
            val stage = File(work, "stage").also { it.mkdirs() }
            val backup = File(work, "backup")
            val debs = File(context.cacheDir, "runtime-debs").also { it.mkdirs() }
            val total = plan.install.sumOf { it.size }.coerceAtLeast(1L)
            var done = 0L
            for (p in plan.install) {
                val deb = File(debs, p.filename.substringAfterLast('/'))
                val base = done
                val cb = object : Downloader.Callback {
                    override fun onProgress(currentBytes: Long, totalBytes: Long, speedKbps: Double) {
                        progress.onProgress("Downloading ${p.name} ${p.version}", (5 + (base + currentBytes) * 70 / total).toInt().coerceAtMost(75))
                    }
                    override fun isCancelled() = cancelled()
                }
                if (!download(p, deb, cb)) { Log.w(TAG, "Could not download ${p.name}"); return false }
                done += p.size
            }
            progress.onProgress("Installing the new packages...", 80)
            for (p in plan.install) Archives.extractDeb(File(debs, p.filename.substringAfterLast('/')), stage)
            journal = StagedInstall.commit(stage, prefix, backup, REPLACE_DIRS)
            File(prefix, "lib/jellyfin/.version_12_4_0_patched").createNewFile()
            progress.onProgress("Testing the new runtime...", 90)
            val err = validate(context, prefix)
            if (err != null) {
                Log.w(TAG, "New runtime rejected: $err")
                StagedInstall.rollback(journal)
                journal = null
                return false
            }
            saveVersions(prefix, plan.install)
            plan.install.forEach { File(debs, it.filename.substringAfterLast('/')).delete() }
            Log.i(TAG, "Runtime updated: " + plan.install.joinToString { it.name + " " + it.version })
            return true
        } catch (t: Throwable) {
            Log.w(TAG, "Runtime update failed: " + t.message)
            journal?.let { runCatching { StagedInstall.rollback(it) } }
            return false
        } finally {
            runCatching { Files.deleteRecursively(work) }
        }
    }
}
