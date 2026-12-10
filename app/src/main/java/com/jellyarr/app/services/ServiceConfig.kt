package com.jellyarr.app.services

import android.content.Context
import android.system.Os
import android.util.Log
import com.jellyarr.app.JellyarrApplication
import com.jellyarr.app.MediaStorageManager
import com.jellyarr.app.UnifiedAccount
import com.termux.shared.termux.TermuxConstants
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Config files of the companion services: Servarr `config.xml` (bind address, authentication, trusted networks),
 * the .NET runtime config for Radarr / Sonarr / Prowlarr, the ffmpeg wrapper scripts, and Transmission's
 * `settings.json`. Everything here is idempotent and best effort.
 */
object ServiceConfig {
    private const val TAG = "ServiceConfig"
    private const val TRUSTED = "192.168.0.0/16, 10.0.0.0/8, 172.16.0.0/12, 192.0.0.0/8, 127.0.0.1/32"

    /** Servarr "Authentication Required": Enabled once a unified account exists, otherwise open on the local network. */
    private fun authRequiredValue(): String = try {
        val c = JellyarrApplication.getInstance()
        if (c != null && UnifiedAccount.isConfigured(c)) "Enabled" else "DisabledForLocalAddresses"
    } catch (t: Throwable) {
        "DisabledForLocalAddresses"
    }

    private fun chmod755(f: File) {
        try { Os.chmod(f.absolutePath, 493) } catch (ignored: Throwable) {}   // 0755
    }

    private fun makePublic(f: File) {
        f.setReadable(true, false)
        f.setExecutable(true, false)
        chmod755(f)
    }

    // -- Entry points ---------------------------------------------------------------------------

    /** Make the config of one companion service safe (called before each start). */
    @JvmStatic
    fun ensureSanitized(ctx: Context, serviceId: String) {
        if ("transmission".equals(serviceId, ignoreCase = true)) {
            sanitizeTransmission(ctx, File(TermuxConstants.TERMUX_HOME_DIR, ".config/transmission-daemon"))
            return
        }
        if ("aria2".equals(serviceId, ignoreCase = true)) {
            writeAria2Conf(ctx)
            return
        }
        val (baseName, port) = when {
            "radarr".equals(serviceId, ignoreCase = true) -> "Radarr" to 7878
            "sonarr".equals(serviceId, ignoreCase = true) -> "Sonarr" to 8989
            "prowlarr".equals(serviceId, ignoreCase = true) -> "Prowlarr" to 9696
            else -> return
        }
        val dir = File(TermuxConstants.TERMUX_HOME_DIR, ".config/$baseName")
        if (!dir.exists()) dir.mkdirs()
        val xml = File(dir, "config.xml")
        if (xml.exists()) sanitizeConfigXml(xml) else createInitialConfigXml(xml, baseName, port)
    }

    /** Prepare a Servarr .NET app for Android's Bionic runtime and write its config files. */
    @JvmStatic
    fun prepareServarrRuntime(ctx: Context, dllFile: File) {
        try {
            val parent = dllFile.parentFile ?: return
            val name = dllFile.name
            val dot = name.lastIndexOf('.')
            val baseName = if (dot > 0) name.substring(0, dot) else name
            val runtimeConfig = File(parent, "$baseName.runtimeconfig.json")

            // 1. Rename glibc deps.json so Bionic .NET runtime uses runtimeconfig.json frameworks
            val deps = File(parent, "$baseName.deps.json")
            val depsBak = File(parent, "$baseName.deps.json.bak")
            if (deps.exists()) {
                if (!depsBak.exists()) deps.renameTo(depsBak) else deps.delete()
            }

            // 2. Remove all bundled glibc .so and CLR host files
            for (lib in GLIBC_LIBS) File(parent, lib).let { if (it.exists()) it.delete() }

            val prefixLib = File(TermuxConstants.TERMUX_PREFIX_DIR, "lib")

            // 3. Ensure Bionic e_sqlite3.so is present from prefix/lib
            copyIfDifferent(File(prefixLib, "libe_sqlite3.so"), File(parent, "libe_sqlite3.so"))
            File(parent, "libe_sqlite3.so").let { if (it.exists()) makePublic(it) }

            // 4. Ensure Bionic libMonoPosixHelper.so is present from prefix/lib or directly from assets
            val prefixMono = File(prefixLib, "libMonoPosixHelper.so")
            if (!prefixMono.exists()) {
                try {
                    ctx.assets.open("libMonoPosixHelper.so").use { input ->
                        prefixMono.outputStream().use { input.copyTo(it) }
                    }
                } catch (ignored: Throwable) {}
                if (prefixMono.exists()) chmod755(prefixMono)
            }
            copyIfDifferent(prefixMono, File(parent, "libMonoPosixHelper.so"))
            File(parent, "libMonoPosixHelper.so").let { if (it.exists()) makePublic(it) }
            // Radarr / Sonarr / Prowlarr built on Mono.Unix 7 load the same helper under the name "Mono.Unix"
            // (libMono.Unix.so). The glibc copy shipped with them was deleted above, so give them the Bionic one:
            // without it every disk check fails ("DllNotFoundException: Mono.Unix") and no import or cover download works.
            copyIfDifferent(prefixMono, File(parent, "libMono.Unix.so"))
            File(parent, "libMono.Unix.so").let { if (it.exists()) makePublic(it) }

            // 5. Ensure runtimeconfig uses net10.0 and Bionic frameworks
            val jfConfig = File(prefixLib, "jellyfin/jellyfin.runtimeconfig.json")
            if (jfConfig.exists()) {
                MediaServiceManager.copyFile(jfConfig, runtimeConfig)
            } else if (!runtimeConfig.exists() || runtimeConfig.length() == 0L) {
                runtimeConfig.writeText(MINIMAL_RUNTIME_CONFIG, Charsets.UTF_8)
            }

            // 6. Pre-create or sanitize config.xml (BindAddress 0.0.0.0, Forms auth, trusted networks)
            val configDir = File(TermuxConstants.TERMUX_HOME_DIR, ".config/$baseName")
            if (!configDir.exists()) configDir.mkdirs()
            val configXml = File(configDir, "config.xml")
            val port = when {
                "radarr".equals(baseName, ignoreCase = true) -> 7878
                "sonarr".equals(baseName, ignoreCase = true) -> 8989
                else -> 9696
            }
            if (configXml.exists()) sanitizeConfigXml(configXml) else createInitialConfigXml(configXml, baseName, port)

            // 7. FFmpeg & FFProbe wrappers and the shared libraries they need
            deployFfmpegWrappers(parent)

            // 8. appsettings.json with FFOptions.BinaryFolder
            ensureAppSettings(configDir)
        } catch (t: Throwable) {
            Log.w(TAG, "Error preparing Servarr runtime config: ${t.message}")
        }
    }

    private val GLIBC_LIBS = arrayOf(
        "libcoreclr.so", "libhostpolicy.so", "libhostfxr.so",
        "libclrjit.so", "libclrgc.so", "libclrgcexp.so", "libcoreclrtraceptprovider.so",
        "libmscordaccore.so", "libmscordbi.so", "libMono.Unix.so",
        "libSystem.Native.so", "libSystem.Globalization.Native.so",
        "libSystem.IO.Compression.Native.so", "libSystem.Net.Security.Native.so",
        "libSystem.Security.Cryptography.Native.OpenSsl.so",
    )

    private const val MINIMAL_RUNTIME_CONFIG = """{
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
"""

    private fun copyIfDifferent(src: File, dst: File) {
        if (src.exists() && (!dst.exists() || dst.length() != src.length())) MediaServiceManager.copyFile(src, dst)
    }

    // -- ffmpeg wrappers ------------------------------------------------------------------------

    private fun deployFfmpegWrappers(serviceDir: File?) {
        try {
            val prefix = TermuxConstants.TERMUX_PREFIX_DIR
            val prefixBin = File(prefix, "bin")
            val prefixLib = File(prefix, "lib")
            val jfLib = File(prefix, "opt/jellyfin/lib")
            val jfBin = File(prefix, "opt/jellyfin/bin")
            if (!prefixBin.exists()) prefixBin.mkdirs()
            if (!prefixLib.exists()) prefixLib.mkdirs()

            // 1. Symlink every libav*.so from opt/jellyfin/lib into prefix/lib
            jfLib.listFiles()?.forEach { so ->
                if (so.name.endsWith(".so") || so.name.contains(".so.")) {
                    val target = File(prefixLib, so.name)
                    if (!target.exists()) {
                        try { Os.symlink(so.absolutePath, target.absolutePath) } catch (ignored: Throwable) {}
                    }
                }
            }

            // 2. Wrapper scripts for ffprobe and ffmpeg
            for (b in arrayOf("ffprobe", "ffmpeg")) {
                val real = File(jfBin, b)
                val script = "#!/system/bin/sh\n" +
                    "export LD_LIBRARY_PATH=${jfLib.absolutePath}:${prefixLib.absolutePath}:\$LD_LIBRARY_PATH\n" +
                    "exec ${real.absolutePath} \"\$@\"\n"
                writeExecutable(File(prefixBin, b), script)
                if (serviceDir != null && serviceDir.exists()) writeExecutable(File(serviceDir, b), script)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Error deploying ffmpeg wrappers: ${t.message}")
        }
    }

    private fun writeExecutable(target: File, content: String) {
        try {
            target.writeText(content, Charsets.UTF_8)
            makePublic(target)
        } catch (ignored: Throwable) {}
    }

    private fun ensureAppSettings(configDir: File) {
        try {
            if (!configDir.exists()) configDir.mkdirs()
            val binFolder = File(TermuxConstants.TERMUX_PREFIX_DIR, "bin").absolutePath
            File(configDir, "appsettings.json").writeText(
                "{\n  \"AllowedHosts\": \"*\",\n  \"FFOptions\": {\n    \"BinaryFolder\": \"$binFolder\"\n  }\n}",
                Charsets.UTF_8)
        } catch (ignored: Throwable) {}
    }

    // -- Servarr config.xml ---------------------------------------------------------------------

    private fun createInitialConfigXml(configXml: File, baseName: String, port: Int) {
        try {
            val apiKey = UUID.randomUUID().toString().replace("-", "")
            val xml = "<Config>\n" +
                "  <BindAddress>0.0.0.0</BindAddress>\n" +
                "  <Port>$port</Port>\n" +
                "  <EnableSsl>False</EnableSsl>\n" +
                "  <LaunchBrowser>False</LaunchBrowser>\n" +
                "  <ApiKey>$apiKey</ApiKey>\n" +
                "  <AuthenticationMethod>Forms</AuthenticationMethod>\n" +
                "  <AuthenticationRequired>${authRequiredValue()}</AuthenticationRequired>\n" +
                "  <AllowedHosts>*</AllowedHosts>\n" +
                "  <TrustedNetworks>$TRUSTED</TrustedNetworks>\n" +
                "  <Branch>master</Branch>\n" +
                "  <LogLevel>info</LogLevel>\n" +
                "  <UrlBase></UrlBase>\n" +
                "  <InstanceName>$baseName</InstanceName>\n" +
                "</Config>\n"
            configXml.writeText(xml, Charsets.UTF_8)
            Log.i(TAG, "[ConfigSanitizer] Pre-created initial config.xml with Auth Forms, AllowedHosts * & TrustedNetworks for $baseName")
        } catch (t: Throwable) {
            Log.w(TAG, "[ConfigSanitizer] createInitialConfigXml failed for $baseName: ${t.message}")
        }
    }

    /** Bind on all interfaces, Forms login, login required with a unified account, allow all hosts and the LAN. */
    @JvmStatic
    fun sanitizeConfigXml(configXml: File) {
        try {
            if (!configXml.exists()) return
            val content = configXml.readLines(Charsets.UTF_8).joinToString("") { it + "\n" }
            var updated = content

            for (bad in arrayOf("*", "localhost", "127.0.0.1")) {
                if (updated.contains("<BindAddress>$bad</BindAddress>")) {
                    updated = updated.replace("<BindAddress>$bad</BindAddress>", "<BindAddress>0.0.0.0</BindAddress>")
                    break
                }
            }

            if (Regex("(?s).*<AuthenticationMethod>.*?</AuthenticationMethod>.*").matches(updated) &&
                !updated.contains("<AuthenticationMethod>Forms</AuthenticationMethod>") &&
                !updated.contains("<AuthenticationMethod>External</AuthenticationMethod>")) {
                updated = updated.replace(Regex("<AuthenticationMethod>.*?</AuthenticationMethod>"), "<AuthenticationMethod>Forms</AuthenticationMethod>")
            }
            // With a unified account the login is always required (so signing out really signs out); without one
            // the local network stays open, otherwise the user would be locked out of a fresh install.
            val authReq = authRequiredValue()
            if (Regex("(?s).*<AuthenticationRequired>.*?</AuthenticationRequired>.*").matches(updated) &&
                !updated.contains("<AuthenticationRequired>$authReq</AuthenticationRequired>")) {
                updated = updated.replace(Regex("<AuthenticationRequired>.*?</AuthenticationRequired>"),
                    "<AuthenticationRequired>$authReq</AuthenticationRequired>")
            } else if (!updated.contains("<AuthenticationRequired>") && updated.contains("</Config>")) {
                updated = updated.replace("</Config>", "  <AuthenticationRequired>$authReq</AuthenticationRequired>\n</Config>")
            }

            if (updated.contains("<AllowedHosts>")) {
                if (!updated.contains("<AllowedHosts>*</AllowedHosts>")) {
                    updated = updated.replace(Regex("<AllowedHosts>.*?</AllowedHosts>"), "<AllowedHosts>*</AllowedHosts>")
                }
            } else if (updated.contains("</Config>")) {
                updated = updated.replace("</Config>", "  <AllowedHosts>*</AllowedHosts>\n</Config>")
            }

            val trusted = "<TrustedNetworks>$TRUSTED</TrustedNetworks>"
            if (updated.contains("<TrustedNetworks>")) {
                if (!updated.contains("192.0.0.0/8") || !updated.contains("192.168.0.0/16")) {
                    updated = updated.replace(Regex("<TrustedNetworks>.*?</TrustedNetworks>"), trusted)
                }
            } else if (updated.contains("</Config>")) {
                updated = updated.replace("</Config>", "  $trusted\n</Config>")
            }

            if (updated != content) {
                configXml.writeText(updated, Charsets.UTF_8)
                Log.i(TAG, "[ConfigSanitizer] Sanitized auth, allowed hosts & trusted networks in ${configXml.absolutePath}")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "[ConfigSanitizer] Error sanitizing ${configXml.absolutePath}: ${t.message}")
        }
    }

    // -- Transmission settings.json -------------------------------------------------------------

    private const val INITIAL_TRANSMISSION = "{\n" +
        "  \"download-dir\": \"%s\",\n" +
        "  \"incomplete-dir\": \"%s\",\n" +
        "  \"incomplete-dir-enabled\": false,\n" +
        "  \"ratio-limit\": 0.0,\n" +
        "  \"ratio-limit-enabled\": true,\n" +
        "  \"idle-seeding-limit\": 0,\n" +
        "  \"idle-seeding-limit-enabled\": true,\n" +
        "  \"rpc-enabled\": true,\n" +
        "  \"rpc-port\": 9091,\n" +
        "  \"rpc-bind-address\": \"0.0.0.0\",\n" +
        "  \"rpc-whitelist-enabled\": false,\n" +
        "  \"rpc-host-whitelist-enabled\": false,\n" +
        "  \"rpc-authentication-required\": false,\n" +
        "  \"dht-enabled\": true,\n" +
        "  \"lpd-enabled\": false,\n" +
        "  \"utp-enabled\": true,\n" +
        "  \"pex-enabled\": true,\n" +
        "  \"peer-limit-global\": 500,\n" +
        "  \"peer-limit-per-torrent\": 120,\n" +
        "  \"cache-size-mb\": 32,\n" +
        "  \"port-forwarding-enabled\": true\n" +
        "}\n"

    /** aria2's config: RPC on 127.0.0.1 only, downloads into the same folder as Transmission, the shared tracker list. */
    @JvmStatic
    fun writeAria2Conf(ctx: Context) {
        try {
            val dir = File(TermuxConstants.TERMUX_HOME_DIR, ".config/aria2").apply { mkdirs() }
            val downloads = MediaStorageManager.getInstance(ctx).transmissionDownloadsDir.apply { mkdirs() }
            val session = File(dir, "aria2.session").apply { if (!exists()) createNewFile() }
            val ca = File(TermuxConstants.TERMUX_PREFIX_DIR, "etc/tls/cert.pem")
            val sb = StringBuilder()
            sb.append("dir=").append(downloads.absolutePath).append('\n')
            sb.append("enable-rpc=true\nrpc-listen-port=").append(Aria2Rpc.PORT).append("\nrpc-listen-all=false\nrpc-allow-origin-all=true\n")
            sb.append("input-file=").append(session.absolutePath).append("\nsave-session=").append(session.absolutePath)
            sb.append("\nsave-session-interval=30\nforce-save=true\n")
            sb.append("dht-file-path=").append(File(dir, "dht.dat").absolutePath).append("\n")
            sb.append("continue=true\nfile-allocation=none\nasync-dns=false\ndisable-ipv6=true\n")
            val lim = DownloadEngine.limits(ctx).toAria2()
            for (k in lim.keys()) sb.append(k).append('=').append(lim.getString(k)).append('\n')
            sb.append("max-connection-per-server=8\nsplit=8\nmin-split-size=5M\n")
            sb.append("bt-request-peer-speed-limit=2M\nbt-detach-seed-only=true\nrpc-save-upload-metadata=true\n")
            sb.append("enable-dht=true\nenable-peer-exchange=true\nbt-enable-lpd=false\n")
            sb.append("listen-port=51413-51420\ndht-listen-port=51413-51420\n")
            sb.append("seed-time=0\nseed-ratio=0.0\n")
            sb.append("bt-save-metadata=true\nbt-load-saved-metadata=true\nbt-tracker-connect-timeout=10\n")
            sb.append("console-log-level=warn\nsummary-interval=0\n")
            if (ca.exists()) sb.append("ca-certificate=").append(ca.absolutePath).append('\n')
            sb.append("bt-tracker=").append(TrackerList.forAria2(ctx)).append('\n')
            File(dir, "aria2.conf").writeText(sb.toString(), Charsets.UTF_8)
        } catch (t: Throwable) {
            Log.w(TAG, "aria2.conf failed: ${t.message}")
        }
    }

    @JvmStatic
    fun sanitizeTransmission(ctx: Context, configDir: File) {
        try {
            if (!configDir.exists()) configDir.mkdirs()
            val settings = File(configDir, "settings.json")
            val torrentsDir = MediaStorageManager.getInstance(ctx).transmissionDownloadsDir.absolutePath
            File(torrentsDir).let { if (!it.exists()) it.mkdirs() }

            if (!settings.exists()) {
                settings.writeText(INITIAL_TRANSMISSION.format(torrentsDir, torrentsDir), Charsets.UTF_8)
            }

            try {
                val conf = JSONObject(settings.readLines().joinToString("") { it + "\n" })
                conf.put("rpc-whitelist-enabled", false)
                conf.put("rpc-host-whitelist-enabled", false)
                val unifiedAuth = UnifiedAccount.isConfigured(ctx)
                conf.put("rpc-authentication-required", unifiedAuth)
                if (unifiedAuth) {
                    conf.put("rpc-username", UnifiedAccount.getUsername(ctx))
                    conf.put("rpc-password", UnifiedAccount.getPassword(ctx))
                }
                conf.put("dht-enabled", true)
                conf.put("pex-enabled", true)
                conf.put("lpd-enabled", false)
                conf.put("utp-enabled", true)
                // Many working public trackers on every new torrent (private torrents are not affected).
                conf.put("default-trackers", TrackerList.forTransmissionSettings(ctx))
                // UPnP / NAT-PMP lets peers connect in: far more sources, much faster downloads.
                conf.put("port-forwarding-enabled", true)
                // More peers and a bigger disk cache than Transmission's phone-unfriendly defaults (200 / 50 / 4 MB);
                // values the user changed are kept.
                if (!conf.has("peer-limit-global") || conf.optInt("peer-limit-global") == 200) conf.put("peer-limit-global", 500)
                if (!conf.has("peer-limit-per-torrent") || conf.optInt("peer-limit-per-torrent") == 50) conf.put("peer-limit-per-torrent", 120)
                if (!conf.has("cache-size-mb") || conf.optInt("cache-size-mb") == 4) conf.put("cache-size-mb", 32)
                // The user's folder (set in the web interface or the app) is kept. Only the old default
                // (Downloads itself) is changed, once, to Downloads/torrents.
                val sms = MediaStorageManager.getInstance(ctx)
                val cur = conf.optString("download-dir", "").trim()
                if (cur.isEmpty() || (!sms.isTransmissionDirMigrated && sms.isLegacyTransmissionDir(cur))) {
                    conf.put("download-dir", torrentsDir)
                    File(torrentsDir).mkdirs()
                } else {
                    File(cur).mkdirs()
                }
                sms.markTransmissionDirMigrated()
                if (!conf.has("incomplete-dir")) conf.put("incomplete-dir", conf.optString("download-dir", torrentsDir))
                if (!conf.has("incomplete-dir-enabled")) conf.put("incomplete-dir-enabled", false)
                conf.put("ratio-limit", 0.0)
                conf.put("ratio-limit-enabled", true)
                conf.put("idle-seeding-limit", 0)
                conf.put("idle-seeding-limit-enabled", true)
                settings.writeText(conf.toString(2))
                return
            } catch (t: Throwable) {
                Log.w(TAG, "JSONObject parse failed on settings.json, falling back: ${t.message}")
            }

            // Fallback: line by line (the file is not valid JSON)
            val sb = StringBuilder()
            for (raw in settings.readLines()) {
                var line = raw
                line = line.replace("\"rpc-whitelist-enabled\": true", "\"rpc-whitelist-enabled\": false")
                    .replace("\"rpc-host-whitelist-enabled\": true", "\"rpc-host-whitelist-enabled\": false")
                    .replace("\"dht-enabled\": false", "\"dht-enabled\": true")
                    .replace("\"utp-enabled\": false", "\"utp-enabled\": true")
                    .replace("\"port-forwarding-enabled\": true", "\"port-forwarding-enabled\": false")
                if (line.contains("\"ratio-limit\":")) line = "    \"ratio-limit\": 0.0,"
                line = line.replace("\"ratio-limit-enabled\": false", "\"ratio-limit-enabled\": true")
                if (line.contains("\"idle-seeding-limit\":")) line = "    \"idle-seeding-limit\": 0,"
                line = line.replace("\"idle-seeding-limit-enabled\": false", "\"idle-seeding-limit-enabled\": true")
                for (pkg in arrayOf("com.fishbowl.app", "com.jellyarr.app")) {
                    if (line.contains("/$pkg/files/home/FishbowlMedia/Downloads") || line.contains("/$pkg/Downloads")) {
                        line = line.replace("/$pkg/files/home/FishbowlMedia/Downloads", torrentsDir)
                            .replace("/$pkg/Downloads", torrentsDir)
                    }
                }
                sb.append(line).append("\n")
            }
            settings.writeText(sb.toString())
        } catch (ignored: Throwable) {}
    }
}
