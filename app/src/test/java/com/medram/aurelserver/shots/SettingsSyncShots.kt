package com.medram.aurelserver.shots

import android.widget.ScrollView
import androidx.compose.material3.Text
import com.medram.aurelserver.settings.IndexersSettings
import com.medram.aurelserver.settings.SettingsKit
import com.medram.aurelserver.settings.SyncSettings
import com.medram.aurelserver.ui.design.JxCard
import com.medram.aurelserver.ui.design.SectionLabel
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ar-ldrtl-w411dp-h891dp-xhdpi")
class SettingsSyncShots {
    @Test fun sync() {
        val a = Shots.activity()
        val s = SyncSettings(SettingsKit(a), {
            SectionLabel("مزامنة الحساب")
            JxCard { Text("(بطاقة الحساب الموحّد)") }
        }, {})
        val v = s.build()
        s.preview(listOf(
            "… Preparing storage folders (movies / series / downloads)",
            "✓ Transmission synchronized",
            "✓ Radarr synchronized",
            "✗ Could not link Transmission into Sonarr: HTTP 400: Cannot use Category and Directory",
            "✗ Sonarr not fully synchronized",
        ), false, "Not synchronized: Sonarr (synchronized: Transmission, Radarr)")
        Shots.view(a, "settings_sync", ScrollView(a).apply { addView(v) }, 3000)
    }

    @Test fun indexers() {
        val a = Shots.activity()
        Shots.view(a, "settings_indexers", ScrollView(a).apply { addView(IndexersSettings(SettingsKit(a)) {}.build()) }, 2400)
    }
}
