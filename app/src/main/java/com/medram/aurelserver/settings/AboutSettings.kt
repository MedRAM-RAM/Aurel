package com.medram.aurelserver.settings

import android.graphics.Color
import android.graphics.Typeface
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.TranscodingDiagnostics
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.UpdateManager
import com.medram.aurelserver.ui.Widgets

/**
 * Settings > About (versions, specs, licences) and Settings > Playback & Codecs (codec summary and the
 * transcoding benchmarks). [runtimeStatus] builds the runtime card, which stays in the activity.
 */
class AboutSettings(private val kit: SettingsKit, private val runtimeStatus: () -> View) {
    private val act = kit.act

    private fun dp(v: Int) = kit.dp(v)

    private fun heading(text: String, color: Int, top: Int) = UiKit.text(act, text, 10.5f, color, UiKit.BOLD).apply {
        letterSpacing = 0.06f
        setPadding(0, dp(top), 0, dp(6))
    }

    private fun specs(box: LinearLayout, vararg rows: Pair<String, String>) = rows.forEach { (k, v) ->
        box.addView(kit.specRow(k, v))
        box.addView(kit.divider())
    }

    fun build(): View {
        val content = UiKit.column(act)
        content.addView(UiKit.text(act, "Aurel Server is an all-in-one local media streaming server for Android, bundling Jellyfin Server, .NET runtime, and native hardware transcoding with zero trackers.",
            12f, AppTheme.textSecondary(), null).apply {
            setLineSpacing(dp(3).toFloat(), 1.15f)
            setPadding(0, dp(2), 0, dp(10))
        })
        content.addView(runtimeStatus())

        content.addView(kit.sectionHeader("SYSTEM ARCHITECTURE & SPECS").apply { setPaddingRelative(0, dp(6), 0, dp(6)) })
        specs(content,
            "Jellyfin Server Core" to "v12.4.0 (.NET 10 ARM64)",
            "Microsoft .NET Runtime" to "v10.0.12 Linux Bionic",
            "Hardware Transcoder" to "FFmpeg 7.1.4-Jellyfin ARM64",
            "CPU Architecture" to "ARM64 (aarch64)",
            "Database Engine" to "SQLite3 (Embedded Local)",
            "Security & TLS Stack" to "OpenSSL 3.x System Native",
            "Process Isolation" to "Android Sandboxed UID (100% Local)",
            "Package Scope" to act.packageName,
            "Privacy & Telemetry" to "100% Local • Zero Trackers")

        content.addView(heading("MEDIA STACK & SERVICE VERSIONS", AppTheme.accent(), 8))
        for (svc in UpdateManager.getInstance(act).universalServiceVersionMatrix) {
            specs(content, svc.displayName to "v" + svc.installedVersion)
        }

        content.addView(heading("OPEN SOURCE LICENSING", VIOLET, 8))
        specs(content,
            "Aurel Server" to "GNU GPL v3.0",
            "Jellyfin Server Core" to "GNU GPL v2.0",
            "FFmpeg Transcoder" to "LGPL v2.1+ / GPL v2.0+",
            "Microsoft .NET Runtime" to "MIT License",
            "Transmission Daemon" to "GNU GPL v2.0 / v3.0",
            "Termux Android Environment" to "Apache License 2.0",
            "Servarr Stack (Radarr/Sonarr/Prowlarr)" to "GNU GPL v3.0",
            "FlareSolverr Cloudflare Proxy" to "MIT License")

        val view = Widgets.button(act, "VIEW NOTICES", AppTheme.card(), VIOLET).apply {
            textSize = 10f
            setOnClickListener { showLicenses() }
        }
        content.addView(kit.actionRow("License Text & Notices", "View third-party notices and legal disclaimers", view, 110))
        return Widgets.card(act, content)
    }

    private fun showLicenses() {
        val tv = TextView(act).apply {
            textSize = 10.5f
            typeface = Typeface.MONOSPACE
            setTextColor(AppTheme.text())
            setLineSpacing(dp(2).toFloat(), 1.15f)
            text = LICENSES
        }
        val sc = ScrollView(act).apply {
            isVerticalScrollBarEnabled = false
            setPadding(0, dp(4), 0, 0)
            addView(tv)
        }
        Widgets.dialog(act, "Open Source Licenses", "Third-party software components and legal notices", sc, "CLOSE", AppTheme.accent(), null, null, null)
    }

    // ---- Playback & Codecs ----------------------------------------------------------------------

    fun buildStreaming(): View {
        val content = UiKit.column(act)
        specs(content,
            "Transcoding Engine" to "Inbuilt Auto (Direct Play / HW Fallback)",
            "Supported Video Codecs" to "H.264, HEVC, AV1, VP9",
            "Supported Audio Codecs" to "AAC, Opus, FLAC, MP3, AC3",
            "Subtitle Renderer" to "Embedded Subtitles (libass)",
            "Hardware Acceleration" to "MediaCodec / ARM64 NEON")
        val run = Widgets.button(act, "BENCHMARKS", AppTheme.card(), AppTheme.accent()).apply {
            textSize = 10f
            setOnClickListener { showBenchmarks() }
        }
        content.addView(kit.actionRow("Engine Diagnostics", "Benchmark hardware codecs and audio transcoding", run, 100))
        return Widgets.card(act, content)
    }

    fun showBenchmarks() {
        val content = UiKit.column(act)
        val result = UiKit.text(act, "Tap any benchmark to test hardware and software transcoding capabilities.", 12f, AppTheme.success(), null)
            .apply { setPadding(0, dp(4), 0, dp(10)) }

        /** A button that runs [test] in the background and shows what [report] makes of it. */
        fun bench(label: String, busy: String, bg: Int, fg: Int,
                  test: () -> TranscodingDiagnostics.TranscodeTestResult,
                  report: (TranscodingDiagnostics.TranscodeTestResult) -> Pair<String, Int>) {
            val b: Button = Widgets.button(act, label, bg, fg)
            b.setOnClickListener {
                b.isEnabled = false
                b.text = busy
                Thread {
                    val r = test()
                    kit.ui {
                        b.isEnabled = true
                        b.text = label
                        val (text, color) = report(r)
                        result.text = text
                        result.setTextColor(color)
                    }
                }.start()
            }
            if (content.childCount > 0) content.addView(View(act), LinearLayout.LayoutParams(-1, dp(8)))
            content.addView(b)
        }

        bench("BENCHMARK SOFTWARE NEON", "BENCHMARKING...", AppTheme.accent(), AppTheme.onAccent(),
            { TranscodingDiagnostics.runTestTranscode(act, false) }) { r ->
            ("Software Benchmark: " + (if (r.success) "SUCCESS" else "FAILED") + " | " + r.speed + " (" + r.fps + " fps) | " +
                r.inputCodec + " -> " + r.outputCodec + " (" + r.durationMs + " ms)") to (if (r.success) AppTheme.success() else AppTheme.danger())
        }
        bench("PROBE HARDWARE MEDIACODEC", "PROBING...", AppTheme.card(), AppTheme.text(),
            { TranscodingDiagnostics.runTestTranscode(act, true) }) { r ->
            ("Hardware Probe: " + (if (r.success) "SUCCESS" else "DIAGNOSTIC REPORT") + "\n" +
                (if (!r.details.isNullOrEmpty()) r.details else r.error)) to (if (r.success) AppTheme.success() else AppTheme.warning())
        }
        bench("BENCHMARK AUDIO (AC3 -> AAC)", "BENCHMARKING...", AppTheme.card(), AppTheme.accent(),
            { TranscodingDiagnostics.runAudioBenchmark(act) }) { r ->
            ("Audio Benchmark: " + (if (r.success) "SUCCESS" else "FAILED") + " | " + r.speed +
                " | AC3 5.1 -> AAC 2.0 (" + r.durationMs + " ms)") to (if (r.success) AppTheme.success() else AppTheme.danger())
        }
        bench("CHECK SUBTITLES ENGINE", "CHECKING...", AppTheme.card(), AppTheme.success(),
            { TranscodingDiagnostics.runSubtitleCheck(act) }) { r ->
            (r.details ?: "") to (if (r.success) AppTheme.success() else AppTheme.warning())
        }
        content.addView(View(act), LinearLayout.LayoutParams(-1, dp(8)))
        content.addView(Widgets.button(act, "AUDIT ALL CODECS & SUBTITLES", AppTheme.card(), AppTheme.accent()).apply {
            setOnClickListener { showCodecAudit() }
        })
        content.addView(View(act), LinearLayout.LayoutParams(-1, dp(12)))
        content.addView(result)
        Widgets.dialogWithView(act, "Transcoding & Codec Diagnostics", content)
    }

    private fun showCodecAudit() {
        val report = TextView(act).apply {
            text = TranscodingDiagnostics.generateDetailedAuditReport()
            typeface = Typeface.MONOSPACE
            textSize = 10.5f
            setTextColor(AppTheme.text())
            setPadding(0, dp(4), 0, dp(4))
        }
        val scroll = ScrollView(act).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(report)
        }
        Widgets.dialog(act, "Codec Audit Report", "Hardware MediaCodec & Software Capabilities", scroll, "COPY REPORT", AppTheme.accent(), {
            kit.copyToClipboard("Codec Report", report.text.toString())
        }, "CLOSE", null)
    }

    private companion object {
        val VIOLET = Color.parseColor("#8B5CF6")

        const val LICENSES = "AUREL SERVER OPEN SOURCE LICENSES & NOTICES\n\n" +
            "1. Aurel Server (GPL-3.0)\n" +
            "Copyright (c) 2026 Aurel Server Contributors\n" +
            "Licensed under the GNU General Public License v3.0.\n\n" +
            "2. Jellyfin Server (GPL-2.0)\n" +
            "Copyright (c) Jellyfin Contributors\n" +
            "Licensed under the GNU General Public License v2.0.\n\n" +
            "3. FFmpeg (LGPL-2.1+ / GPL-2.0+)\n" +
            "Copyright (c) FFmpeg Developers\n\n" +
            "4. Microsoft .NET Runtime (MIT)\n" +
            "Copyright (c) .NET Foundation and Contributors\n\n" +
            "5. Transmission Daemon (GPL-2.0 / GPL-3.0)\n" +
            "Copyright (c) Transmission Project\n\n" +
            "7. Termux Android Environment (Apache-2.0)\n" +
            "Copyright (c) Termux Open Source Project\n\n" +
            "8. Servarr Stack (Radarr, Sonarr, Prowlarr) (GPL-3.0)\n" +
            "Copyright (c) Servarr Development Team\n\n" +
            "11. FlareSolverr Proxy (MIT)\n" +
            "Copyright (c) FlareSolverr Contributors\n" +
            "Licensed under the MIT License.\n\n" +
            "12. Legal & Anti-Piracy Policy\n" +
            "Aurel Server is a personal homelab management utility and does not host, index, or distribute copyrighted media. End users are solely responsible for ensuring compliance with all applicable copyright and intellectual property laws.\n\n" +
            "13. AI-Assisted Development Disclosure\n" +
            "Aurel Server is developed and maintained with the assistance of artificial intelligence systems (Google DeepMind Antigravity and Gemini CLI) and empirically verified on physical hardware.\n"
    }
}
