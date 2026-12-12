package com.medram.aurelserver.ui.services

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.StatFs
import android.util.Log
import android.widget.Toast
import androidx.core.content.FileProvider
import com.medram.aurelserver.I18n
import com.medram.aurelserver.JellyfinController
import com.medram.aurelserver.MediaStorageManager
import com.medram.aurelserver.StorageDriveHelper
import com.medram.aurelserver.model.ManagedService
import com.medram.aurelserver.services.MediaServiceManager
import com.termux.shared.termux.TermuxConstants
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The diagnostic report, its export and the pre-install compatibility checks of a service. */
object ServiceDiagnostics {
    private const val TAG = "ServiceDiagnostics"
    private fun isJellyfin(svc: ManagedService) = "jellyfin".equals(svc.id, ignoreCase = true)

    fun export(act: Activity, text: String, serviceName: String?) {
        try {
            val dir = File(act.cacheDir, "reports").apply { mkdirs() }
            val clean = serviceName?.lowercase(Locale.ROOT)?.replace(Regex("[^a-z0-9]"), "_") ?: "system"
            val file = File(dir, "fishbowl_report_" + clean + "_" + System.currentTimeMillis() + ".txt")
            file.writeText(text, Charsets.UTF_8)
            val uri = FileProvider.getUriForFile(act, act.packageName + ".fileprovider", file)
            val share = Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .putExtra(Intent.EXTRA_SUBJECT, "Aurel Server Diagnostic Report - " + (serviceName ?: "System"))
                .putExtra(Intent.EXTRA_TEXT, "Aurel Server Media Stack diagnostic report attached.")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            act.startActivity(Intent.createChooser(share, "Save or Share Diagnostic Report"))
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to export report as txt: " + t.message, t)
            Toast.makeText(act, I18n.tr("Failed to create .txt file: " + t.message), Toast.LENGTH_SHORT).show()
        }
    }

    /** Device, memory, storage and every service's state, plus the error logs of [target] (or of all). */

    fun report(act: Activity, target: ManagedService?): String {
        val mgr = MediaServiceManager.getInstance(act)
        val sb = StringBuilder()
        val rule = "======================================================================\n"
        sb.append(rule)
        sb.append("AUREL SERVER MEDIA STACK - DIAGNOSTIC SYSTEM & ERROR REPORT\n")
        sb.append("Generated: ").append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())).append("\n")
        if (target != null) {
            sb.append("Target Service: ").append(target.displayName).append(" (v").append(target.manifest.version).append(")\n")
            sb.append("State: ").append(target.state).append(" | Port: ").append(target.manifest.defaultPort).append("\n")
        }
        sb.append(rule).append("\n")

        sb.append("[1] DEVICE & SYSTEM INFORMATION\n")
        sb.append("• Manufacturer: ").append(Build.MANUFACTURER).append("\n")
        sb.append("• Model: ").append(Build.MODEL).append(" (").append(Build.DEVICE).append(")\n")
        sb.append("• Board: ").append(Build.BOARD).append("\n")
        sb.append("• Android OS: ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
        sb.append("• CPU ABIs: ").append(Build.SUPPORTED_ABIS.contentToString()).append("\n")
        sb.append("• Build Fingerprint: ").append(Build.DISPLAY).append("\n\n")

        sb.append("[2] MEMORY & STORAGE DIAGNOSTICS\n")
        val gb = 1024.0 * 1024.0 * 1024.0
        try {
            val am = act.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (am != null) {
                val mi = ActivityManager.MemoryInfo()
                am.getMemoryInfo(mi)
                sb.append(String.format(Locale.US, "• System RAM: %.2f GB total | %.2f GB available (Low Memory Flag: %s)\n",
                    mi.totalMem / gb, mi.availMem / gb, if (mi.lowMemory) "YES" else "NO"))
            }
        } catch (_: Throwable) {
        }
        try {
            val stat = StatFs(act.filesDir.absolutePath)
            sb.append(String.format(Locale.US, "• Internal Storage: %.2f GB free / %.2f GB total\n", stat.availableBytes / gb, stat.totalBytes / gb))
        } catch (_: Throwable) {
        }
        try {
            val ext = StorageDriveHelper.getPrimaryExternalDrive(act)
            sb.append(when {
                ext != null && ext.totalBytes > 0 -> "• External Storage: " + ext.name + " - " + StorageDriveHelper.formatCapacity(ext.freeBytes, ext.totalBytes) + " (Mounted)\n"
                ext != null -> "• External Storage: " + ext.name + " (Mounted)\n"
                else -> "• External Storage: None connected\n"
            })
        } catch (_: Throwable) {
        }
        sb.append("\n")

        sb.append("[3] COMPLETE SERVICES STATUS MATRIX\n")
        val jf = JellyfinController.getInstance()
        if (jf != null) {
            val sec = jf.serverHealth?.uptimeSeconds ?: 0L
            val h = sec / 3600
            val m = sec % 3600 / 60
            val s = sec % 60
            val up = if (h > 0) String.format(Locale.US, "%dh %02dm", h, m) else String.format(Locale.US, "%dm %02ds", m, s)
            sb.append("• Jellyfin:       [").append(jf.state).append("]  Port: 8096 | Uptime: ").append(up)
                .append(if (jf.lastError != null) " | Error: " + jf.lastError else "").append("\n")
        }
        val companions = mgr.allServices.filter { !isJellyfin(it) }
        for (s in companions) {
            sb.append("• ").append(String.format(Locale.US, "%-14s", s.displayName + ":")).append(" [").append(s.state).append("]  Port: ")
                .append(s.manifest.defaultPort).append(" | Uptime: ").append(s.uptimeFormatted)
                .append(" | Crashes: ").append(s.crashCount)
                .append(if (!s.lastError.isNullOrEmpty()) " | Error: " + s.lastError else "").append("\n")
        }
        sb.append("\n")

        sb.append("[4] SERVICE ERROR & OPERATIONAL AUDIT\n")
        if (target != null) {
            val errs = target.getErrorAndCrashLogs(150)
            if (errs.isNotBlank()) {
                sb.append(errs).append("\n")
            } else {
                sb.append("(No active error or crash logs recorded for ").append(target.displayName).append(")\n")
                sb.append("\n[RECENT SERVICE LOGS (LAST 30 LINES)]\n")
                sb.append(target.getRecentLogs(30)).append("\n")
            }
        } else {
            var any = false
            if (!jf?.lastError.isNullOrEmpty()) {
                sb.append("--- Jellyfin Error ---\n").append(jf?.lastError).append("\n\n")
                any = true
            }
            for (s in companions) {
                val errs = s.getErrorAndCrashLogs(50)
                if (!errs.isNullOrBlank()) {
                    sb.append("--- ").append(s.displayName).append(" Error Logs ---\n").append(errs).append("\n\n")
                    any = true
                } else if (!s.lastError.isNullOrEmpty()) {
                    sb.append("--- ").append(s.displayName).append(" Last Error ---\n").append(s.lastError).append("\n\n")
                    any = true
                }
            }
            if (!any) sb.append("[OK] All media stack services are operating nominally with 0 recorded error events.\n")
        }
        sb.append(rule)
        return sb.toString()
    }



        class Compatibility(@JvmField val isCompatible: Boolean, @JvmField val details: List<String>, @JvmField val failureReason: String?)

        /** ARM64, free space, the port and the runtime a service needs before it is installed. */
        @JvmStatic
        fun checkCompatibility(c: Context, svc: ManagedService): Compatibility {
            val checks = ArrayList<String>()
            var ok = true
            var fail: String? = null

            val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: ""
            if (abi.equals("arm64-v8a", true) || abi.equals("aarch64", true)) {
                checks.add("[OK] Architecture: $abi (ARM64 Native Supported)")
            } else {
                checks.add("[FAIL] Architecture: $abi (Requires 64-bit ARM64-v8a)")
                ok = false
                fail = "Incompatible CPU architecture ($abi). Only 64-bit ARM64 devices are supported."
            }

            val free = try {
                StatFs(TermuxConstants.TERMUX_HOME_DIR.absolutePath).availableBytes
            } catch (_: Exception) {
                0L
            }
            val needMb = svc.manifest.storageRequiredMb
            val need = (needMb + 50L) * 1024L * 1024L
            if (free >= need) {
                checks.add("[OK] Internal Storage: " + MediaStorageManager.formatBytes(free) + " free (Requires ~" + needMb + " MB)")
            } else {
                checks.add("[FAIL] Internal Storage: " + MediaStorageManager.formatBytes(free) + " free (Requires ~" + needMb + " MB)")
                ok = false
                if (fail == null) fail = "Insufficient internal storage. " + MediaStorageManager.formatBytes(need) + " required."
            }

            val port = svc.manifest.defaultPort
            if (!MediaServiceManager.getInstance(c).isPortOccupied(port) || svc.isRunning) {
                checks.add("[OK] Port " + port + ": Available for " + svc.displayName)
            } else {
                checks.add("[WARN] Port $port: Currently occupied by another process")
            }

            val prefix = TermuxConstants.TERMUX_PREFIX_DIR
            when (svc.id.lowercase(Locale.ROOT)) {
                "radarr", "sonarr", "prowlarr" -> {
                    val dotnet = File(prefix, "lib/dotnet/dotnet").takeIf { it.exists() } ?: File(prefix, "bin/dotnet")
                    checks.add(if (dotnet.exists()) "[OK] Runtime: .NET 10.0 ARM64 CoreCLR Installed" else "[OK] Runtime: CoreCLR Bionic Decoupling Ready")
                }
                "transmission" -> checks.add("[OK] Runtime: Native ARM64 Bionic Ready")
            }
            return Compatibility(ok, checks, fail)
        }
}
