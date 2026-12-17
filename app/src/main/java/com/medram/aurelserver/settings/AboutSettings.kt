package com.medram.aurelserver.settings

import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.medram.aurelserver.TranscodingDiagnostics
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.UpdateManager
import com.medram.aurelserver.ui.Widgets
import com.termux.BuildConfig
import com.termux.R

/**
 * Settings > About (versions, specs, licences) and Settings > Playback & Codecs (codec summary and the
 * transcoding benchmarks). [runtimeStatus] builds the runtime card, which stays in the activity.
 */
class AboutSettings(private val kit: SettingsKit, private val runtimeStatus: () -> View) {
    private val act = kit.act

    private fun dp(v: Int) = kit.dp(v)

    private fun specs(box: LinearLayout, vararg rows: Pair<String, String>) = rows.forEach { (k, v) ->
        box.addView(kit.specRow(k, v))
        box.addView(kit.divider())
    }

    fun build(): View = UiKit.column(act).apply {
        addView(kit.sectionCard().apply {
            addView(UiKit.title(act, "Aurel Server"))
            addView(UiKit.text(act, "v${BuildConfig.VERSION_NAME}  ·  ${BuildConfig.VERSION_CODE}",
                14f, AppTheme.accent(), UiKit.MEDIUM))
            addView(kit.caption("Local media server for Android", top = 6))
        })
        addView(runtimeStatus())
        addView(details("Service versions") {
            for (svc in UpdateManager.getInstance(act).universalServiceVersionMatrix) {
                addView(UiKit.kv(act, svc.displayName, "v" + svc.installedVersion))
            }
        })
        addView(details("System specifications") {
            addView(UiKit.kv(act, "Microsoft .NET Runtime", "v10.0.12 Linux Bionic"))
            addView(UiKit.kv(act, "Hardware Transcoder", "FFmpeg 7.1.4-Jellyfin ARM64"))
            addView(UiKit.kv(act, "CPU Architecture", "ARM64 (aarch64)"))
            addView(UiKit.kv(act, "Database Engine", "SQLite3 (Embedded Local)"))
            addView(UiKit.kv(act, "Security & TLS Stack", "OpenSSL 3.x System Native"))
            addView(UiKit.kv(act, "Process Isolation", "Android Sandboxed UID (100% Local)"))
            addView(UiKit.kv(act, "Privacy & Telemetry", "100% Local • Zero Trackers"))
            addView(kit.divider())
            addView(kit.caption("Package Scope"))
            addView(UiKit.body(act, act.packageName).apply { setTextIsSelectable(true) })
        })
        addView(details("Open Source Licenses") {
            addView(UiKit.kv(act, "Aurel Server", "GNU GPL v3.0"))
            addView(UiKit.kv(act, "Jellyfin Server Core", "GNU GPL v2.0"))
            addView(UiKit.kv(act, "FFmpeg Transcoder", "LGPL v2.1+ / GPL v2.0+"))
            addView(UiKit.kv(act, "Microsoft .NET Runtime", "MIT License"))
            addView(UiKit.kv(act, "Transmission Daemon", "GNU GPL v2.0 / v3.0"))
            addView(UiKit.kv(act, "qBittorrent-nox", "GNU GPL v2.0+"))
            addView(UiKit.kv(act, "Termux Android Environment", "Apache License 2.0"))
            addView(UiKit.kv(act, "Servarr Stack (Radarr/Sonarr/Prowlarr)", "GNU GPL v3.0"))
            addView(UiKit.kv(act, "FlareSolverr Cloudflare Proxy", "MIT License"))
            addView(UiKit.outline(act, I18n.tr("VIEW NOTICES")) { showLicenses() },
                LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(10) })
        })
    }

    private fun details(label: String, populate: LinearLayout.() -> Unit): View = kit.sectionCard().apply {
        setPadding(dp(16), 0, dp(16), 0)
        val rows = UiKit.column(act).apply {
            visibility = View.GONE
            setPadding(0, 0, 0, dp(12))
        }
        val toggle = UiKit.outline(act, I18n.tr(label), null).apply {
            background = UiKit.rowRipple(act)
            setPadding(0, dp(10), 0, dp(10))
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            isSingleLine = false
            minimumHeight = dp(48)
            compoundDrawablePadding = dp(8)
        }
        fun update(expanded: Boolean) {
            rows.visibility = if (expanded) View.VISIBLE else View.GONE
            val arrow = act.getDrawable(if (expanded) R.drawable.ic_arrow_up else R.drawable.ic_chevron_down)?.mutate()
            arrow?.setTint(AppTheme.textSecondary())
            toggle.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, arrow, null)
            androidx.core.view.ViewCompat.setStateDescription(toggle,
                I18n.tr(if (expanded) "Expanded" else "Collapsed"))
        }
        toggle.setOnClickListener {
            if (rows.childCount == 0) rows.populate()
            update(rows.visibility != View.VISIBLE)
        }
        update(false)
        addView(toggle, LinearLayout.LayoutParams(-1, -2))
        addView(rows)
    }

    private fun showLicenses() {
        val tv = TextView(act).apply {
            textSize = 13f
            textDirection = View.TEXT_DIRECTION_LTR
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
            "Copyright (c) Transmission Project\n" +
            "qBittorrent-nox (GPL-2.0-or-later), optional download\n" +
            "Copyright (c) qBittorrent Project\n\n" +
            "6. Termux Android Environment (Apache-2.0)\n" +
            "Copyright (c) Termux Open Source Project\n\n" +
            "7. Servarr Stack (Radarr, Sonarr, Prowlarr) (GPL-3.0)\n" +
            "Copyright (c) Servarr Development Team\n\n" +
            "8. FlareSolverr Proxy (MIT)\n" +
            "Copyright (c) FlareSolverr Contributors\n" +
            "Licensed under the MIT License.\n\n" +
            "9. Legal & Anti-Piracy Policy\n" +
            "Aurel Server is a personal homelab management utility and does not host, index, or distribute copyrighted media. End users are solely responsible for ensuring compliance with all applicable copyright and intellectual property laws.\n\n" +
            "10. AI-Assisted Development Disclosure\n" +
            "Aurel Server is developed and maintained with the assistance of artificial intelligence systems (Google DeepMind Antigravity and Gemini CLI) and empirically verified on physical hardware.\n"
    }
}
