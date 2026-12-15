package com.medram.aurelserver

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.SeekBar
import android.widget.TextView
import com.medram.aurelserver.services.StackPresets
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

    private fun texts(view: View) = descendants(view).filterIsInstance<TextView>().map { it.text.toString() }

    @Test fun oneResolutionOneSliderAndAnEstimateThatFollowsThem() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.getSharedPreferences("download_quality", 0).edit().clear().commit()
        activity.getSharedPreferences("stack_presets", 0).edit().clear().commit()
        val view = DownloadQualityView(activity).view()
        val chips = descendants(view).filter { it.tag in StackPresets.RESOLUTIONS }
        assertEquals(StackPresets.RESOLUTIONS.toList(), chips.map { it.tag })
        val slider = descendants(view).filterIsInstance<SeekBar>().single()
        assertEquals(2, slider.max)

        val presets = StackPresets.load(activity)
        fun estimateHas(level: Int): Boolean {
            val movie = presets.sizeForLevel("radarr", "1080p", level)!![2]
            return texts(view).any { it.contains(StackPresets.human(movie)) }
        }
        chips.first { it.tag == "1080p" }.performClick()
        assertTrue("the smallest level is shown first", estimateHas(0))
        slider.progress = 2
        assertTrue("the estimate follows the slider", estimateHas(2))
        assertFalse(estimateHas(0))
    }

    @Test fun nothingIsSentWithoutSelectingAServiceAndSuggestOnlyFillsTheForm() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.getSharedPreferences("download_quality", 0).edit().clear().commit()
        val view = DownloadQualityView(activity).view()
        val boxes = descendants(view).filterIsInstance<CheckBox>()
        assertEquals(2, boxes.size)
        boxes.forEach { it.isChecked = false }
        descendants(view).filterIsInstance<Button>().first { it.text.toString().contains("Apply") }.performClick()
        assertTrue(texts(view).any { it.contains("at least one service") })

        descendants(view).filterIsInstance<Button>().first { it.text.toString().contains("Suggest") }.performClick()
        val deadline = System.nanoTime() + 3_000_000_000L
        while (!texts(view).any { it.contains("Review the suggested") } && System.nanoTime() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue(texts(view).any { it.contains("Review the suggested") })
        assertFalse("nothing is applied before APPLY", activity.getSharedPreferences("download_quality", 0).contains("radarr"))
    }

    @Test
    @Config(qualifiers = "ar-ldrtl-w320dp-h800dp-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun compactArabicQuality() {
        val act = com.medram.aurelserver.shots.Shots.activity()
        I18n.setLanguage(act, "ar")
        val screen = DownloadQualityView(act).view()
        screen.layoutDirection = View.LAYOUT_DIRECTION_RTL
        val views = descendants(screen)
        views.first { it.tag == "1080p" }.performClick()
        val slider = views.filterIsInstance<SeekBar>().single()
        slider.progress = 1
        com.medram.aurelserver.shots.Shots.view(act, "quality", screen, 1400)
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
