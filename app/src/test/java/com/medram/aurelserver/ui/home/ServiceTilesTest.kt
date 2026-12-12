package com.medram.aurelserver.ui.home

import org.junit.Assert.assertEquals
import org.junit.Test

class ServiceTilesTest {

    @Test
    fun balancedRowsFillTheWidthForEveryCount() {
        assertEquals(listOf(1), ServiceTiles.rows(1, ServiceTiles.LAYOUT_BALANCED))
        assertEquals(listOf(2), ServiceTiles.rows(2, ServiceTiles.LAYOUT_BALANCED))
        assertEquals(listOf(3), ServiceTiles.rows(3, ServiceTiles.LAYOUT_BALANCED))
        assertEquals(listOf(2, 2), ServiceTiles.rows(4, ServiceTiles.LAYOUT_BALANCED))
        assertEquals(listOf(3, 2), ServiceTiles.rows(5, ServiceTiles.LAYOUT_BALANCED))
        assertEquals(listOf(3, 3), ServiceTiles.rows(6, ServiceTiles.LAYOUT_BALANCED))
        assertEquals(listOf(3, 2, 2), ServiceTiles.rows(7, ServiceTiles.LAYOUT_BALANCED))
        for (n in 1..20) {
            val r = ServiceTiles.rows(n, ServiceTiles.LAYOUT_BALANCED)
            assertEquals(n, r.sum())
            assert(r.max() - r.min() <= 1) { "rows of $n differ by more than one: $r" }
            assert(r.max() <= 3)
        }
    }

    @Test
    fun otherLayouts() {
        assertEquals(listOf(3, 3, 1), ServiceTiles.rows(7, ServiceTiles.LAYOUT_GRID))
        assertEquals(listOf(2, 2, 1), ServiceTiles.rows(5, ServiceTiles.LAYOUT_COMPACT))
        assertEquals(listOf(1, 1, 1), ServiceTiles.rows(3, ServiceTiles.LAYOUT_LIST))
        assertEquals(emptyList<Int>(), ServiceTiles.rows(0, ServiceTiles.LAYOUT_BALANCED))
    }

    private data class S(val id: String, val name: String, val on: Boolean)

    private val items = listOf(S("jellyfin", "Jellyfin", true), S("sonarr", "Sonarr", false), S("radarr", "Radarr", true), S("prowlarr", "Prowlarr", false))

    private fun ids(mode: Int, custom: List<String> = emptyList()) =
        ServiceTiles.order(items, mode, custom, { it.id }, { it.name }, { it.on }).map { it.id }

    @Test
    fun ordering() {
        assertEquals(listOf("jellyfin", "sonarr", "radarr", "prowlarr"), ids(ServiceTiles.ORDER_DEFAULT))
        assertEquals(listOf("jellyfin", "radarr", "sonarr", "prowlarr"), ids(ServiceTiles.ORDER_RUNNING))
        assertEquals(listOf("jellyfin", "prowlarr", "radarr", "sonarr"), ids(ServiceTiles.ORDER_NAME))
        assertEquals(listOf("radarr", "prowlarr", "jellyfin", "sonarr"), ids(ServiceTiles.ORDER_CUSTOM, listOf("radarr", "prowlarr")))
    }

    @Test
    fun moveAndComplete() {
        assertEquals(listOf("b", "a", "c"), ServiceTiles.move(listOf("a", "b", "c"), "a", 1))
        assertEquals(listOf("a", "b", "c"), ServiceTiles.move(listOf("a", "b", "c"), "a", -1))
        assertEquals(listOf("c", "a", "b"), ServiceTiles.move(listOf("a", "b", "c"), "c", -5))
        val full = ServiceTiles.completeOrder(listOf("radarr", "bogus", "radarr"))
        assertEquals("radarr", full.first())
        assertEquals(ServiceTiles.KNOWN.size, full.size)
    }
}
