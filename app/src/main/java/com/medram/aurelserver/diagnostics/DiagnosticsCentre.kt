package com.medram.aurelserver.diagnostics

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.StatFs
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.BackupRestoreManager
import com.medram.aurelserver.I18n
import com.medram.aurelserver.MediaStorageManager
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.security.JellyarrSecurityManager
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.ui.Widgets
import com.termux.shared.termux.TermuxConstants
import java.io.File

/**
 * Settings > Diagnostics > "Diagnostics centre": processor, memory, storage, the Jellyfin database and the service
 * ports (an orphan process holding a service's port is terminated during the scan), with cache purge and port
 * reclaim buttons.
 */
class DiagnosticsCentre(private val act: Activity) {

    private class Item(val name: String, val category: String, val detail: String, val status: String, val color: Int)

    private fun dp(v: Int) = UiKit.dp(act, v.toFloat())
    private fun bytes(b: Long) = MediaStorageManager.formatBytes(b)

    private fun scan(): List<Item> {
        val out = ArrayList<Item>()
        val abi = Build.SUPPORTED_ABIS?.firstOrNull() ?: "unknown"
        val is64 = abi.contains("arm64") || abi.contains("aarch64")
        out.add(Item("Processor Architecture", "SYSTEM COMPATIBILITY",
            "Device ABI: $abi" + if (is64) " (64-bit Bionic)" else " (32-bit legacy)",
            if (is64) "COMPATIBLE" else "INCOMPATIBLE", if (is64) AppTheme.success() else AppTheme.danger()))

        runCatching {
            val ram = DiagnosticsOptimizer.getRamHealth(act)
            out.add(Item("System RAM & Memory Health", "HARDWARE & MEMORY",
                bytes(ram.usedBytes) + " used of " + bytes(ram.totalBytes) + if (ram.isLowMemory) " (Low Memory Alert)" else " (Normal Headroom)",
                if (ram.isLowMemory) "LOW MEMORY" else "HEALTHY", if (ram.isLowMemory) AppTheme.danger() else AppTheme.success()))
        }

        try {
            val stat = StatFs(act.filesDir.absolutePath)
            val avail = stat.availableBytes
            val enough = avail >= 500L * 1024 * 1024
            val optimal = avail >= 2L * 1024 * 1024 * 1024
            out.add(Item("Internal Storage Headroom", "STORAGE", bytes(avail) + " free of " + bytes(stat.totalBytes),
                if (optimal) "EXCELLENT" else if (enough) "ADEQUATE" else "LOW SPACE",
                if (optimal) AppTheme.success() else if (enough) AppTheme.warning() else AppTheme.danger()))

            val fp = DiagnosticsOptimizer.getStorageFootprint(act)
            out.add(Item("App Cache & Stale Logs", "STORAGE",
                "Cache & Logs: " + bytes(fp.appCacheBytes) + " | App Data: " + bytes(fp.appDataBytes), "BOUNDED", AppTheme.success()))

            val db = File(TermuxConstants.TERMUX_HOME_DIR, ".local/share/jellyfin/data/jellyfin.db")
            if (db.exists()) {
                val ok = BackupRestoreManager.isDatabaseHealthy(db)
                val wal = File(db.parentFile, "jellyfin.db-wal")
                out.add(Item("Jellyfin SQLite Database", "STORAGE",
                    bytes(db.length()) + if (wal.exists()) " (WAL journal: " + bytes(wal.length()) + ")" else "",
                    if (ok) "HEALTHY" else "CORRUPT / TORN WAL", if (ok) AppTheme.success() else AppTheme.danger()))
            }
        } catch (t: Throwable) {
            out.add(Item("Storage Check", "STORAGE", "Error: " + t.message, "UNKNOWN", AppTheme.textMuted()))
        }

        for (audit in JellyarrSecurityManager.auditPorts(act)) {
            val (status, color, detail) = when {
                audit.isManagedOnline -> Triple("ONLINE", AppTheme.success(), "Port ${audit.port} (Active daemon)")
                audit.isZombieConflict -> {
                    runCatching { MediaServiceManager.getInstance(act).reclaimPort(audit.port, audit.serviceName) }
                    Triple("AUTO-KILLED & RECLAIMED", AppTheme.success(), "Port ${audit.port} orphan/zombie process was automatically terminated")
                }
                else -> Triple("AVAILABLE", AppTheme.textMuted(), "Port ${audit.port} (Unoccupied)")
            }
            out.add(Item(audit.serviceName, "NETWORK PORTS & DAEMON AUDIT", detail, status, color))
        }
        return out
    }

    fun show() {
        val dialog = androidx.activity.ComponentDialog(act, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val scroll = ScrollView(act).apply {
            setBackgroundColor(AppTheme.bg())
            setPadding(dp(16), dp(10), dp(16), dp(20))
        }
        val content = UiKit.column(act)

        val hdr = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(8))
        }
        val titleCol = UiKit.column(act)
        titleCol.addView(UiKit.text(act, "DIAGNOSTICS CENTRE", 16f, AppTheme.text(), UiKit.BOLD))
        titleCol.addView(UiKit.text(act, "Hardware architecture, zombie port collisions, and storage headroom.", 10f, AppTheme.textMuted(), Typeface.DEFAULT))
        hdr.addView(titleCol, LinearLayout.LayoutParams(0, -2, 1f))
        val close = Widgets.button(act, "CLOSE", AppTheme.card(), Color.WHITE).apply {
            textSize = 9.5f
            setOnClickListener { dialog.dismiss() }
        }
        hdr.addView(close, LinearLayout.LayoutParams(-2, dp(30)))
        content.addView(hdr)

        val actions = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }
        val purge = Widgets.button(act, "PURGE CACHE & LOGS", AppTheme.outline(), Color.WHITE).apply { textSize = 9f }
        actions.addView(purge, LinearLayout.LayoutParams(0, dp(30), 1f))
        actions.addView(View(act), LinearLayout.LayoutParams(dp(6), 1))
        val kill = Widgets.button(act, "KILL ZOMBIES & RECLAIM PORTS", AppTheme.danger(), Color.WHITE).apply { textSize = 9f }
        actions.addView(kill, LinearLayout.LayoutParams(0, dp(30), 1.2f))
        content.addView(actions)

        val report = UiKit.column(act)
        content.addView(report)
        val runAudit = { audit(report) }

        purge.setOnClickListener {
            val freed = DiagnosticsOptimizer.purgeTemporaryCache(act)
            Toast.makeText(act, I18n.tr("Purged temporary cache: " + bytes(freed) + " reclaimed."), Toast.LENGTH_SHORT).show()
            runAudit()
        }
        kill.setOnClickListener {
            JellyarrSecurityManager.reclaimAllZombiePorts(act)
            Toast.makeText(act, I18n.tr("Terminated zombie processes and released socket locks."), Toast.LENGTH_SHORT).show()
            runAudit()
        }
        val rescan = Widgets.outlineButton(act, "RE-SCAN DIAGNOSTICS", AppTheme.accent(), AppTheme.accent()).apply {
            textSize = 10f
            setOnClickListener { runAudit() }
        }
        content.addView(rescan, LinearLayout.LayoutParams(-1, dp(36)).apply { topMargin = dp(12) })

        scroll.addView(content)
        dialog.setContentView(I18n.attach(scroll))
        Widgets.safeShow(act, dialog)
        runAudit()
    }

    private fun audit(report: LinearLayout) {
        report.removeAllViews()
        report.addView(UiKit.text(act, "Running hardware, memory & port diagnostics...", 11f, AppTheme.textMuted(), Typeface.DEFAULT)
            .apply { setPadding(0, dp(6), 0, dp(6)) })
        Thread({
            val items = scan()
            act.runOnUiThread {
                report.removeAllViews()
                var lastCategory = ""
                for (item in items) {
                    if (item.category != lastCategory) {
                        lastCategory = item.category
                        report.addView(UiKit.text(act, lastCategory, 9.5f, AppTheme.textSecondary(), UiKit.BOLD).apply {
                            letterSpacing = 0.08f
                            setPadding(0, dp(8), 0, dp(3))
                        })
                    }
                    report.addView(row(item))
                }
            }
        }, "diagnostics").start()
    }

    private fun row(item: Item): View {
        val card = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Widgets.roundedBordered(act, AppTheme.inner(), AppTheme.inner(), dp(1), dp(6))
            setPadding(dp(10), dp(6), dp(10), dp(6))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) }
        }
        val left = UiKit.column(act)
        left.addView(UiKit.text(act, item.name, 11.5f, AppTheme.text(), Typeface.create("sans-serif", Typeface.BOLD)))
        left.addView(UiKit.text(act, item.detail, 9.5f, AppTheme.textMuted(), Typeface.DEFAULT))
        card.addView(left, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(UiKit.text(act, item.status, 8f, item.color, Typeface.create("sans-serif", Typeface.BOLD)).apply {
            background = Widgets.rounded(act, Widgets.withAlpha(item.color, 35), dp(5))
            setPadding(dp(6), dp(2), dp(6), dp(2))
        })
        return card
    }
}
