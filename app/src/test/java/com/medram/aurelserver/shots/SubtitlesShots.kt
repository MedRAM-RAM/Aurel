package com.medram.aurelserver.shots

import android.widget.ScrollView
import com.medram.aurelserver.services.JellyfinMediaSetup
import com.medram.aurelserver.settings.SettingsKit
import com.medram.aurelserver.settings.SubtitlesSettings
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ar-ldrtl-w411dp-h891dp-xhdpi")
class SubtitlesShots {
    @Test fun addonsAndSubtitles() {
        val a = Shots.activity()
        JellyfinMediaSetup.prefs(a).edit().putString("meta", "ar").putString("audio", "jpn").putString("subs", "ara,eng,fre")
            .putString("intro_status", "Active: intros are found when an episode is added.").commit()
        val v = SubtitlesSettings(SettingsKit(a)).build()
        Shots.view(a, "settings_subtitles", ScrollView(a).apply { addView(v) }, 2600)
    }
}
