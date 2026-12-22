package com.medram.aurelserver

import android.os.Looper
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import com.medram.aurelserver.services.DownloadQuality
import com.medram.aurelserver.services.StackPresets
import com.medram.aurelserver.shots.ScreenText
import com.medram.aurelserver.shots.Shots
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-ldltr-w360dp-h800dp-xxhdpi")
class DownloadQualityViewTest {
    /** Compose's frame clock is shared by the tests of a process: each one ends with nothing pending. */
    @After fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))

    private fun open(): Pair<AppCompatActivity, View> {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        val act = controller.get()
        act.setTheme(androidx.appcompat.R.style.Theme_AppCompat_NoActionBar)
        controller.setup()
        for (name in listOf("download_quality", "stack_presets", "discover_quality")) act.getSharedPreferences(name, 0).edit().clear().commit()
        AppTheme.init(act)
        I18n.setLanguage(act, "en")
        val view = DownloadQualityView(act).view()
        act.setContentView(view)
        idle()
        return act to view
    }

    private fun waitFor(view: View, text: String) {
        val end = System.nanoTime() + 5_000_000_000L
        while (!ScreenText.has(view, text) && System.nanoTime() < end) { idle(); Thread.sleep(10) }
        assertTrue("\"$text\" is not in ${ScreenText.of(view)}", ScreenText.has(view, text))
    }

    @Test fun oneResolutionOneSizeAndAnEstimateThatFollowsThem() {
        val (act, view) = open()
        val presets = StackPresets.load(act)
        fun most(resolution: String, level: Int) = StackPresets.human(presets.sizeForLevel("radarr", resolution, level)!![2])
        for (label in listOf("720p", "1080p", "4K", "Smaller", "Medium", "Larger")) assertTrue(label, ScreenText.has(view, label))
        waitFor(view, "Up to ${most("1080p", 0)} for a movie")   // the smallest size comes first
        ScreenText.press(view, "Larger")
        waitFor(view, "Up to ${most("1080p", 2)} for a movie")
        ScreenText.press(view, "720p")
        waitFor(view, "Up to ${most("720p", 2)} for a movie")
        assertFalse(ScreenText.has(view, most("1080p", 0)))
    }

    @Test fun nothingIsSentWithoutSelectingAServiceAndSuggestOnlyFillsTheForm() {
        val (act, view) = open()
        // the list "Use it for" comes after "In use now": its lines are the ones with a tick
        ScreenText.press(view, "Movies · Radarr", last = true)
        ScreenText.press(view, "Series · Sonarr", last = true)
        ScreenText.press(view, "Apply")
        waitFor(view, "Choose movies, series or both.")
        ScreenText.press(view, "Suggest settings")
        waitFor(view, "Look at the suggestion above")
        assertTrue("nothing is applied before Apply", DownloadQuality.lastChoice(act, "radarr") == null)
        assertFalse(act.getSharedPreferences("stack_presets", 0).contains("last_selection"))
    }

    @Test
    @Config(qualifiers = "ar-ldrtl-w320dp-h800dp-xhdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun compactArabicQuality() {
        val act = Shots.activity()
        I18n.setLanguage(act, "ar")
        Shots.view(act, "quality", DownloadQualityView(act).view(), 2000)
    }
}
