package com.jellyarr.app.ui.downloads

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DownloadsModelTest {

    private fun t(
        id: Int, name: String, status: Int, pct: Double = 0.0, size: Long = 1000, left: Long = 1000,
        err: Int = 0, queue: Int = 0, added: Long = 0, down: Long = 0,
    ) = JSONObject()
        .put("id", id).put("name", name).put("status", status).put("percentDone", pct)
        .put("sizeWhenDone", size).put("leftUntilDone", left).put("error", err).put("errorString", if (err > 0) "boom" else "")
        .put("queuePosition", queue).put("addedDate", added).put("rateDownload", down)

    private fun state(o: JSONObject) = DownloadsModel.item(o).state

    @Test
    fun statusMapsToState() {
        assertEquals(DState.ACTIVE, state(t(1, "a", 4, 0.5, left = 500)))
        assertEquals(DState.ACTIVE, state(t(2, "a", 2)))
        assertEquals(DState.QUEUED, state(t(3, "a", 3)))
        assertEquals(DState.QUEUED, state(t(4, "a", 1)))
        assertEquals(DState.PAUSED, state(t(5, "a", 0, 0.4, left = 600)))
        assertEquals(DState.COMPLETED, state(t(6, "a", 0, 1.0, left = 0)))
        assertEquals(DState.COMPLETED, state(t(7, "a", 6, 1.0, left = 0)))
    }

    @Test
    fun trackerOrLocalErrorMeansFailedButWarningDoesNot() {
        assertEquals(DState.FAILED, state(t(1, "a", 4, err = 2)))
        assertEquals(DState.FAILED, state(t(2, "a", 0, err = 3)))
        assertEquals(DState.ACTIVE, state(t(3, "a", 4, err = 1)))
    }

    @Test
    fun progressUsesRecheckAndMetadataWhileTheyRun() {
        val checking = t(1, "a", 2, 1.0).put("recheckProgress", 0.25)
        assertEquals(0.25, DownloadsModel.item(checking).progress, 1e-9)
        val magnet = t(2, "a", 4, 0.0).put("metadataPercentComplete", 0.5)
        assertEquals(0.5, DownloadsModel.item(magnet).progress, 1e-9)
    }

    @Test
    fun blankNameFallsBackToId() {
        assertEquals("#9", DownloadsModel.item(t(9, "", 0)).name)
    }

    @Test
    fun parseSkipsBrokenRowsAndHandlesNull() {
        assertTrue(DownloadsModel.parse(null).isEmpty())
        val a = JSONArray().put(t(1, "x", 4)).put("junk").put(t(2, "y", 0))
        assertEquals(listOf(1, 2), DownloadsModel.parse(a).map { it.id })
    }

    private fun sample() = DownloadsModel.parse(
        JSONArray()
            .put(t(1, "Dune Part Two 2024", 4, 0.5, size = 8000, left = 4000, queue = 2, added = 30, down = 500))
            .put(t(2, "Severance S02E01", 3, 0.0, size = 2000, queue = 3, added = 20))
            .put(t(3, "Old Movie", 0, 1.0, size = 4000, left = 0, queue = 0, added = 10))
            .put(t(4, "Broken Show", 4, 0.1, err = 3, queue = 1, added = 40))
            .put(t(5, "Paused Thing", 0, 0.3, size = 100, left = 70, queue = 4, added = 5)),
    )

    @Test
    fun filtersPickTheRightGroups() {
        val s = sample()
        fun ids(f: DFilter) = s.filter { DownloadsModel.matches(it, f) }.map { it.id }.toSet()
        assertEquals(setOf(1, 2, 3, 4, 5), ids(DFilter.ALL))
        assertEquals(setOf(1, 2), ids(DFilter.ACTIVE))
        assertEquals(setOf(5), ids(DFilter.PAUSED))
        assertEquals(setOf(3), ids(DFilter.COMPLETED))
        assertEquals(setOf(4), ids(DFilter.FAILED))
    }

    @Test
    fun searchNeedsEveryWordAnyCase() {
        val s = sample()
        assertEquals(listOf(1), DownloadsModel.view(s, DFilter.ALL, "dune  TWO", DSort.QUEUE).map { it.id })
        assertTrue(DownloadsModel.view(s, DFilter.ALL, "dune severance", DSort.QUEUE).isEmpty())
        assertEquals(5, DownloadsModel.view(s, DFilter.ALL, "   ", DSort.QUEUE).size)
    }

    @Test
    fun sortsPutMovingFirstAndFinishedLastByDefault() {
        val s = sample()
        assertEquals(listOf(1, 2, 4, 5, 3), DownloadsModel.view(s, DFilter.ALL, "", DSort.QUEUE).map { it.id })
        assertEquals(listOf(4, 1, 2, 3, 5), DownloadsModel.view(s, DFilter.ALL, "", DSort.ADDED).map { it.id })
        assertEquals(listOf(3, 1, 5, 4, 2), DownloadsModel.view(s, DFilter.ALL, "", DSort.PROGRESS).map { it.id })
        assertEquals(listOf(1, 3, 2), DownloadsModel.view(s, DFilter.ALL, "", DSort.SIZE).map { it.id }.take(3))
        assertEquals(listOf(4, 1, 3, 5, 2), DownloadsModel.view(s, DFilter.ALL, "", DSort.NAME).map { it.id })
    }

    @Test
    fun totalsCountEachState() {
        val sum = DownloadsModel.totals(sample())
        assertEquals(500L, sum.down)
        assertEquals(1, sum.active)
        assertEquals(1, sum.queued)
        assertEquals(1, sum.paused)
        assertEquals(5, sum.total)
    }
}
