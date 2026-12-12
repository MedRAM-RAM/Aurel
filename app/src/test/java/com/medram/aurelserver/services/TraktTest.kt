package com.medram.aurelserver.services

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TraktTest {

    @Test fun movieAndShowKeys() {
        assertEquals(listOf("m:imdb:tt1", "m:tmdb:2"), TraktSync.movieKeys(JSONObject("""{"Imdb":"tt1","Tmdb":"2"}""")))
        assertEquals(listOf("imdb:tt9", "tvdb:5"), TraktSync.showKeys(JSONObject("""{"imdb":"tt9","tvdb":5,"tmdb":0}""")))
        assertTrue(TraktSync.movieKeys(JSONObject("""{"imdb":null,"tmdb":null}""")).isEmpty())
        assertEquals("e:tvdb:5:1:3", TraktSync.episodeKey("tvdb:5", 1, 3))
    }

    @Test fun watchedLists() {
        val movies = JSONArray("""[{"movie":{"ids":{"imdb":"tt1","tmdb":2}}}]""")
        assertEquals(setOf("m:imdb:tt1", "m:tmdb:2"), TraktSync.watchedMovieKeys(movies))
        val shows = JSONArray("""[{"show":{"ids":{"tvdb":7,"imdb":"tt7"}},"seasons":[{"number":2,"episodes":[{"number":4}]}]}]""")
        val s = TraktSync.watchedEpisodeKeys(shows)
        assertTrue(s.contains("e:tvdb:7:2:4"))
        assertTrue(s.contains("e:imdb:tt7:2:4"))
        assertEquals(2, s.size)
    }

    @Test fun dates() {
        assertEquals("2026-12-06T16:48:20.000Z", TraktSync.traktDate("2026-12-06T16:48:20.1234567Z"))
        assertEquals("1970-01-01T00:00:00Z", TraktSync.iso(0))
        assertTrue(TraktSync.traktDate(null).endsWith(".000Z"))
    }

    @Test fun parseItems() {
        val a = JSONArray(
            """[{"movie":{"title":"A","year":2020,"rating":7.46,"language":"en","genres":["Action"],"ids":{"tmdb":11,"imdb":"tt11"}}},""" +
                """{"title":"B","year":2019,"ids":{"tvdb":22}},{"show":{"title":"no ids","ids":{}}}]""",
        )
        val items = TraktLists.parseAll(a, "show")
        assertEquals(2, items.size)
        assertEquals("movie", items[0].type)
        assertEquals(75, items[0].rating)
        assertEquals("m:tmdb:11", items[0].key())
        assertEquals("s:tvdb:22", items[1].key())
        assertEquals("B (2019)", items[1].label())
    }

    @Test fun listUrl() {
        assertArrayEquals(arrayOf("someone", "my-list"), TraktLists.parseListUrl("https://trakt.tv/users/someone/lists/my-list?sort=rank"))
        assertNull(TraktLists.parseListUrl("https://example.com/x"))
        assertNull(TraktLists.parseListUrl(null))
    }

    @Test fun filters() {
        val it = TraktLists.parse(JSONObject("""{"movie":{"title":"A","year":2010,"rating":6.0,"language":"fr","genres":["horror","drama"],"ids":{"tmdb":3}}}"""), null)!!
        val l = TraktLists.newList()
        fun with(key: String, value: Any) = JSONObject(l.toString()).put(key, value)
        assertNull(TraktLists.filteredOut(l, it, emptySet()))
        assertNotNull(TraktLists.filteredOut(with("year_from", 2015), it, null))
        assertNotNull(TraktLists.filteredOut(with("year_to", 2005), it, null))
        assertNotNull(TraktLists.filteredOut(with("min_rating", 70), it, null))
        assertNull(TraktLists.filteredOut(with("min_rating", 60), it, null))
        assertNotNull(TraktLists.filteredOut(with("genres_in", "comedy, action"), it, null))
        assertNull(TraktLists.filteredOut(with("genres_in", "Drama"), it, null))
        assertNotNull(TraktLists.filteredOut(with("genres_out", "horror"), it, null))
        assertNotNull(TraktLists.filteredOut(with("languages", "en, ar"), it, null))
        assertNull(TraktLists.filteredOut(with("languages", "FR"), it, null))
        val watched = setOf("m:tmdb:3")
        assertEquals("already watched", TraktLists.filteredOut(l, it, watched))
        assertNull(TraktLists.filteredOut(with("skip_watched", false), it, watched))
    }

    @Test fun scrobbleHelpers() {
        assertEquals(50.0, TraktScrobble.percent(50, 100), 0.001)
        assertEquals(0.0, TraktScrobble.percent(10, 0), 0.001)
        assertEquals(100.0, TraktScrobble.percent(200, 100), 0.001)
        assertEquals(TraktScrobble.parseDate("2026-12-06T21:00:00Z") + 60_000L, TraktScrobble.parseDate("2026-12-06T21:01:00.1234567Z"))
        assertEquals(0L, TraktScrobble.parseDate(null))
        val ids = TraktSync.traktIds(JSONObject("""{"Imdb":"tt1","Tmdb":"2","Tvdb":"3"}"""), true)
        assertEquals("tt1", ids.getString("imdb"))
        assertEquals(3L, ids.getLong("tvdb"))
        assertFalse(TraktSync.traktIds(JSONObject("""{"Tvdb":"3"}"""), false).has("tvdb"))
    }
}
