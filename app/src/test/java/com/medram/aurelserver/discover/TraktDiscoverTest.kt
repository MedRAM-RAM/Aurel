package com.medram.aurelserver.discover

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TraktDiscoverTest {
    @Test fun readsBareAndWrappedTitlesAndSkipsOnesWithoutImdb() {
        val arr = JSONArray("""[
          {"title":"Dune","year":2021,"rating":7.9123,"genres":["science-fiction","adventure"],"ids":{"imdb":"tt1160419"}},
          {"watchers":9,"movie":{"title":"Alien","year":1979,"ids":{"imdb":"tt0078748"}}},
          {"show":{"title":"Lost","year":2004,"ids":{"imdb":"tt0411008"}}},
          {"title":"No id","year":2000,"ids":{"imdb":null}}]""")
        val t = TraktDiscover.titles(arr, "movie")
        assertEquals(listOf("tt1160419", "tt0078748", "tt0411008"), t.map { it.imdb })
        assertEquals("7.9", t[0].rating)
        assertEquals(listOf("Sci-Fi", "Adventure"), t[0].genres)
        assertEquals("series", t[2].type)
        assertTrue(t[0].poster!!.endsWith("/tt1160419/img"))
    }
    @Test fun readsCastAndDirectors() {
        val j = JSONObject("""{"cast":[
          {"characters":["Paul"],"person":{"name":"Timothee","ids":{"slug":"timothee-chalamet"}}},
          {"characters":[],"person":{"name":"No slug","ids":{}}}],
          "crew":{"directing":[{"jobs":["Director"],"person":{"name":"Denis","ids":{"slug":"denis-villeneuve"}}},
                               {"jobs":["Assistant Director"],"person":{"name":"Other","ids":{"slug":"other"}}}],
                  "created by":[{"job":"Creator","person":{"name":"Maker","ids":{"slug":"maker"}}}]}}""")
        val c = TraktDiscover.parsePeople(j)
        assertEquals(listOf("timothee-chalamet"), c.cast.map { it.slug })
        assertEquals("Paul", c.cast[0].role)
        assertEquals(listOf("denis-villeneuve", "maker"), c.directors.map { it.slug })
    }
    @Test fun creditsAreNewestFirstWithoutRepeats() {
        val j = JSONObject("""{"cast":[{"movie":{"title":"A","year":2001,"ids":{"imdb":"tt1"}}},{"movie":{"title":"B","year":2010,"ids":{"imdb":"tt2"}}}],
          "crew":{"directing":[{"movie":{"title":"A","year":2001,"ids":{"imdb":"tt1"}}}]}}""")
        assertEquals(listOf("tt2", "tt1"), TraktDiscover.parseCredits(j, "movie").map { it.imdb })
    }
}
