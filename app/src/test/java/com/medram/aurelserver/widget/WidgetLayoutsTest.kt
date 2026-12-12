package com.medram.aurelserver.widget

import android.content.Context
import android.widget.FrameLayout
import android.widget.RemoteViews
import com.termux.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WidgetLayoutsTest {

    @Test fun sizeClassFollowsTheHeight() {
        assertEquals(WidgetKit.COMPACT, WidgetKit.sizeFor(250, 70))
        assertEquals(WidgetKit.MEDIUM, WidgetKit.sizeFor(250, 110))
        assertEquals(WidgetKit.LARGE, WidgetKit.sizeFor(250, 180))
    }

    @Test fun speedIsReadable() {
        assertEquals("0 B/s", WidgetKit.formatSpeed(0))
        assertEquals("1.5 KB/s", WidgetKit.formatSpeed(1536))
        assertEquals("2.00 MB/s", WidgetKit.formatSpeed(2L * 1024 * 1024))
    }

    /** Every layout must inflate as RemoteViews (only the views the launcher allows) and keep the ids the providers set. */
    @Test fun everyLayoutInflates() {
        val ctx = RuntimeEnvironment.getApplication() as Context
        val layouts = listOf(
            R.layout.widget_status_s to R.id.btn_toggle,
            R.layout.widget_status_m to R.id.btn_web,
            R.layout.widget_status_l to R.id.chip_transmission,
            R.layout.widget_services_s to R.id.svc_tile_jellyfin,
            R.layout.widget_services_m to R.id.svc_name_radarr,
            R.layout.widget_services_l to R.id.svc_state_sonarr,
            R.layout.widget_downloads_s to R.id.dl_speed,
            R.layout.widget_downloads_m to R.id.dl_bar_0,
            R.layout.widget_downloads_l to R.id.dl_bar_2,
        )
        for ((layout, id) in layouts) {
            val v = RemoteViews(ctx.packageName, layout).apply(ctx, FrameLayout(ctx))
            assertNotNull("layout $layout has no view $id", v.findViewById(id))
        }
    }

    @Test fun barIsDrawnAtAFixedSize() {
        val b = WidgetKit.bar(0.5, 0xFF00FF00.toInt(), 0xFF333333.toInt())
        assertEquals(360, b.width)
        assertEquals(12, b.height)
    }
}
