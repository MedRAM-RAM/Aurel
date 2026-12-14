package com.medram.aurelserver.settings

import android.view.View
import android.widget.LinearLayout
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
        val pv = StackPresetsView(act, presets)
        root.addView(pv.view(), LinearLayout.LayoutParams(-1, -2))
        root.addView(ComposeView(act).apply { setContent { JxTheme { Apply(presets, pv) } } }, LinearLayout.LayoutParams(-1, -2))
        return root
    }

    private fun apply(presets: StackPresets, sel: StackPresets.Selection) {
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
                onApplied()
            }
        }, "stack-presets").start()
    }

    @Composable
    private fun Apply(presets: StackPresets, pv: StackPresetsView) {
        Column(Modifier.fillMaxWidth().padding(top = 20.dp)) {
            PillButton(tr(if (running) "Applying…" else "Apply presets"), { try { apply(presets, pv.selection()) } catch (e: IllegalArgumentException) { kit.toast(I18n.tr(e.message ?: "Invalid size limits"), false) } },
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
