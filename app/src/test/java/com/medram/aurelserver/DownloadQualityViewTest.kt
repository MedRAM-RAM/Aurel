package com.medram.aurelserver

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.RadioGroup
import android.widget.SeekBar
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-ldltr-w360dp-h800dp-xxhdpi")
class DownloadQualityViewTest {
    private fun descendants(view: View): List<View> =
        listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()

    @Test fun suggestionSelectsAResolutionAndSizeWithoutApplying() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.getSharedPreferences("download_quality", 0).edit().clear().commit()
        val views = descendants(DownloadQualityView(activity).view())
        assertEquals(4, views.filterIsInstance<SeekBar>().size)
        val group = views.filterIsInstance<RadioGroup>().single()
        assertEquals(-1, group.checkedRadioButtonId)
        views.filterIsInstance<Button>().first { it.text.toString().contains("Suggest") }.performClick()
        val deadline = System.nanoTime() + 3_000_000_000L
        while (group.checkedRadioButtonId == -1 && System.nanoTime() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertNotEquals(-1, group.checkedRadioButtonId)
        assertFalse(activity.getSharedPreferences("download_quality", 0).contains("radarr"))
    }

    @Test
    @Config(qualifiers = "ar-ldrtl-w320dp-h800dp-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun compactArabicQuality() {
        val act = com.medram.aurelserver.shots.Shots.activity()
        I18n.setLanguage(act, "ar")
        val screen = com.medram.aurelserver.settings.PresetsSettings(
            com.medram.aurelserver.settings.SettingsKit(act)) {}.build()
        screen.layoutDirection = View.LAYOUT_DIRECTION_RTL
        val views = descendants(screen)
        views.filterIsInstance<RadioGroup>().single().getChildAt(2).performClick()
        val slider = views.filterIsInstance<SeekBar>().single { it.visibility == View.VISIBLE }
        slider.progress = 1
        com.medram.aurelserver.shots.Shots.view(act, "quality", screen, 820)
        assertTrue(slider.width > screen.width * 0.8)
        fun tap(x: Float) {
            for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                val event = android.view.MotionEvent.obtain(0, 1, action, x, slider.height / 2f, 0)
                slider.dispatchTouchEvent(event)
                event.recycle()
            }
        }
        tap(1f)
        assertEquals(2, slider.progress)
        tap(slider.width - 1f)
        assertEquals(0, slider.progress)
    }
}
