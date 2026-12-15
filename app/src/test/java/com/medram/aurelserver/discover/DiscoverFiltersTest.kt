package com.medram.aurelserver.discover

import org.junit.Assert.*
import org.junit.Test

class DiscoverFiltersTest {
    private fun t(id: String, year: String, rating: String, vararg g: String) =
        Title(id, "movie", id, null, null, year, rating, g.toList(), "")
    private val list = listOf(t("a", "2021", "6.5", "Drama"), t("b", "2014", "8.1", "Action", "Sci-Fi"), t("c", "2019–2022", "7.4", "Drama"))

    @Test fun defaultKeepsEverythingInOrder() = assertEquals(listOf("a", "b", "c"), Filters().apply(list).map { it.imdb })
    @Test fun minRatingDropsLowAndUnrated() = assertEquals(listOf("b", "c"), Filters(minRating = 7.0).apply(list + t("d", "2020", "", "Drama")).map { it.imdb })
    @Test fun decadeUsesFirstYear() = assertEquals(listOf("a"), Filters(decade = 2020).apply(list).map { it.imdb })
    @Test fun decade2010sKeepsRangeStartedThen() = assertEquals(listOf("b", "c"), Filters(decade = 2010).apply(list).map { it.imdb })
    @Test fun genreIgnoresCase() = assertEquals(listOf("b"), Filters(genre = "sci-fi").apply(list).map { it.imdb })
    @Test fun sortByRating() = assertEquals(listOf("b", "c", "a"), Filters(sort = Sort.RATING).apply(list).map { it.imdb })
    @Test fun historyIsNewestFirstWithoutRepeats() {
        assertEquals(listOf("dune", "alien"), Filters.pushHistory(listOf("alien", "dune"), " Dune "))
        assertEquals(3, Filters.pushHistory(listOf("a", "b", "c"), "d", max = 3).size)
        assertEquals(listOf("a"), Filters.pushHistory(listOf("a"), "  "))
    }
    @Test fun activeOnlyWhenChanged() { assertFalse(Filters().active); assertTrue(Filters(genre = "x").active) }
}
