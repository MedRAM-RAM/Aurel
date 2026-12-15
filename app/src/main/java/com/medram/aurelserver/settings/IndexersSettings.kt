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
import com.medram.aurelserver.IndexersView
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
 * Settings > Indexers: the ready-made Prowlarr sites, chosen on the page itself ([IndexersView]) and added with
 * APPLY; the result is shown below the button. Download quality lives in the Media tab, not here.
 */
class IndexersSettings(private val kit: SettingsKit, private val onApplied: () -> Unit) {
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
        val view = IndexersView(act, presets)
        root.addView(view.view(), LinearLayout.LayoutParams(-1, -2))
        root.addView(ComposeView(act).apply { setContent { JxTheme { Apply(presets, view) } } })
        return root
    }

    private fun apply(presets: StackPresets, selection: StackPresets.Selection) {
        if (running) return
        if (selection.indexerIds.isEmpty()) {
            kit.toast(I18n.tr("Nothing selected."), false)
            return
        }
        running = true
        done = null
        lines.clear()
        Thread({
            val ok = try {
                presets.apply(act, selection) { line -> act.runOnUiThread { lines.add(line) } }
            } catch (t: Throwable) {
                act.runOnUiThread { lines.add("✖ " + t.message) }
                false
            }
            act.runOnUiThread {
                running = false
                done = ok
                onApplied()
            }
        }, "stack-indexers").start()
    }

    @Composable
    private fun Apply(presets: StackPresets, view: IndexersView) {
        Column(Modifier.fillMaxWidth().padding(top = 20.dp)) {
            PillButton(tr(if (running) "Applying…" else "Apply indexers"), { apply(presets, view.selection()) },
                Modifier.fillMaxWidth(), style = PillStyle.PRIMARY, icon = R.drawable.ic_tune, enabled = !running, busy = running)
            Caption(tr("Prowlarr must be running. Each site is pushed to Radarr and Sonarr after it is added."),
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
                            if (ok) "✓ " + tr("Done") else "✖ " + tr("Some changes may already be applied. Review the results above, start any unavailable service, and retry."),
                            color = if (ok) Jx.ok else Jx.bad, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }
    }
}
