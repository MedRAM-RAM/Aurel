package com.medram.aurelserver.settings

import android.view.View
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

    private var running by mutableStateOf(false)
    private var done by mutableStateOf<Boolean?>(null)
    private val lines = mutableStateListOf<String>()

    fun build(): View {
        val root = UiKit.column(act)
        val presets = try {
            StackPresets.load(act)
        } catch (t: Throwable) {
            root.addView(UiKit.caption(act, I18n.tr("Could not load the presets: ") + t.message))
            return root
        }
        val current = UiKit.column(act)
        root.addView(current, LinearLayout.LayoutParams(-1, -2))
        fun refreshCurrent() {
            current.removeAllViews()
            current.addView(UiKit.overline(act, "QUALITY IN YOUR LIBRARY"))
            current.addView(UiKit.caption(act, "Choose the profile for new titles added from Discover. Existing titles keep their own profiles. Trakt has separate settings."))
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
                                DiscoverQuality.load({ api.qualityProfiles() }, { api.movies() })
                            } else {
                                val api = SonarrApi.get(act)
                                DiscoverQuality.load({ api.qualityProfiles() }, { api.series() })
                            }
                            val profiles = loaded.profiles
                            act.runOnUiThread {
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
                                        I18n.tr("Library by profile") + ":\n" + profiles.joinToString("\n") { "• ${it.name}: ${it.titleCount}" }
                                    else I18n.tr("Could not load library counts. Profiles are still available.")
                                    status.text = I18n.tr("Discover profile") + ": " + (active?.name ?: I18n.tr("Selected profile no longer exists")) +
                                        "\n" + library + "\n" + I18n.tr("Tap to choose a profile")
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
        refreshCurrent()
        val pv = StackPresetsView(act, presets)
        root.addView(pv.view(), LinearLayout.LayoutParams(-1, -2))
        root.addView(ComposeView(act).apply { setContent { JxTheme { Apply(presets, pv, ::refreshCurrent) } } }, LinearLayout.LayoutParams(-1, -2))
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
            PillButton(tr(if (running) "Applying…" else "Apply presets"), { try { apply(presets, pv.selection(), refreshCurrent) } catch (e: IllegalArgumentException) { kit.toast(I18n.tr(e.message ?: "Invalid size limits"), false) } },
                Modifier.fillMaxWidth(), style = PillStyle.PRIMARY, icon = R.drawable.ic_tune, enabled = !running, busy = running)
            Caption(tr("Prowlarr must be running for indexers, Radarr / Sonarr for quality profiles."),
                modifier = Modifier.padding(top = 8.dp, start = 4.dp, end = 4.dp))
            if (lines.isNotEmpty() || done != null) {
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
