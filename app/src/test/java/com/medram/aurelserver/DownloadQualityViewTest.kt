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
        assertNotEquals(-1, group.checkedRadioButtonId)
        assertFalse(activity.getSharedPreferences("download_quality", 0).contains("radarr"))
    }
}
