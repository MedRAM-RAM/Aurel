package com.medram.aurelserver.install

import android.app.Activity
import android.content.Context
import android.system.Os
import android.util.Log
import android.widget.Toast
import com.medram.aurelserver.BackupRestoreManager
import com.medram.aurelserver.I18n
import com.medram.aurelserver.model.ManagedService
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.services.QBit
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.ServiceLooks
import com.medram.aurelserver.ui.setup.SetupChecks
import com.medram.aurelserver.util.Files
import com.termux.shared.termux.TermuxConstants
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Installs the companion services: Transmission from Termux packages, Radarr / Sonarr / Prowlarr from their
 * linux-arm64 builds, adapted to run on the bundled .NET runtime.
 */
object ServiceInstaller {
    private const val TAG = "ServiceInstaller"

    /** Native libraries in the Servarr builds that are linked against glibc: the bundled runtime's own are used. */
    private val GLIBC_LIBS = listOf(
        "libcoreclr.so", "libhostpolicy.so", "libhostfxr.so",
        "libclrjit.so", "libclrgc.so", "libclrgcexp.so", "libcoreclrtraceptprovider.so",
        "libmscordaccore.so", "libmscordbi.so", "libMono.Unix.so",
        "libSystem.Native.so", "libSystem.Globalization.Native.so",
        "libSystem.IO.Compression.Native.so", "libSystem.Net.Security.Native.so",
        "libSystem.Security.Cryptography.Native.OpenSsl.so",
    )

    internal val TRANSMISSION_DEPS = listOf("libc++", "libpsl", "libidn2", "libevent", "miniupnpc", "natpmpc", "transmission")

    private val MINIMAL_RUNTIME_CONFIG = """
        {
          "runtimeOptions": {
            "tfm": "net10.0",
            "rollForward": "Major",
            "frameworks": [
              {
                "name": "Microsoft.NETCore.App",
                "version": "10.0.0"
              },
              {
                "name": "Microsoft.AspNetCore.App",
                "version": "10.0.0"
              }
            ],
            "configProperties": {
              "System.GC.Server": false,
              "System.Reflection.Metadata.MetadataUpdater.IsSupported": false,
              "System.Reflection.NullabilityInfoContext.IsSupported": true,
              "System.Runtime.Serialization.EnableUnsafeBinaryFormatterSerialization": false
            }
          }
        }
    """.trimIndent() + "\n"

    internal fun downloadUrl(id: String): String? = when (id) {
        "sonarr" -> "https://services.sonarr.tv/v1/download/main/latest?version=4&os=linux&arch=arm64"
        "prowlarr" -> "https://prowlarr.servarr.com/v1/update/master/updatefile?os=linux&runtime=netcore&arch=arm64"
        "radarr" -> "https://radarr.servarr.com/v1/update/master/updatefile?os=linux&runtime=netcore&arch=arm64"
        else -> null
    }

    /** The same build from GitHub, when the project's own update server does not answer. */
    internal fun gitHubFallbackUrl(id: String): String? = when (id) {
        "radarr" -> Downloader.gitHubAssetUrl("Radarr/Radarr", "linux-core-arm64.tar.gz")
        "sonarr" -> Downloader.gitHubAssetUrl("Sonarr/Sonarr", "linux-arm64.tar.gz")
        "prowlarr" -> Downloader.gitHubAssetUrl("Prowlarr/Prowlarr", "linux-core-arm64.tar.gz")
        else -> null
    }

    private fun checkCancel(progress: InstallProgress?) {
        if (progress?.isCancelled == true) throw InterruptedException("Installation cancelled")
    }

    private fun executable(f: File) {
        if (!f.exists()) return
        f.setReadable(true, false)
        f.setExecutable(true, false)
        runCatching { Os.chmod(f.absolutePath, "755".toInt(8)) }
    }

    /** Installs one service on the calling (background) thread. */
    @JvmStatic
    @Throws(Exception::class)
    fun install(context: Context, svc: ManagedService, progress: InstallProgress?) {
        checkCancel(progress)
        val prefix = TermuxConstants.TERMUX_PREFIX_DIR
        val servicesDir = File(TermuxConstants.TERMUX_HOME_DIR, "services").apply { mkdirs() }
        val id = svc.id.lowercase(Locale.ROOT)
        val msm = MediaServiceManager.getInstance(context)

        if (id == "transmission") {
            // The download slot installs the client it is set to; the other one is installed with installClient.
            installClient(context, QBit.enabled(context), progress)
            svc.reconcileInstalledState()
            return
        }

        // Servarr applications (.NET ARM64): Radarr, Sonarr, Prowlarr
        if (downloadUrl(id) == null) return
        checkCancel(progress)
        // the address and SHA-256 of the newest build come from the project's release service; a file that does
        // not match is deleted and never unpacked
        progress?.setMessage(F.tf("Looking for the newest {0}…", svc.displayName))
        val release = ServiceChecksums.resolve(id)
        checkCancel(progress)
        val step = F.tf("Downloading {0}…", svc.displayName)
        progress?.setMessage(step)
        val tar = File(context.cacheDir, "$id.tar.gz")
        val cb = object : Downloader.Callback {
            override fun onProgress(currentBytes: Long, totalBytes: Long, speedKbps: Double) {
                progress?.updateDownloadProgress(step, currentBytes, totalBytes, speedKbps)
            }
            override fun isCancelled() = progress?.isCancelled == true
        }
        Downloader.download(release.url, tar, cb)
        if (progress?.isCancelled == true) {
            tar.delete()
            throw InterruptedException("Installation cancelled")
        }
        progress?.setMessage(F.tf("Checking {0}…", svc.displayName))
        ServiceChecksums.verify(tar, release.sha256)
        Log.i(TAG, "${svc.id} ${release.version}: checksum verified")

        progress?.setStep(F.tf("Unpacking {0}…", svc.displayName), "")
        val targetDir = File(servicesDir, id)
        val capName = id.replaceFirstChar { it.uppercaseChar() }
        Files.deleteRecursively(targetDir)
        Files.deleteRecursively(File(servicesDir, capName))
        servicesDir.listFiles()?.filter { it.isDirectory && it.name.equals(id, ignoreCase = true) }?.forEach { Files.deleteRecursively(it) }

        Archives.extractTarGz(tar, servicesDir)
        tar.delete()

        // the archive's folder is "Radarr" (or similar): rename it to the lower-case id
        servicesDir.listFiles()?.firstOrNull { it.isDirectory && it.name.equals(id, ignoreCase = true) && it != targetDir }?.let { f ->
            if (!f.renameTo(targetDir)) {
                try {
                    BackupRestoreManager.copyDirectory(f, targetDir)
                    Files.deleteRecursively(f)
                } catch (t: Throwable) {
                    Log.w(TAG, "Directory fallback copy failed: " + t.message)
                }
            }
        }

        val expected = svc.manifest.executableOrDllPath
        val dll = listOf(File(expected), File(targetDir, "$capName.dll"), File(targetDir, "$id.dll")).firstOrNull { it.exists() }
            ?: findDll(targetDir, id)
            ?: throw IllegalStateException("Service binary not found after extraction: $expected")
        prepareForBundledRuntime(context, dll, prefix)

        msm.ensureServiceConfigSanitized(id)
        msm.autoWireStack(null)
        svc.reconcileInstalledState()
    }

    /** Makes a Servarr build run on the bundled runtime instead of its own glibc one. */
    private fun prepareForBundledRuntime(context: Context, dll: File, prefix: File) {
        val dir = dll.parentFile ?: return
        val base = dll.name.substringBeforeLast('.')

        // without deps.json the host does not insist on the app's own native assets
        val deps = File(dir, "$base.deps.json")
        val depsBak = File(dir, "$base.deps.json.bak")
        if (deps.exists()) {
            if (!depsBak.exists()) deps.renameTo(depsBak) else deps.delete()
        }
        GLIBC_LIBS.forEach { File(dir, it).delete() }

        val prefixSqlite = File(prefix, "lib/libe_sqlite3.so")
        val sqlite = File(dir, "libe_sqlite3.so")
        if (prefixSqlite.exists()) runCatching { Files.copy(prefixSqlite, sqlite) }
        executable(sqlite)

        val prefixMono = File(prefix, "lib/libMonoPosixHelper.so")
        if (!prefixMono.exists()) {
            runCatching {
                context.assets.open("libMonoPosixHelper.so").use { input -> FileOutputStream(prefixMono).use { input.copyTo(it) } }
            }
            if (prefixMono.exists()) runCatching { Os.chmod(prefixMono.absolutePath, "755".toInt(8)) }
        }
        val mono = File(dir, "libMonoPosixHelper.so")
        if (prefixMono.exists()) runCatching { Files.copy(prefixMono, mono) }
        executable(mono)
        // Mono.Unix 7 (Radarr 7 / Sonarr 5) looks for the helper as libMono.Unix.so
        val monoUnix = File(dir, "libMono.Unix.so")
        if (prefixMono.exists()) runCatching { Files.copy(prefixMono, monoUnix) }
        executable(monoUnix)

        val jfConfig = File(prefix, "lib/jellyfin/jellyfin.runtimeconfig.json")
        val cfg = File(dir, "$base.runtimeconfig.json")
        if (jfConfig.exists()) {
            runCatching { Files.copy(jfConfig, cfg) }
        } else if (!cfg.exists() || cfg.length() == 0L) {
            cfg.writeText(MINIMAL_RUNTIME_CONFIG)
        }
    }

    private fun findDll(dir: File, id: String): File? {
        val files = dir.listFiles() ?: return null
        val cap = id.replaceFirstChar { it.uppercaseChar() }
        files.firstOrNull { it.isFile && (it.name.equals("$id.dll", true) || it.name.equals("$cap.dll", true)) }?.let { return it }
        return files.filter { it.isDirectory }.firstNotNullOfOrNull { findDll(it, id) }
    }

    /** Removes what a failed or cancelled install left behind. */
    @JvmStatic
    fun cleanupPartial(context: Context, id: String) {
        runCatching {
            File(context.cacheDir, "$id.tar.gz").delete()
            File(context.cacheDir, "$id.zip").delete()
            Files.deleteRecursively(File(File(TermuxConstants.TERMUX_HOME_DIR, "services"), id))
        }
    }

    private val qbitInstall = Any()

    /**
     * Downloads qBittorrent's archive (bin/qbittorrent-nox and lib/qbittorrent), checks its SHA-256 and unpacks it
     * beside the installed one. Only a complete copy takes that one's place ([QBit.replace]), so a lost connection, a
     * full disk or a killed app changes nothing, and a running qBittorrent goes on.
     */
    @Throws(Exception::class)
    fun installQbitBinary(progress: InstallProgress?, cancelled: () -> Boolean = { progress?.isCancelled == true }) = synchronized(qbitInstall) {
        val prefix = TermuxConstants.TERMUX_PREFIX_DIR
        val fresh = File(prefix, "lib/qbittorrent.new")
        val archive = File(prefix, "lib/qbittorrent.tar.gz.part")
        val step = F.tf("Downloading {0}…", "qBittorrent")
        progress?.setMessage(step)
        try {
            Files.deleteRecursively(fresh)
            fresh.mkdirs()
            if (fresh.usableSpace < DownloadSizes.QBIT_SPACE) throw java.io.IOException("No space left on the device for qBittorrent")
            Downloader.download(QBit.URL_BINARY, archive, object : Downloader.Callback {
                override fun onProgress(currentBytes: Long, totalBytes: Long, speedKbps: Double) {
                    progress?.updateDownloadProgress(step, currentBytes, totalBytes, speedKbps)
                }
                override fun isCancelled() = cancelled()
            })
            ServiceChecksums.verify(archive, QBit.SHA256)
            progress?.setStep(F.tf("Unpacking {0}…", "qBittorrent"), "")
            Archives.extractTarGz(archive, fresh)
            archive.delete()
            if (cancelled()) throw InterruptedException("Installation cancelled")
            executable(File(fresh, "bin/qbittorrent-nox"))
            QBit.replace(fresh, prefix, QBit.SHA256)
        } finally {
            archive.delete()
            Files.deleteRecursively(fresh)
        }
    }

    /**
     * Installs one download client, qBittorrent ([qbit]) or Transmission, whichever the download slot is set to.
     * Both can be installed side by side; only the selected one runs and is enabled in Radarr / Sonarr.
     */
    @JvmStatic
    @Throws(Exception::class)
    fun installClient(context: Context, qbit: Boolean, progress: InstallProgress?) {
        checkCancel(progress)
        val prefix = TermuxConstants.TERMUX_PREFIX_DIR
        val msm = MediaServiceManager.getInstance(context)
        if (qbit) {
            installQbitBinary(progress)
        } else {
            for (dep in TRANSMISSION_DEPS) {
                checkCancel(progress)
                TermuxPackages.install(context, dep, prefix, progress, "Installing Transmission ($dep)...")
            }
            executable(File(prefix, "bin/transmission-daemon"))
            checkCancel(progress)
            TermuxPackages.ensureOpenSslFor(context, File(prefix, "bin/transmission-daemon"), prefix, progress)
            if (!QBit.enabled(context)) msm.ensureServiceConfigSanitized("transmission")
        }
        msm.getService("transmission")?.reconcileInstalledState()
        msm.autoWireStack(null)
    }

    /** Installs the download client that is not selected now, behind a progress dialog. */
    @JvmStatic
    fun installClientWithDialog(act: Activity, qbit: Boolean, onChanged: Runnable) {
        if (busy(act)) return
        val name = if (qbit) "qBittorrent" else "Transmission"
        val progress = TaskProgressDialog.show(act, F.tf("Installing {0}", name), F.tr("Preparing…"), true, hideable = true)
        Thread {
            val error = try {
                installClient(act, qbit, progress)
                null
            } catch (t: Throwable) {
                if (progress.isCancelled || t is InterruptedException) "" else (t.message ?: t.javaClass.simpleName)
            }
            act.runOnUiThread {
                progress.dismiss()
                onChanged.run()
                when (error) {
                    null -> toast(act, F.tf("{0} is installed.", name))
                    "" -> toast(act, "The installation was cancelled.", false)
                    else -> toast(act, failed(error))
                }
            }
        }.start()
    }

    // ------------------------------------------------------------------ with a progress dialog

    private fun toast(act: Activity, text: String, long: Boolean = true) =
        Toast.makeText(act, F.tr(text), if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()

    private fun failed(error: String?) = F.tf("Not installed. {0}", F.tr(SetupChecks.explain(error.orEmpty())))

    /** One install at a time: a second request waits for the one that is running (shown in the top bar). */
    private fun busy(act: Activity): Boolean {
        if (!InstallTracker.active && !com.medram.aurelserver.ui.setup.SetupTasks.autoRunning) return false
        toast(act, "Another install is running. Wait for it to finish; it shows at the top.")
        return true
    }

    /** Installs one service behind a progress dialog; [onChanged] runs on the UI thread afterwards. */
    @JvmStatic
    fun installWithDialog(act: Activity, svc: ManagedService, onChanged: Runnable) {
        if (busy(act)) return
        val progress = TaskProgressDialog.show(
            act, F.tf("Installing {0}", ServiceLooks.fullName(svc.id)), F.tr("Preparing…"), true, hideable = true,
        )
        Thread {
            try {
                install(act, svc, progress)
                act.runOnUiThread {
                    progress.dismiss()
                    svc.reconcileInstalledState()
                    onChanged.run()
                    toast(act, F.tf("{0} is installed.", ServiceLooks.fullName(svc.id)))
                }
            } catch (t: Throwable) {
                cleanupPartial(act, svc.id)
                val cancelled = progress.isCancelled || t is InterruptedException
                if (!cancelled) Log.e(TAG, "Failed to install " + svc.id, t)
                act.runOnUiThread {
                    progress.dismiss()
                    svc.reconcileInstalledState()
                    onChanged.run()
                    if (cancelled) toast(act, "The installation was cancelled.", false) else toast(act, failed(t.message))
                }
            }
        }.start()
    }

    /** Installs several services one after the other behind one progress dialog. */
    @JvmStatic
    fun installAllWithDialog(act: Activity, services: List<ManagedService>, onChanged: Runnable) {
        if (services.isEmpty() || busy(act)) return
        val progress = TaskProgressDialog.show(act, F.tr("Installing the services"), F.tr("Preparing…"), true, hideable = true)
        Thread {
            var ok = 0
            var cancelled = false
            val failures = ArrayList<String>()
            for ((i, svc) in services.withIndex()) {
                if (progress.isCancelled) {
                    cancelled = true
                    break
                }
                progress.setTitle(F.tf("Installing {0} of {1}: {2}", i + 1, services.size, ServiceLooks.fullName(svc.id)))
                progress.setMessage(F.tr("Preparing…"))
                progress.setProgress(0)
                try {
                    install(act, svc, progress)
                    ok++
                } catch (ie: InterruptedException) {
                    cancelled = true
                    cleanupPartial(act, svc.id)
                    break
                } catch (t: Throwable) {
                    Log.e(TAG, "Installing " + svc.id + " failed", t)
                    failures.add(F.tr(ServiceLooks.title(svc.id)))
                    cleanupPartial(act, svc.id)
                }
            }
            act.runOnUiThread {
                progress.dismiss()
                services.forEach { it.reconcileInstalledState() }
                onChanged.run()
                if (cancelled) toast(act, "The installation was cancelled.")
                else if (failures.isNotEmpty()) toast(act, F.tf("Not installed: {0}. Check the internet and the free space, then try again.", failures.joinToString(if (I18n.isArabic()) "، " else ", ")))
                else toast(act, "Everything is installed.")
            }
        }.start()
    }

    /**
     * Puts back what turning the Media Stack off removed. [ids] are radarr, sonarr, prowlarr and the download
     * clients as [CLIENT_TRANSMISSION] / [CLIENT_QBITTORRENT]. Each one that installs is taken off [pending] (the
     * saved list), so a cancelled or failed run can be finished later. The card can be hidden.
     */
    const val CLIENT_TRANSMISSION = "client-transmission"
    const val CLIENT_QBITTORRENT = "client-qbittorrent"

    @JvmStatic
    fun restoreWithDialog(act: Activity, ids: List<String>, pending: MutableSet<String>, onStep: Runnable, onChanged: Runnable) {
        if (ids.isEmpty() || busy(act)) return
        val progress = TaskProgressDialog.show(act, F.tr("Installing the services"), F.tr("Preparing…"), true, hideable = true)
        Thread {
            val mgr = MediaServiceManager.getInstance(act)
            var ok = 0
            var cancelled = false
            val failures = ArrayList<String>()
            for ((i, id) in ids.withIndex()) {
                if (progress.isCancelled) { cancelled = true; break }
                val name = ServiceLooks.fullName(when (id) {
                    CLIENT_TRANSMISSION -> "transmission-daemon"
                    CLIENT_QBITTORRENT -> "qbittorrent"
                    else -> id
                })
                progress.setTitle(F.tf("Installing {0} of {1}: {2}", i + 1, ids.size, name))
                progress.setProgress(0)
                try {
                    when (id) {
                        CLIENT_TRANSMISSION -> installClient(act, false, progress)
                        CLIENT_QBITTORRENT -> installClient(act, true, progress)
                        else -> mgr.getService(id)?.let { install(act, it, progress) }
                    }
                    ok++
                    pending.remove(id)
                    onStep.run()
                } catch (ie: InterruptedException) {
                    cancelled = true
                    break
                } catch (t: Throwable) {
                    Log.e(TAG, "Restore failed for $id", t)
                    failures.add(name)
                    if (id != CLIENT_TRANSMISSION && id != CLIENT_QBITTORRENT) cleanupPartial(act, id)
                }
            }
            act.runOnUiThread {
                progress.dismiss()
                mgr.allServices.forEach { it.reconcileInstalledState() }
                runCatching { mgr.reconcileDownloader() }
                onChanged.run()
                if (cancelled) toast(act, "The installation was cancelled. The rest is in Settings > Start & stop services.")
                else if (failures.isNotEmpty()) toast(act, F.tf("Not installed: {0}. Check the internet and the free space, then try again.", failures.joinToString(if (I18n.isArabic()) "، " else ", ")))
                else toast(act, "Everything is installed.")
            }
        }.start()
    }

    /** Uninstalls several services one after the other behind one progress dialog. */
    @JvmStatic
    fun uninstallAllWithDialog(act: Activity, services: List<ManagedService>, purge: Boolean, onChanged: Runnable) {
        val progress = TaskProgressDialog.show(act, F.tr("Removing the services"), F.tr("Stopping it and deleting its files…"), false)
        Thread {
            var count = 0
            val mgr = MediaServiceManager.getInstance(act)
            for ((i, s) in services.withIndex()) {
                progress.setTitle(F.tf("Removing {0} of {1}: {2}", i + 1, services.size, ServiceLooks.fullName(s.id)))
                progress.setProgress((i + 1) * 100 / services.size)
                val latch = CountDownLatch(1)
                mgr.uninstallService(s.id, purge) { latch.countDown() }
                try {
                    latch.await(30, TimeUnit.SECONDS)
                    count++
                } catch (_: InterruptedException) {
                }
            }
            act.runOnUiThread {
                progress.dismiss()
                onChanged.run()
                toast(act, if (count == services.size) "The services were removed." else "Some services could not be removed. Try again.")
            }
        }.start()
    }
}
