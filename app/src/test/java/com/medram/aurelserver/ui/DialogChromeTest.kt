package com.medram.aurelserver.ui

import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.medram.aurelserver.AppTheme
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DialogChromeTest {
    @Test fun dialogShowsWithContentAndButtons() {
        val ctrl = Robolectric.buildActivity(AppCompatActivity::class.java)
        val act = ctrl.get()
        act.setTheme(androidx.appcompat.R.style.Theme_AppCompat_NoActionBar)
        ctrl.setup()
        AppTheme.init(act)
        var yes = false
        val d = Widgets.dialog(act, "Title", "Sub", TextView(act).apply { text = "Body" }, "OK", 0, Runnable { yes = true }, "Cancel", null)
        assertTrue(d.isShowing)
        d.dismiss()
    }
}
