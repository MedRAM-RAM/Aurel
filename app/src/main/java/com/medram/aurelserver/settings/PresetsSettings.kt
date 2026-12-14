package com.medram.aurelserver.settings

import android.view.View
import com.medram.aurelserver.DownloadQualityView
import android.widget.LinearLayout
import android.widget.TextView
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.discover.DiscoverQuality
import com.medram.aurelserver.services.RadarrApi
import com.medram.aurelserver.services.SonarrApi
import com.medram.aurelserver.ui.ThemedAlert
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.medram.aurelserver.I18n
import com.medram.aurelserver.StackPresetsView
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.services.StackPresets
import com.medram.aurelserver.ui.design.Caption
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.JxDivider
import com.medram.aurelserver.ui.design.JxTheme
import com.medram.aurelserver.ui.design.PillButton
import com.medram.aurelserver.ui.design.PillStyle
import com.medram.aurelserver.ui.design.jxShape
import com.medram.aurelserver.ui.design.tr
import com.termux.R

/**
 * Settings > Setup presets: ready-made Prowlarr indexers and Radarr / Sonarr quality profiles, chosen on the page
 * itself ([StackPresetsView]) and applied with APPLY; the result is shown below the button, not in a dialog.
 */
class PresetsSettings(private val kit: SettingsKit, private val onApplied: () -> Unit) {
    private val act = kit.act

    private var resultOwner by mutableStateOf<StackPresetsView?>(null)
    private var running by mutableStateOf(false)
    private var done by mutableStateOf<Boolean?>(null)
    private val lines = mutableStateListOf<String>()

    private var refreshVisible: () -> Unit = {}
    fun reload() = refreshVisible()

    fun build(): View {
        val root = UiKit.column(act)
        val presets = try {
            StackPresets.load(act)
        } catch (t: Throwable) {
            root.addView(UiKit.caption(act, I18n.tr("Could not load the presets: ") + t.message))
            return root
        }
        val current = UiKit.column(act)
        var generation = 0
        fun refreshCurrent() {
            val request = ++generation
            current.removeAllViews()
            current.addView(UiKit.overline(act, "QUALITY IN YOUR LIBRARY"))
            current.addView(UiKit.caption(act, I18n.tr("Choose the profile for new titles added from Discover. Existing titles keep their own profiles. Trakt has separate settings.")))
            for (service in listOf("radarr", "sonarr")) {
                val container = UiKit.column(act)
                container.setPadding(UiKit.dp(act, 14f), UiKit.dp(act, 12f), UiKit.dp(act, 14f), UiKit.dp(act, 12f))
                container.background = UiKit.shape(act, AppTheme.card(), AppTheme.outline(), UiKit.R_INNER)
                val params = LinearLayout.LayoutParams(-1, -2).apply { topMargin = UiKit.dp(act, 8f) }
                current.addView(container, params)
                val title = if (service == "radarr") "Movies · Radarr" else "Series · Sonarr"
                container.addView(UiKit.text(act, I18n.tr(title), 15f, AppTheme.text(), UiKit.BOLD))
                val status = UiKit.caption(act, "Loading quality profiles…")
                container.addView(status)
                fun load() {
                    status.text = I18n.tr("Loading quality profiles…")
                    container.isClickable = false
                    Thread({
                        try {
                            val loaded = if (service == "radarr") {
                                val api = RadarrApi.get(act)
                                DiscoverQuality.load({ api.qualityProfiles() }, { api.movies() }, runCatching { api.qualityDefinitions() }.getOrNull())
                            } else {
                                val api = SonarrApi.get(act)
                                DiscoverQuality.load({ api.qualityProfiles() }, { api.series() }, runCatching { api.qualityDefinitions() }.getOrNull())
                            }
                            val profiles = loaded.profiles
                            act.runOnUiThread {
                                if (request != generation) return@runOnUiThread
                                if (profiles.isEmpty()) {
                                    status.text = I18n.tr("No quality profiles available. Tap to retry.")
                                    container.isClickable = true
                                    container.setOnClickListener { load() }
                                    return@runOnUiThread
                                }
                                fun update() {
                                    val selected = DiscoverQuality.selected(act, service)
                                    val active = if (selected == 0) profiles.firstOrNull() else profiles.firstOrNull { it.id == selected }
                                    val library = if (loaded.libraryAvailable)
                                        I18n.tr("Library by profile") + ":\n" + profiles.filter { it.titleCount > 0 }.joinToString("\n") { "• ${it.name}: ${it.titleCount}\n${it.details}" }.ifEmpty { "0" }
                                    else I18n.tr("Could not load library counts. Profiles are still available.")
                                    status.text = I18n.tr("Discover profile") + ": " + (active?.name ?: I18n.tr("Selected profile no longer exists")) +
                                        "\n" + active?.details.orEmpty() + "\n" + library + "\n" + I18n.tr("Tap to choose a profile")
                                }
                                update()
                                container.isClickable = true; container.isFocusable = true
                                container.minimumHeight = UiKit.dp(act, 48f)
                                container.setOnClickListener {
                                    val selected = DiscoverQuality.selected(act, service)
                                    val currentId = if (selected == 0) profiles.first().id else selected
                                    ThemedAlert(act).setTitle(I18n.tr(title))
                                        .setSingleChoiceItems(profiles.map { it.name }.toTypedArray(), profiles.indexOfFirst { it.id == currentId }) { d, which ->
                                            DiscoverQuality.select(act, service, profiles[which].id)
                                            update(); d.dismiss()
                                        }.setNegativeButton(I18n.tr("CANCEL"), null).show()
                                }
                            }
                        } catch (error: Exception) {
                            val reason = when {
                                SonarrApi.isNoKey(error) -> "The service API key is not available yet."
                                SonarrApi.isAuthError(error) || RadarrApi.statusOf(error) == 401 || RadarrApi.statusOf(error) == 403 -> "The service rejected its API key."
                                SonarrApi.isNotRunning(error) || RadarrApi.isOffline(error) -> "Could not connect to the service. It may be starting."
                                error is SonarrApi.ApiException && error.kind == SonarrApi.ApiException.TIMEOUT -> "The service took too long to respond."
                                error is RadarrApi.ApiException && error.status == 0 && error.message?.contains("key", true) == true -> "The service API key is not available yet."
                                else -> "Could not load quality profiles from the service."
                            }
                            act.runOnUiThread {
                                status.text = I18n.tr(reason) + "\n" + I18n.tr("Tap to retry")
                                container.isClickable = true; container.isFocusable = true
                                container.minimumHeight = UiKit.dp(act, 48f)
                                container.setOnClickListener { load() }
                            }
                        }
                    }, "quality-profiles-$service").start()
                }
                load()
            }
        }
        val pages = listOf("Quality", "Profiles", "Advanced", "Indexers")
        val content = UiKit.column(act)
        val tabs = UiKit.column(act)
        val quick = DownloadQualityView(act)
        val editors = mutableMapOf<Int, View>()
        val buttons = mutableListOf<TextView>()
        var selected = 0
        fun open(index: Int) {
            selected = index
            buttons.forEachIndexed { i, button ->
                button.isSelected = index == i
                button.setTextColor(if (button.isSelected) AppTheme.onAccent() else AppTheme.text())
                button.background = UiKit.shape(act, if (button.isSelected) AppTheme.accent() else AppTheme.inner(), 0, UiKit.R_INNER)
            }
            content.removeAllViews()
            val page = when (index) {
                0 -> quick.view()
                1 -> current.also { refreshCurrent() }
                else -> editors.getOrPut(index) {
                    val pv = StackPresetsView(act, presets, index == 3)
                    UiKit.column(act).apply {
                        addView(pv.view())
                        addView(ComposeView(act).apply {
                            setContent { JxTheme { Apply(presets, pv) { if (selected == 1) refreshCurrent() } } }
                        })
                    }
                }
            }
            content.addView(page, LinearLayout.LayoutParams(-1, -2))
        }
        for (pair in pages.indices.chunked(4)) {
            val row = UiKit.row(act)
            for (index in pair) {
                val tab = UiKit.text(act, I18n.tr(pages[index]), 12f, AppTheme.text(), UiKit.MEDIUM)
                tab.gravity = android.view.Gravity.CENTER
                tab.minHeight = kit.dp(48)
                if (index == 1) tab.contentDescription = I18n.tr("Current profiles")
                tab.setOnClickListener { open(index) }
                buttons.add(tab)
                row.addView(tab, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(kit.dp(2), kit.dp(2), kit.dp(2), kit.dp(2)) })
            }
            tabs.addView(row)
        }
        root.addView(tabs)
        root.addView(content, LinearLayout.LayoutParams(-1, -2).apply { topMargin = kit.dp(12) })
        refreshVisible = { if (selected == 1) refreshCurrent() }
        open(0)
        return root
    }

    private fun apply(presets: StackPresets, sel: StackPresets.Selection, refreshCurrent: () -> Unit) {
        if (running) return
        if (sel.isEmpty) {
            kit.toast(I18n.tr("Nothing selected."), false)
            return
        }
        running = true
        done = null
        lines.clear()
        Thread({
            // Indexers need Prowlarr and the quality profiles need Radarr or Sonarr, all running.
            val ok = try {
                presets.apply(act, sel) { line -> act.runOnUiThread { lines.add(line) } }
            } catch (t: Throwable) {
                act.runOnUiThread { lines.add("✗ " + t.message) }
                false
            }
            act.runOnUiThread {
                running = false
                done = ok
                refreshCurrent()
                onApplied()
            }
        }, "stack-presets").start()
    }

    @Composable
    private fun Apply(presets: StackPresets, pv: StackPresetsView, refreshCurrent: () -> Unit) {
        Column(Modifier.fillMaxWidth().padding(top = 20.dp)) {
            PillButton(tr(if (running) "Applying…" else if (pv.indexersOnly) "Apply indexers" else "Save advanced profiles"), { try { val selection = pv.selection(); if (!selection.isEmpty && !running) resultOwner = pv; apply(presets, selection, refreshCurrent) } catch (e: IllegalArgumentException) { kit.toast(I18n.tr(e.message ?: "Invalid size limits"), false) } },
                Modifier.fillMaxWidth(), style = PillStyle.PRIMARY, icon = R.drawable.ic_tune, enabled = !running, busy = running)
            Caption(tr("Prowlarr must be running for indexers, Radarr / Sonarr for quality profiles."),
                modifier = Modifier.padding(top = 8.dp, start = 4.dp, end = 4.dp))
            if (resultOwner === pv && (lines.isNotEmpty() || done != null)) {
                Column(Modifier.fillMaxWidth().padding(top = 12.dp).clip(jxShape(12)).background(Jx.inner).padding(12.dp)) {
                    SelectionContainer {
                        Column {
                            for (l in lines) Text(l, color = Jx.text2, fontSize = 12.sp, fontFamily = FontFamily.Monospace,
                                lineHeight = 17.sp, modifier = Modifier.padding(vertical = 1.dp))
                        }
                    }
                    done?.let { ok ->
                        JxDivider(Modifier.padding(vertical = 8.dp))
                        Text(
                            if (ok) "✓ " + tr("Done") else "✗ " + tr("Some changes may already be applied. Review the results above, start any unavailable services, and retry."),
                            color = if (ok) Jx.ok else Jx.bad, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }
    }
}
