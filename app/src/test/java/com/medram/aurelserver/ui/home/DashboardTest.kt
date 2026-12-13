package com.medram.aurelserver.ui.home

import org.junit.Assert.assertEquals
import org.junit.Test

class DashboardTest {
    @Test fun largeTextUsesFewerColumnsAndNeverExpandsAnExplicitList() {
        with(ServiceTiles) {
            assertEquals(LAYOUT_LIST, adaptiveLayout(LAYOUT_BALANCED, 240f))
            assertEquals(LAYOUT_COMPACT, adaptiveLayout(LAYOUT_GRID, 300f))
            assertEquals(LAYOUT_GRID, adaptiveLayout(LAYOUT_GRID, 411f))
            assertEquals(LAYOUT_LIST, adaptiveLayout(LAYOUT_LIST, 600f))
        }
    }

    @Test fun ratesDistinguishMissingSamplesFromZeroAndIncludeUnits() {
        assertEquals("—", shortRate(-1))
        assertEquals("0 B/s", shortRate(0))
        assertEquals("420 KB/s", shortRate(420000))
        assertEquals("1.5 MB/s", shortRate(1500000))
        assertEquals("1.0 GB/s", shortRate(1000000000))
    }
}
